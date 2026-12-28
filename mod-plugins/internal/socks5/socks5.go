// Package socks5 is a minimal loopback SOCKS5 server used by the mod
// plugin sidecars. TCP CONNECT is always supported; UDP ASSOCIATE is
// supported when a UDP dialer is provided.
package socks5

import (
	"context"
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"log"
	"net"
	"strconv"
	"sync"
	"time"
)

// DialFunc dials dest ("host:port") over TCP through the tunnel.
type DialFunc func(ctx context.Context, dest string) (net.Conn, error)

// UDPDialFunc opens a UDP association to dest ("host:port") through the
// tunnel. The returned PacketConn must deliver datagrams from dest.
type UDPDialFunc func(ctx context.Context, dest string) (net.PacketConn, error)

type Server struct {
	Dial    DialFunc
	DialUDP UDPDialFunc // nil = UDP not supported
}

func (s *Server) Serve(ln net.Listener) error {
	for {
		conn, err := ln.Accept()
		if err != nil {
			return err
		}
		go s.handle(conn)
	}
}

func readFull(conn net.Conn, buf []byte) error {
	_, err := io.ReadFull(conn, buf)
	return err
}

func (s *Server) handle(conn net.Conn) {
	defer conn.Close()
	conn.SetDeadline(time.Now().Add(30 * time.Second))
	head := make([]byte, 2)
	if err := readFull(conn, head); err != nil {
		return
	}
	if head[0] != 0x05 {
		return
	}
	methods := make([]byte, int(head[1]))
	if err := readFull(conn, methods); err != nil {
		return
	}
	// No authentication: the listener is loopback-only and Xray is the
	// only client.
	if _, err := conn.Write([]byte{0x05, 0x00}); err != nil {
		return
	}
	req := make([]byte, 4)
	if err := readFull(conn, req); err != nil {
		return
	}
	if req[0] != 0x05 {
		return
	}
	cmd, atyp := req[1], req[3]
	dest, err := readAddr(conn, atyp)
	if err != nil {
		return
	}
	switch cmd {
	case 0x01: // CONNECT
		s.handleConnect(conn, dest)
	case 0x03: // UDP ASSOCIATE
		s.handleUDPAssociate(conn)
	default:
		reply(conn, 0x07)
	}
}

func readAddr(conn net.Conn, atyp byte) (string, error) {
	switch atyp {
	case 0x01:
		buf := make([]byte, 4+2)
		if err := readFull(conn, buf); err != nil {
			return "", err
		}
		return net.JoinHostPort(net.IP(buf[:4]).String(),
			strconv.Itoa(int(binary.BigEndian.Uint16(buf[4:])))), nil
	case 0x03:
		lb := make([]byte, 1)
		if err := readFull(conn, lb); err != nil {
			return "", err
		}
		buf := make([]byte, int(lb[0])+2)
		if err := readFull(conn, buf); err != nil {
			return "", err
		}
		return net.JoinHostPort(string(buf[:len(buf)-2]),
			strconv.Itoa(int(binary.BigEndian.Uint16(buf[len(buf)-2:])))), nil
	case 0x04:
		buf := make([]byte, 16+2)
		if err := readFull(conn, buf); err != nil {
			return "", err
		}
		return net.JoinHostPort(net.IP(buf[:16]).String(),
			strconv.Itoa(int(binary.BigEndian.Uint16(buf[16:])))), nil
	}
	return "", fmt.Errorf("unsupported address type %d", atyp)
}

func reply(conn net.Conn, code byte) {
	conn.Write([]byte{0x05, code, 0x00, 0x01, 0, 0, 0, 0, 0, 0})
}

func (s *Server) handleConnect(conn net.Conn, dest string) {
	ctx, cancel := context.WithTimeout(context.Background(), 60*time.Second)
	remote, err := s.Dial(ctx, dest)
	cancel()
	if err != nil {
		log.Printf("socks5 dial %s: %v", dest, err)
		reply(conn, 0x05)
		return
	}
	defer remote.Close()
	conn.SetDeadline(time.Time{})
	reply(conn, 0x00)
	relay(conn, remote)
}

func relay(a, b net.Conn) {
	var wg sync.WaitGroup
	wg.Add(2)
	go func() {
		defer wg.Done()
		io.Copy(b, a)
		if tc, ok := b.(*net.TCPConn); ok {
			tc.CloseWrite()
		} else {
			b.Close()
		}
	}()
	go func() {
		defer wg.Done()
		io.Copy(a, b)
		if tc, ok := a.(*net.TCPConn); ok {
			tc.CloseWrite()
		} else {
			a.Close()
		}
	}()
	wg.Wait()
}

func (s *Server) handleUDPAssociate(conn net.Conn) {
	if s.DialUDP == nil {
		reply(conn, 0x07) // command not supported (TCP-only tunnel)
		return
	}
	udp, err := net.ListenPacket("udp", "127.0.0.1:0")
	if err != nil {
		reply(conn, 0x01)
		return
	}
	defer udp.Close()
	addr := udp.LocalAddr().(*net.UDPAddr)
	resp := []byte{0x05, 0x00, 0x00, 0x01}
	resp = append(resp, addr.IP.To4()...)
	var port [2]byte
	binary.BigEndian.PutUint16(port[:], uint16(addr.Port))
	resp = append(resp, port[:]...)
	conn.SetDeadline(time.Time{})
	if _, err := conn.Write(resp); err != nil {
		return
	}
	// Association lives as long as the TCP control connection.
	done := make(chan struct{})
	go func() {
		io.Copy(io.Discard, conn)
		close(done)
		udp.Close()
	}()

	type assoc struct {
		pc net.PacketConn
	}
	var mu sync.Mutex
	assocs := map[string]*assoc{}
	buf := make([]byte, 65535)
	for {
		n, clientAddr, err := udp.ReadFrom(buf)
		if err != nil {
			select {
			case <-done:
				return
			default:
				return
			}
		}
		pkt := append([]byte(nil), buf[:n]...)
		go func() {
			dest, payload, err := parseUDPDatagram(pkt)
			if err != nil {
				return
			}
			mu.Lock()
			a, ok := assocs[dest]
			if !ok {
				ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
				pc, err := s.DialUDP(ctx, dest)
				cancel()
				if err != nil {
					mu.Unlock()
					log.Printf("socks5 udp dial %s: %v", dest, err)
					return
				}
				a = &assoc{pc: pc}
				assocs[dest] = a
				go func(dest string, pc net.PacketConn) {
					rbuf := make([]byte, 65535)
					for {
						rn, _, err := pc.ReadFrom(rbuf)
						if err != nil {
							return
						}
						out, err := buildUDPDatagram(dest, rbuf[:rn])
						if err != nil {
							return
						}
						udp.WriteTo(out, clientAddr)
					}
				}(dest, pc)
			}
			mu.Unlock()
			a.pc.WriteTo(payload, nil)
		}()
	}
}

func parseUDPDatagram(pkt []byte) (string, []byte, error) {
	if len(pkt) < 4 || pkt[2] != 0x00 {
		return "", nil, errors.New("bad udp datagram")
	}
	atyp := pkt[3]
	rest := pkt[4:]
	switch atyp {
	case 0x01:
		if len(rest) < 6 {
			return "", nil, errors.New("short udp datagram")
		}
		return net.JoinHostPort(net.IP(rest[:4]).String(),
			strconv.Itoa(int(binary.BigEndian.Uint16(rest[4:6])))), rest[6:], nil
	case 0x03:
		if len(rest) < 1 || len(rest) < 1+int(rest[0])+2 {
			return "", nil, errors.New("short udp datagram")
		}
		l := int(rest[0])
		return net.JoinHostPort(string(rest[1:1+l]),
			strconv.Itoa(int(binary.BigEndian.Uint16(rest[1+l:3+l])))), rest[3+l:], nil
	case 0x04:
		if len(rest) < 18 {
			return "", nil, errors.New("short udp datagram")
		}
		return net.JoinHostPort(net.IP(rest[:16]).String(),
			strconv.Itoa(int(binary.BigEndian.Uint16(rest[16:18])))), rest[18:], nil
	}
	return "", nil, fmt.Errorf("unsupported address type %d", atyp)
}

func buildUDPDatagram(dest string, payload []byte) ([]byte, error) {
	host, portStr, err := net.SplitHostPort(dest)
	if err != nil {
		return nil, err
	}
	port, err := strconv.Atoi(portStr)
	if err != nil {
		return nil, err
	}
	out := []byte{0, 0, 0}
	if ip := net.ParseIP(host); ip != nil {
		if ip4 := ip.To4(); ip4 != nil {
			out = append(out, 0x01)
			out = append(out, ip4...)
		} else {
			out = append(out, 0x04)
			out = append(out, ip.To16()...)
		}
	} else {
		if len(host) > 255 {
			return nil, errors.New("host too long")
		}
		out = append(out, 0x03, byte(len(host)))
		out = append(out, host...)
	}
	var p [2]byte
	binary.BigEndian.PutUint16(p[:], uint16(port))
	out = append(out, p[:]...)
	out = append(out, payload...)
	return out, nil
}

// ListenAndServe is a small helper for sidecar mains.
func ListenAndServe(addr string, s *Server) error {
	ln, err := net.Listen("tcp", addr)
	if err != nil {
		return err
	}
	log.Printf("socks5 listening on %s", ln.Addr())
	return s.Serve(ln)
}
