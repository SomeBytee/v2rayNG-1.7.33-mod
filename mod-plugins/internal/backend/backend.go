// Package backend chains a destination dial through the service that
// sits behind a fixed-endpoint tunnel (DNSTT / Slipstream): the tunnel
// forwards each stream to ONE server-side service, which is either a
// SOCKS5 proxy, an SSH server, or a Shadowsocks server. The sidecar's
// local SOCKS5 front-end therefore speaks that backend protocol over a
// fresh tunnel stream for every destination.
package backend

import (
	"context"
	"crypto/aes"
	"crypto/cipher"
	"crypto/md5"
	"crypto/rand"
	"crypto/sha1"
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"net"
	"strconv"
	"strings"
	"sync"

	"golang.org/x/crypto/chacha20poly1305"
	"golang.org/x/crypto/hkdf"

	"github.com/SomeBytee/v2rayNG-1.7.33-mod/mod-plugins/internal/sshclient"
)

type Config struct {
	Type       string `json:"type"` // socks | ssh | shadowsocks
	User       string `json:"user,omitempty"`
	Password   string `json:"password,omitempty"`
	PrivateKey string `json:"privateKey,omitempty"`
	Passphrase string `json:"passphrase,omitempty"`
	Method     string `json:"method,omitempty"` // shadowsocks cipher
	HostKey    string `json:"hostKey,omitempty"`
}

// TunnelFunc opens a fresh stream through the tunnel to the backend
// service.
type TunnelFunc func(ctx context.Context) (net.Conn, error)

type Dialer struct {
	cfg    Config
	tunnel TunnelFunc
	ssh    *sshclient.Manager
}

func New(cfg Config, tunnel TunnelFunc) *Dialer {
	d := &Dialer{cfg: cfg, tunnel: tunnel}
	if cfg.Type == "ssh" {
		d.ssh = sshclient.New(sshclient.Config{
			User:       cfg.User,
			Password:   cfg.Password,
			PrivateKey: cfg.PrivateKey,
			Passphrase: cfg.Passphrase,
			HostKey:    cfg.HostKey,
		}, sshclient.TransportFunc(tunnel))
	}
	return d
}

func (d *Dialer) Dial(ctx context.Context, dest string) (net.Conn, error) {
	switch strings.ToLower(d.cfg.Type) {
	case "", "socks", "socks5":
		raw, err := d.tunnel(ctx)
		if err != nil {
			return nil, err
		}
		if err := socks5Handshake(raw, d.cfg.User, d.cfg.Password, dest); err != nil {
			raw.Close()
			return nil, err
		}
		return raw, nil
	case "ssh":
		return d.ssh.Dial(ctx, dest)
	case "shadowsocks", "ss":
		raw, err := d.tunnel(ctx)
		if err != nil {
			return nil, err
		}
		conn, err := shadowsocksDial(raw, d.cfg.Method, d.cfg.Password, dest)
		if err != nil {
			raw.Close()
			return nil, err
		}
		return conn, nil
	}
	return nil, fmt.Errorf("unsupported inner backend type %q", d.cfg.Type)
}

// --- SOCKS5 client ---

func socks5Handshake(conn net.Conn, user, password, dest string) error {
	if user != "" {
		if _, err := conn.Write([]byte{0x05, 0x02, 0x00, 0x02}); err != nil {
			return err
		}
	} else {
		if _, err := conn.Write([]byte{0x05, 0x01, 0x00}); err != nil {
			return err
		}
	}
	resp := make([]byte, 2)
	if _, err := io.ReadFull(conn, resp); err != nil {
		return err
	}
	if resp[0] != 0x05 || resp[1] == 0xFF {
		return errors.New("inner SOCKS5: no acceptable auth method")
	}
	if resp[1] == 0x02 {
		if len(user) > 255 || len(password) > 255 {
			return errors.New("inner SOCKS5: credentials too long")
		}
		auth := []byte{0x01, byte(len(user))}
		auth = append(auth, user...)
		auth = append(auth, byte(len(password)))
		auth = append(auth, password...)
		if _, err := conn.Write(auth); err != nil {
			return err
		}
		if _, err := io.ReadFull(conn, resp); err != nil {
			return err
		}
		if resp[1] != 0x00 {
			return errors.New("inner SOCKS5: authentication failed")
		}
	}
	addr, err := encodeAddr(dest)
	if err != nil {
		return err
	}
	req := append([]byte{0x05, 0x01, 0x00}, addr...)
	if _, err := conn.Write(req); err != nil {
		return err
	}
	head := make([]byte, 4)
	if _, err := io.ReadFull(conn, head); err != nil {
		return err
	}
	if head[1] != 0x00 {
		return fmt.Errorf("inner SOCKS5: connect rejected (code %d)", head[1])
	}
	// Skip bound address.
	switch head[3] {
	case 0x01:
		_, err = io.CopyN(io.Discard, conn, 4+2)
	case 0x03:
		lb := make([]byte, 1)
		if _, err := io.ReadFull(conn, lb); err != nil {
			return err
		}
		_, err = io.CopyN(io.Discard, conn, int64(lb[0])+2)
	case 0x04:
		_, err = io.CopyN(io.Discard, conn, 16+2)
	default:
		err = fmt.Errorf("inner SOCKS5: bad reply address type %d", head[3])
	}
	return err
}

func encodeAddr(dest string) ([]byte, error) {
	host, portStr, err := net.SplitHostPort(dest)
	if err != nil {
		return nil, err
	}
	port, err := strconv.Atoi(portStr)
	if err != nil {
		return nil, err
	}
	var out []byte
	if ip := net.ParseIP(host); ip != nil {
		if ip4 := ip.To4(); ip4 != nil {
			out = append([]byte{0x01}, ip4...)
		} else {
			out = append([]byte{0x04}, ip.To16()...)
		}
	} else {
		if len(host) > 255 {
			return nil, errors.New("host too long")
		}
		out = append([]byte{0x03, byte(len(host))}, host...)
	}
	var p [2]byte
	binary.BigEndian.PutUint16(p[:], uint16(port))
	return append(out, p[:]...), nil
}

// --- Shadowsocks (AEAD) client ---

func evpBytesToKey(password string, keyLen int) []byte {
	var out, prev []byte
	for len(out) < keyLen {
		h := md5.New()
		h.Write(prev)
		h.Write([]byte(password))
		prev = h.Sum(nil)
		out = append(out, prev...)
	}
	return out[:keyLen]
}

type ssConn struct {
	net.Conn
	wcipher cipher.AEAD
	rcipher cipher.AEAD
	wnonce  []byte
	rnonce  []byte
	rbuf    []byte
	wmu     sync.Mutex
}

func incrementNonce(nonce []byte) {
	for i := range nonce {
		nonce[i]++
		if nonce[i] != 0 {
			break
		}
	}
}

func (c *ssConn) Write(p []byte) (int, error) {
	c.wmu.Lock()
	defer c.wmu.Unlock()
	written := 0
	for len(p) > 0 {
		chunk := p
		if len(chunk) > 0x3FFF {
			chunk = chunk[:0x3FFF]
		}
		var lenBuf [2]byte
		binary.BigEndian.PutUint16(lenBuf[:], uint16(len(chunk)))
		sealed := c.wcipher.Seal(nil, c.wnonce, lenBuf[:], nil)
		incrementNonce(c.wnonce)
		sealed = c.wcipher.Seal(sealed, c.wnonce, chunk, nil)
		incrementNonce(c.wnonce)
		if _, err := c.Conn.Write(sealed); err != nil {
			return written, err
		}
		written += len(chunk)
		p = p[len(chunk):]
	}
	return written, nil
}

func (c *ssConn) Read(p []byte) (int, error) {
	if len(c.rbuf) == 0 {
		lenBuf := make([]byte, 2+c.rcipher.Overhead())
		if _, err := io.ReadFull(c.Conn, lenBuf); err != nil {
			return 0, err
		}
		plain, err := c.rcipher.Open(nil, c.rnonce, lenBuf, nil)
		if err != nil {
			return 0, err
		}
		incrementNonce(c.rnonce)
		size := int(binary.BigEndian.Uint16(plain))
		data := make([]byte, size+c.rcipher.Overhead())
		if _, err := io.ReadFull(c.Conn, data); err != nil {
			return 0, err
		}
		c.rbuf, err = c.rcipher.Open(nil, c.rnonce, data, nil)
		if err != nil {
			return 0, err
		}
		incrementNonce(c.rnonce)
	}
	n := copy(p, c.rbuf)
	c.rbuf = c.rbuf[n:]
	return n, nil
}

func shadowsocksDial(raw net.Conn, method, password, dest string) (net.Conn, error) {
	var keyLen int
	var newAEAD func(key []byte) (cipher.AEAD, error)
	switch strings.ToLower(method) {
	case "aes-128-gcm":
		keyLen = 16
		newAEAD = func(key []byte) (cipher.AEAD, error) {
			block, err := aes.NewCipher(key)
			if err != nil {
				return nil, err
			}
			return cipher.NewGCM(block)
		}
	case "aes-256-gcm", "":
		keyLen = 32
		newAEAD = func(key []byte) (cipher.AEAD, error) {
			block, err := aes.NewCipher(key)
			if err != nil {
				return nil, err
			}
			return cipher.NewGCM(block)
		}
	case "chacha20-ietf-poly1305":
		keyLen = 32
		newAEAD = chacha20poly1305.New
	default:
		return nil, fmt.Errorf("unsupported shadowsocks method %q", method)
	}
	masterKey := evpBytesToKey(password, keyLen)
	salt := make([]byte, keyLen)
	if _, err := rand.Read(salt); err != nil {
		return nil, err
	}
	subkey := make([]byte, keyLen)
	if _, err := io.ReadFull(hkdf.New(sha1.New, masterKey, salt, []byte("ss-subkey")), subkey); err != nil {
		return nil, err
	}
	wcipher, err := newAEAD(subkey)
	if err != nil {
		return nil, err
	}
	conn := &ssConn{
		Conn:    raw,
		wcipher: wcipher,
		wnonce:  make([]byte, wcipher.NonceSize()),
	}
	// Salt goes out in clear, then the encrypted address header.
	if _, err := raw.Write(salt); err != nil {
		return nil, err
	}
	addr, err := encodeAddr(dest)
	if err != nil {
		return nil, err
	}
	// Read the server salt lazily on first Read via a wrapper: do it now
	// in a goroutine-free way by peeking with a deadline-free read only
	// when data arrives. Simpler: wrap Read to init rcipher first.
	return &ssLazyConn{ssConn: conn, header: addr, masterKey: masterKey, keyLen: keyLen, newAEAD: newAEAD}, nil
}

type ssLazyConn struct {
	*ssConn
	header    []byte
	masterKey []byte
	keyLen    int
	newAEAD   func(key []byte) (cipher.AEAD, error)
	onceW     sync.Once
	onceR     sync.Once
	initErr   error
}

func (c *ssLazyConn) init() error {
	if err := c.writeHeader(); err != nil {
		return err
	}
	c.onceR.Do(func() {
		salt := make([]byte, c.keyLen)
		if _, err := io.ReadFull(c.ssConn.Conn, salt); err != nil {
			c.initErr = err
			return
		}
		subkey := make([]byte, c.keyLen)
		if _, err := io.ReadFull(hkdf.New(sha1.New, c.masterKey, salt, []byte("ss-subkey")), subkey); err != nil {
			c.initErr = err
			return
		}
		c.rcipher, c.initErr = c.newAEAD(subkey)
		if c.initErr == nil {
			c.rnonce = make([]byte, c.rcipher.NonceSize())
		}
	})
	return c.initErr
}

func (c *ssLazyConn) writeHeader() error {
	c.onceW.Do(func() {
		_, c.initErr = c.ssConn.Write(c.header)
	})
	return c.initErr
}

func (c *ssLazyConn) Read(p []byte) (int, error) {
	if err := c.init(); err != nil {
		return 0, err
	}
	return c.ssConn.Read(p)
}

func (c *ssLazyConn) Write(p []byte) (int, error) {
	// Header must precede payload but the server salt read must not block
	// the first write; ssConn.Write is safe before init because wcipher
	// is ready. Ensure header is sent exactly once, before payload.
	if err := c.writeHeader(); err != nil {
		return 0, err
	}
	return c.ssConn.Write(p)
}
