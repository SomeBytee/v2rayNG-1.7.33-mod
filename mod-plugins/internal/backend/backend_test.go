package backend

import (
	"context"
	"crypto/aes"
	"crypto/cipher"
	"crypto/rand"
	"crypto/rsa"
	"crypto/sha1"
	"encoding/binary"
	"io"
	"net"
	"testing"
	"time"

	"golang.org/x/crypto/hkdf"
	"golang.org/x/crypto/ssh"

	"github.com/SomeBytee/v2rayNG-1.7.33-mod/mod-plugins/internal/socks5"
)

func echoServer(t *testing.T) string {
	t.Helper()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { ln.Close() })
	go func() {
		for {
			conn, err := ln.Accept()
			if err != nil {
				return
			}
			go io.Copy(conn, conn)
		}
	}()
	return ln.Addr().String()
}

func checkEcho(t *testing.T, conn net.Conn) {
	t.Helper()
	defer conn.Close()
	conn.SetDeadline(time.Now().Add(5 * time.Second))
	if _, err := conn.Write([]byte("ping")); err != nil {
		t.Fatal(err)
	}
	buf := make([]byte, 4)
	if _, err := io.ReadFull(conn, buf); err != nil {
		t.Fatal(err)
	}
	if string(buf) != "ping" {
		t.Fatalf("got %q", buf)
	}
}

func TestSocksBackend(t *testing.T) {
	echo := echoServer(t)
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	srv := &socks5.Server{Dial: func(ctx context.Context, dest string) (net.Conn, error) {
		var d net.Dialer
		return d.DialContext(ctx, "tcp", dest)
	}}
	go srv.Serve(ln)
	dialer := New(Config{Type: "socks"}, func(ctx context.Context) (net.Conn, error) {
		var d net.Dialer
		return d.DialContext(ctx, "tcp", ln.Addr().String())
	})
	conn, err := dialer.Dial(context.Background(), echo)
	if err != nil {
		t.Fatal(err)
	}
	checkEcho(t, conn)
}

func TestSSHBackend(t *testing.T) {
	echo := echoServer(t)
	key, err := rsa.GenerateKey(rand.Reader, 2048)
	if err != nil {
		t.Fatal(err)
	}
	signer, err := ssh.NewSignerFromKey(key)
	if err != nil {
		t.Fatal(err)
	}
	serverCfg := &ssh.ServerConfig{
		PasswordCallback: func(c ssh.ConnMetadata, password []byte) (*ssh.Permissions, error) {
			if c.User() == "u" && string(password) == "p" {
				return nil, nil
			}
			return nil, io.ErrUnexpectedEOF
		},
	}
	serverCfg.AddHostKey(signer)
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	go func() {
		for {
			conn, err := ln.Accept()
			if err != nil {
				return
			}
			go func(conn net.Conn) {
				_, chans, reqs, err := ssh.NewServerConn(conn, serverCfg)
				if err != nil {
					return
				}
				go ssh.DiscardRequests(reqs)
				for ch := range chans {
					if ch.ChannelType() != "direct-tcpip" {
						ch.Reject(ssh.UnknownChannelType, "")
						continue
					}
					var payload struct {
						Host       string
						Port       uint32
						OriginHost string
						OriginPort uint32
					}
					ssh.Unmarshal(ch.ExtraData(), &payload)
					channel, requests, err := ch.Accept()
					if err != nil {
						continue
					}
					go ssh.DiscardRequests(requests)
					_ = payload
					remote, err := net.Dial("tcp", echo)
					if err != nil {
						channel.Close()
						continue
					}
					go io.Copy(remote, channel)
					go io.Copy(channel, remote)
				}
			}(conn)
		}
	}()
	dialer := New(Config{Type: "ssh", User: "u", Password: "p"},
		func(ctx context.Context) (net.Conn, error) {
			var d net.Dialer
			return d.DialContext(ctx, "tcp", ln.Addr().String())
		})
	conn, err := dialer.Dial(context.Background(), echo)
	if err != nil {
		t.Fatal(err)
	}
	checkEcho(t, conn)
}

// Minimal Shadowsocks AEAD server for the client test.
func ssServer(t *testing.T, password string) string {
	t.Helper()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { ln.Close() })
	go func() {
		for {
			conn, err := ln.Accept()
			if err != nil {
				return
			}
			go handleSS(conn, password)
		}
	}()
	return ln.Addr().String()
}

func handleSS(conn net.Conn, password string) {
	defer conn.Close()
	masterKey := evpBytesToKey(password, 32)
	salt := make([]byte, 32)
	if _, err := io.ReadFull(conn, salt); err != nil {
		return
	}
	subkey := make([]byte, 32)
	io.ReadFull(hkdf.New(sha1.New, masterKey, salt, []byte("ss-subkey")), subkey)
	block, _ := aes.NewCipher(subkey)
	rcipher, _ := cipher.NewGCM(block)
	// reply salt + wcipher
	replySalt := make([]byte, 32)
	rand.Read(replySalt)
	replySubkey := make([]byte, 32)
	io.ReadFull(hkdf.New(sha1.New, masterKey, replySalt, []byte("ss-subkey")), replySubkey)
	rblock, _ := aes.NewCipher(replySubkey)
	wcipher, _ := cipher.NewGCM(rblock)
	conn.Write(replySalt)
	server := &ssConn{Conn: conn, wcipher: wcipher, rcipher: rcipher,
		wnonce: make([]byte, wcipher.NonceSize()),
		rnonce: make([]byte, rcipher.NonceSize())}
	// read address header
	head := make([]byte, 1)
	if _, err := io.ReadFull(server, head); err != nil {
		return
	}
	var dest string
	switch head[0] {
	case 0x01:
		buf := make([]byte, 6)
		io.ReadFull(server, buf)
		dest = net.JoinHostPort(net.IP(buf[:4]).String(),
			itoa(int(binary.BigEndian.Uint16(buf[4:]))))
	case 0x03:
		lb := make([]byte, 1)
		io.ReadFull(server, lb)
		buf := make([]byte, int(lb[0])+2)
		io.ReadFull(server, buf)
		dest = net.JoinHostPort(string(buf[:len(buf)-2]),
			itoa(int(binary.BigEndian.Uint16(buf[len(buf)-2:]))))
	default:
		return
	}
	remote, err := net.Dial("tcp", dest)
	if err != nil {
		return
	}
	defer remote.Close()
	go io.Copy(remote, server)
	io.Copy(server, remote)
}

func itoa(i int) string {
	if i == 0 {
		return "0"
	}
	var digits []byte
	for i > 0 {
		digits = append([]byte{byte('0' + i%10)}, digits...)
		i /= 10
	}
	return string(digits)
}

func TestShadowsocksBackend(t *testing.T) {
	echo := echoServer(t)
	addr := ssServer(t, "secret")
	dialer := New(Config{Type: "shadowsocks", Method: "aes-256-gcm", Password: "secret"},
		func(ctx context.Context) (net.Conn, error) {
			var d net.Dialer
			return d.DialContext(ctx, "tcp", addr)
		})
	conn, err := dialer.Dial(context.Background(), echo)
	if err != nil {
		t.Fatal(err)
	}
	checkEcho(t, conn)
}
