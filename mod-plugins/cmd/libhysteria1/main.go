// libhysteria1 is the Hysteria1 sidecar for v2rayNG 1.7.33 Mod. It
// reads a JSON config file (path in argv[1], written by PluginUtil)
// and exposes a loopback SOCKS5 proxy (TCP CONNECT + UDP ASSOCIATE)
// whose traffic exits through a Hysteria1 (protocol v3) server.
//
// Config interface (exact field names; null/omitted fields tolerated):
//
//	{"listen":"127.0.0.1:<port>","server":"host","port":443,
//	 "auth":"...","peer":"sni","insecure":true,"upMbps":0,
//	 "downMbps":0,"obfs":"...","alpn":["h3"],
//	 "protocol":"udp|wechat-video|faketcp"}
//
// Semantics: "auth" is the plain auth string (auth_str), sent as its
// UTF-8 bytes. An optional extra "authBase64" field is also tolerated
// (base64 auth bytes, used only when "auth" is empty) for profiles
// that store the binary form. Defaults when omitted/zero: port 443,
// peer = server host, alpn ["hysteria"], upMbps 10, downMbps 50
// (Hysteria1 requires non-zero rates), protocol "udp".
//
// Why not github.com/apernet/hysteria/core v1.3.5 (the last upstream
// Hysteria1 release, 2023-06)? It pins quic-go v0.34, whose qtls hack
// refuses to build on Go >= 1.21, and CI builds with Go 1.24. The
// maintained Hysteria1 client is mihomo's transport/hysteria
// (GPL-3.0, same licence as this app), pinned in go.mod; it speaks
// the same wire protocol and is what current Clash-family clients
// ship. Its faketcp transport needs raw sockets/iptables, so on an
// unrooted phone protocol:"faketcp" will fail at dial time with the
// OS error logged; udp and wechat-video need no privileges.
package main

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"log"
	"net"
	"os"
	"strconv"
	"strings"
	"time"

	hyCongestion "github.com/metacubex/mihomo/transport/hysteria/congestion"
	"github.com/metacubex/mihomo/transport/hysteria/core"
	"github.com/metacubex/mihomo/transport/hysteria/obfs"
	"github.com/metacubex/mihomo/transport/hysteria/transport"
	"github.com/metacubex/quic-go"
	"github.com/metacubex/quic-go/congestion"
	"github.com/metacubex/tls"

	"github.com/SomeBytee/v2rayNG-1.7.33-mod/mod-plugins/internal/socks5"
)

const mbpsToBps = 125000

// stringList tolerates a JSON array, a single string, or null.
type stringList []string

func (s *stringList) UnmarshalJSON(data []byte) error {
	if string(data) == "null" {
		*s = nil
		return nil
	}
	var arr []string
	if err := json.Unmarshal(data, &arr); err == nil {
		*s = arr
		return nil
	}
	var one string
	if err := json.Unmarshal(data, &one); err != nil {
		return err
	}
	if strings.TrimSpace(one) == "" {
		*s = nil
		return nil
	}
	*s = []string{one}
	return nil
}

type config struct {
	Listen     string     `json:"listen"`
	Server     string     `json:"server"`
	Port       int        `json:"port"`
	Auth       string     `json:"auth"`
	AuthBase64 string     `json:"authBase64,omitempty"`
	Peer       string     `json:"peer"`
	Insecure   bool       `json:"insecure"`
	UpMbps     float64    `json:"upMbps"`
	DownMbps   float64    `json:"downMbps"`
	Obfs       string     `json:"obfs"`
	ALPN       stringList `json:"alpn"`
	Protocol   string     `json:"protocol"`
}

// normalize fills defaults and validates; split out for tests.
func (c *config) normalize() error {
	c.Server = strings.TrimSpace(c.Server)
	// Tolerate "host:port" in server; an explicit port field wins.
	if host, portStr, err := net.SplitHostPort(c.Server); err == nil {
		c.Server = host
		if c.Port == 0 {
			if p, err := strconv.Atoi(portStr); err == nil {
				c.Port = p
			}
		}
	}
	if c.Server == "" {
		return fmt.Errorf("hysteria1: missing server")
	}
	if c.Port == 0 {
		c.Port = 443
	}
	if c.Port < 1 || c.Port > 65535 {
		return fmt.Errorf("hysteria1: bad port %d", c.Port)
	}
	if strings.TrimSpace(c.Listen) == "" {
		return fmt.Errorf("hysteria1: missing listen")
	}
	c.Peer = strings.TrimSpace(c.Peer)
	if c.Peer == "" {
		c.Peer = c.Server
	}
	if len(c.ALPN) == 0 {
		c.ALPN = stringList{"hysteria"}
	}
	if c.UpMbps <= 0 {
		c.UpMbps = 10
	}
	if c.DownMbps <= 0 {
		c.DownMbps = 50
	}
	switch strings.ToLower(strings.TrimSpace(c.Protocol)) {
	case "", "udp":
		c.Protocol = "udp"
	case "wechat", "wechat-video":
		c.Protocol = "wechat-video"
	case "faketcp":
		c.Protocol = "faketcp"
	default:
		return fmt.Errorf("hysteria1: unsupported protocol %q", c.Protocol)
	}
	return nil
}

func (c *config) authBytes() ([]byte, error) {
	if c.Auth != "" {
		return []byte(c.Auth), nil
	}
	if c.AuthBase64 != "" {
		b, err := base64.StdEncoding.DecodeString(c.AuthBase64)
		if err != nil {
			return nil, fmt.Errorf("hysteria1: bad authBase64: %w", err)
		}
		return b, nil
	}
	return nil, nil
}

// packetDialer is the utils.PacketDialer the mihomo client needs:
// plain UDP sockets, system resolver, IPv4 preferred (an AAAA-first
// pick on a v4-only/filtered path is a dead dial, same lesson as
// libawg's endpoint resolution).
type packetDialer struct{}

func (packetDialer) Context() context.Context { return context.Background() }

func (packetDialer) ListenPacket(rAddr net.Addr) (net.PacketConn, error) {
	network := "udp"
	if ua, ok := rAddr.(*net.UDPAddr); ok && ua.IP != nil {
		if ua.IP.To4() != nil {
			network = "udp4"
		} else {
			network = "udp6"
		}
	}
	return net.ListenPacket(network, "")
}

func (packetDialer) RemoteAddr(host string) (net.Addr, error) {
	h, portStr, err := net.SplitHostPort(host)
	if err != nil {
		return nil, err
	}
	port, err := strconv.Atoi(portStr)
	if err != nil {
		return nil, err
	}
	if ip := net.ParseIP(h); ip != nil {
		return &net.UDPAddr{IP: ip, Port: port}, nil
	}
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	ips, err := net.DefaultResolver.LookupIPAddr(ctx, h)
	if err != nil {
		return nil, err
	}
	if len(ips) == 0 {
		return nil, fmt.Errorf("hysteria1: no addresses for %s", h)
	}
	for _, ipa := range ips {
		if ipa.IP.To4() != nil {
			return &net.UDPAddr{IP: ipa.IP, Port: port}, nil
		}
	}
	return &net.UDPAddr{IP: ips[0].IP, Port: port}, nil
}

// udpAssoc adapts core.UDPConn to net.PacketConn for the SOCKS5
// server, which dials one association per destination and then calls
// WriteTo(payload, nil).
type udpAssoc struct {
	conn core.UDPConn
	dest string
}

func (u *udpAssoc) ReadFrom(p []byte) (int, net.Addr, error) {
	data, addrStr, err := u.conn.ReadFrom()
	if err != nil {
		return 0, nil, err
	}
	addr, err := net.ResolveUDPAddr("udp", addrStr)
	if err != nil {
		addr = &net.UDPAddr{}
	}
	return copy(p, data), addr, nil
}

func (u *udpAssoc) WriteTo(p []byte, addr net.Addr) (int, error) {
	dest := u.dest
	if addr != nil {
		dest = addr.String()
	}
	if err := u.conn.WriteTo(p, dest); err != nil {
		return 0, err
	}
	return len(p), nil
}

func (u *udpAssoc) Close() error                       { return u.conn.Close() }
func (u *udpAssoc) LocalAddr() net.Addr                { return u.conn.LocalAddr() }
func (u *udpAssoc) SetDeadline(t time.Time) error      { return u.conn.SetDeadline(t) }
func (u *udpAssoc) SetReadDeadline(t time.Time) error  { return u.conn.SetReadDeadline(t) }
func (u *udpAssoc) SetWriteDeadline(t time.Time) error { return u.conn.SetWriteDeadline(t) }

func main() {
	log.SetFlags(log.LstdFlags | log.LUTC)
	if len(os.Args) < 2 {
		log.Fatal("usage: libhysteria1 <config.json>")
	}
	data, err := os.ReadFile(os.Args[1])
	if err != nil {
		log.Fatal(err)
	}
	var cfg config
	if err := json.Unmarshal(data, &cfg); err != nil {
		log.Fatal(err)
	}
	if err := cfg.normalize(); err != nil {
		log.Fatal(err)
	}
	auth, err := cfg.authBytes()
	if err != nil {
		log.Fatal(err)
	}
	if cfg.Protocol == "faketcp" {
		log.Printf("hysteria1: protocol faketcp needs raw sockets/iptables; expect failure on an unrooted phone")
	}

	tlsConfig := &tls.Config{
		ServerName:         cfg.Peer,
		InsecureSkipVerify: cfg.Insecure, //nolint:gosec // profile-controlled, like every other sidecar
		NextProtos:         []string(cfg.ALPN),
		MinVersion:         tls.VersionTLS13,
	}
	quicConfig := &quic.Config{
		InitialStreamReceiveWindow:     15728640 / 10,
		MaxStreamReceiveWindow:         15728640,
		InitialConnectionReceiveWindow: 67108864 / 10,
		MaxConnectionReceiveWindow:     67108864,
		HandshakeIdleTimeout:           10 * time.Second,
		MaxIdleTimeout:                 60 * time.Second,
		KeepAlivePeriod:                10 * time.Second,
		EnableDatagrams:                true,
	}
	var obfuscator obfs.Obfuscator
	if cfg.Obfs != "" {
		obfuscator = obfs.NewXPlusObfuscator([]byte(cfg.Obfs))
	}
	addr := net.JoinHostPort(cfg.Server, strconv.Itoa(cfg.Port))
	// Lazy client: the QUIC session (and auth) happens on first dial
	// and reconnects on failure, so the SOCKS port opens instantly
	// for the app's port-wait and real-ping.
	client, err := core.NewClient(
		addr, "", cfg.Protocol, auth, tlsConfig, quicConfig,
		&transport.ClientTransport{},
		uint64(cfg.UpMbps*mbpsToBps), uint64(cfg.DownMbps*mbpsToBps),
		func(refBPS uint64) congestion.CongestionControl {
			return hyCongestion.NewBrutalSender(congestion.ByteCount(refBPS))
		},
		obfuscator, 10*time.Second, false,
	)
	if err != nil {
		log.Fatalf("hysteria1 config: %v", err)
	}
	defer client.Close()
	log.Printf("hysteria1: server %s peer %s protocol %s up %.0fMbps down %.0fMbps insecure %v alpn %v obfs %v",
		addr, cfg.Peer, cfg.Protocol, cfg.UpMbps, cfg.DownMbps, cfg.Insecure, []string(cfg.ALPN), cfg.Obfs != "")

	dialer := packetDialer{}
	srv := &socks5.Server{
		Dial: func(ctx context.Context, dest string) (net.Conn, error) {
			host, portStr, err := net.SplitHostPort(dest)
			if err != nil {
				return nil, err
			}
			port, err := strconv.ParseUint(portStr, 10, 16)
			if err != nil {
				return nil, err
			}
			return client.DialTCP(host, uint16(port), dialer)
		},
		DialUDP: func(ctx context.Context, dest string) (net.PacketConn, error) {
			conn, err := client.DialUDP(dialer)
			if err != nil {
				return nil, err
			}
			return &udpAssoc{conn: conn, dest: dest}, nil
		},
	}
	if err := socks5.ListenAndServe(cfg.Listen, srv); err != nil {
		log.Fatal(fmt.Errorf("hysteria1 sidecar: %w", err))
	}
}
