// libawg is the AmneziaWG sidecar for v2rayNG Mod. It reads a JSON
// config file (path in argv[1]), brings up a userspace AmneziaWG device
// (amneziawg-go) on a gVisor netstack — no TUN device, no root — and
// exposes a loopback SOCKS5 proxy (TCP CONNECT + UDP ASSOCIATE) whose
// traffic exits through the tunnel.
package main

import (
	"context"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"log"
	"net"
	"net/netip"
	"os"
	"strconv"
	"strings"
	"time"

	"github.com/amnezia-vpn/amneziawg-go/conn"
	"github.com/amnezia-vpn/amneziawg-go/device"
	"github.com/amnezia-vpn/amneziawg-go/tun/netstack"

	"github.com/SomeBytee/v2rayNG-1.7.33-mod/mod-plugins/internal/socks5"
)

type config struct {
	Listen       string   `json:"listen"`
	PrivateKey   string   `json:"privateKey"`
	PublicKey    string   `json:"publicKey"`
	PresharedKey string   `json:"presharedKey,omitempty"`
	Endpoint     string   `json:"endpoint"`
	Addresses    []string `json:"addresses"`
	DNS          []string `json:"dns,omitempty"`
	MTU          int      `json:"mtu,omitempty"`
	AllowedIPs   []string `json:"allowedIps,omitempty"`
	Keepalive    int      `json:"keepalive,omitempty"`
	Reserved     []int    `json:"reserved,omitempty"`
	Jc           *int     `json:"jc,omitempty"`
	Jmin         *int     `json:"jmin,omitempty"`
	Jmax         *int     `json:"jmax,omitempty"`
	S1           *int     `json:"s1,omitempty"`
	S2           *int     `json:"s2,omitempty"`
	S3           *int     `json:"s3,omitempty"`
	S4           *int     `json:"s4,omitempty"`
	H1           string   `json:"h1,omitempty"`
	H2           string   `json:"h2,omitempty"`
	H3           string   `json:"h3,omitempty"`
	H4           string   `json:"h4,omitempty"`
	I1           string   `json:"i1,omitempty"`
	I2           string   `json:"i2,omitempty"`
	I3           string   `json:"i3,omitempty"`
	I4           string   `json:"i4,omitempty"`
	I5           string   `json:"i5,omitempty"`
}

func keyHex(b64 string) (string, error) {
	raw, err := base64.StdEncoding.DecodeString(strings.TrimSpace(b64))
	if err != nil {
		// Accept hex keys too.
		if _, herr := hex.DecodeString(strings.TrimSpace(b64)); herr == nil && len(strings.TrimSpace(b64)) == 64 {
			return strings.ToLower(strings.TrimSpace(b64)), nil
		}
		return "", err
	}
	if len(raw) != 32 {
		return "", fmt.Errorf("key length %d, want 32", len(raw))
	}
	return hex.EncodeToString(raw), nil
}

func parseAddrs(list []string) ([]netip.Addr, error) {
	var out []netip.Addr
	for _, item := range list {
		item = strings.TrimSpace(item)
		if item == "" {
			continue
		}
		if strings.Contains(item, "/") {
			prefix, err := netip.ParsePrefix(item)
			if err != nil {
				return nil, err
			}
			out = append(out, prefix.Addr())
			continue
		}
		addr, err := netip.ParseAddr(item)
		if err != nil {
			return nil, err
		}
		out = append(out, addr)
	}
	return out, nil
}

func main() {
	log.SetFlags(log.LstdFlags | log.LUTC)
	if len(os.Args) < 2 {
		log.Fatal("usage: libawg <config.json>")
	}
	data, err := os.ReadFile(os.Args[1])
	if err != nil {
		log.Fatal(err)
	}
	var cfg config
	if err := json.Unmarshal(data, &cfg); err != nil {
		log.Fatal(err)
	}
	// Clamp MTU to 1280 like Nekoray's wgcore default: larger values
	// fragment/blackhole on mobile and filtered paths.
	if cfg.MTU == 0 || cfg.MTU > 1280 {
		cfg.MTU = 1280
	}
	if cfg.Keepalive <= 0 {
		// Conf without PersistentKeepalive still needs NAT pinhole.
		cfg.Keepalive = 25
	}
	localAddrs, err := parseAddrs(cfg.Addresses)
	if err != nil || len(localAddrs) == 0 {
		log.Fatalf("bad interface addresses %v: %v", cfg.Addresses, err)
	}
	var dnsAddrs []netip.Addr
	for _, d := range cfg.DNS {
		d = strings.TrimSpace(d)
		if h, _, err := net.SplitHostPort(d); err == nil {
			d = h // strip :53
		}
		if ip, err := netip.ParseAddr(d); err == nil {
			dnsAddrs = append(dnsAddrs, ip)
		} else {
			log.Printf("awg: skipping non-IP DNS entry %q", d)
		}
	}
	if len(dnsAddrs) == 0 {
		dnsAddrs = []netip.Addr{
			netip.MustParseAddr("1.1.1.1"),
			netip.MustParseAddr("8.8.8.8"),
		}
	}

	tunDev, tnet, err := netstack.CreateNetTUN(localAddrs, dnsAddrs, cfg.MTU)
	if err != nil {
		log.Fatal(err)
	}
	bind := &simpleBind{}
	for i := 0; i < 3 && i < len(cfg.Reserved); i++ {
		bind.reserved[i] = byte(cfg.Reserved[i])
	}
	dev := device.NewDevice(tunDev, bind,
		device.NewLogger(device.LogLevelError, "awg: "))

	privHex, err := keyHex(cfg.PrivateKey)
	if err != nil {
		log.Fatalf("private key: %v", err)
	}
	pubHex, err := keyHex(cfg.PublicKey)
	if err != nil {
		log.Fatalf("public key: %v", err)
	}
	var ipc strings.Builder
	fmt.Fprintf(&ipc, "private_key=%s\n", privHex)
	writeInt := func(name string, v *int) {
		if v != nil {
			fmt.Fprintf(&ipc, "%s=%d\n", name, *v)
		}
	}
	writeInt("jc", cfg.Jc)
	writeInt("jmin", cfg.Jmin)
	writeInt("jmax", cfg.Jmax)
	writeInt("s1", cfg.S1)
	writeInt("s2", cfg.S2)
	writeInt("s3", cfg.S3)
	writeInt("s4", cfg.S4)
	writeStr := func(name, v string) {
		if strings.TrimSpace(v) != "" {
			fmt.Fprintf(&ipc, "%s=%s\n", name, strings.TrimSpace(v))
		}
	}
	writeStr("h1", cfg.H1)
	writeStr("h2", cfg.H2)
	writeStr("h3", cfg.H3)
	writeStr("h4", cfg.H4)
	writeStr("i1", cfg.I1)
	writeStr("i2", cfg.I2)
	writeStr("i3", cfg.I3)
	writeStr("i4", cfg.I4)
	writeStr("i5", cfg.I5)
	ipc.WriteString("replace_peers=true\n")
	fmt.Fprintf(&ipc, "public_key=%s\n", pubHex)
	if cfg.PresharedKey != "" {
		pskHex, err := keyHex(cfg.PresharedKey)
		if err != nil {
			log.Fatalf("preshared key: %v", err)
		}
		fmt.Fprintf(&ipc, "preshared_key=%s\n", pskHex)
	}
	endpoint := resolveEndpoint(cfg.Endpoint)
	fmt.Fprintf(&ipc, "endpoint=%s\n", endpoint)
	allowed := cfg.AllowedIPs
	if len(allowed) == 0 {
		allowed = []string{"0.0.0.0/0", "::/0"}
	}
	ipc.WriteString("replace_allowed_ips=true\n")
	for _, cidr := range allowed {
		cidr = strings.TrimSpace(cidr)
		if cidr == "" {
			continue
		}
		if !strings.Contains(cidr, "/") {
			if strings.Contains(cidr, ":") {
				cidr += "/128"
			} else {
				cidr += "/32"
			}
		}
		fmt.Fprintf(&ipc, "allowed_ip=%s\n", cidr)
	}
	fmt.Fprintf(&ipc, "persistent_keepalive_interval=%d\n", cfg.Keepalive)
	if err := dev.IpcSet(ipc.String()); err != nil {
		log.Fatalf("configuring AmneziaWG device: %v", err)
	}
	if err := dev.Up(); err != nil {
		log.Fatalf("bringing AmneziaWG device up: %v", err)
	}
	log.Printf("awg: device up, endpoint %s mtu=%d keepalive=%d dns=%v",
		endpoint, cfg.MTU, cfg.Keepalive, dnsAddrs)
	go warmup(tnet, dnsAddrs)
	go statusLogger(dev)

	resolveAll := func(dest string) ([]netip.AddrPort, error) {
		host, portStr, err := net.SplitHostPort(dest)
		if err != nil {
			return nil, err
		}
		port, err := strconv.Atoi(portStr)
		if err != nil {
			return nil, err
		}
		if ip, err := netip.ParseAddr(host); err == nil {
			return []netip.AddrPort{netip.AddrPortFrom(ip, uint16(port))}, nil
		}
		// Resolve inside the tunnel so DNS does not leak, with timeout.
		type res struct {
			addrs []string
			err   error
		}
		ch := make(chan res, 1)
		go func() {
			a, e := tnet.LookupHost(host)
			ch <- res{a, e}
		}()
		var addrs []string
		select {
		case r := <-ch:
			if r.err != nil || len(r.addrs) == 0 {
				return nil, fmt.Errorf("resolving %s in tunnel: %v", host, r.err)
			}
			addrs = r.addrs
		case <-time.After(5 * time.Second):
			return nil, fmt.Errorf("resolving %s in tunnel: timeout", host)
		}
		// Prefer families the tunnel actually has addresses for;
		// AAAA-first + v4-only tunnel was a dead dial.
		hasV4, hasV6 := false, false
		for _, a := range localAddrs {
			if a.Is4() {
				hasV4 = true
			} else {
				hasV6 = true
			}
		}
		var v4, v6 []netip.AddrPort
		for _, s := range addrs {
			ip, err := netip.ParseAddr(s)
			if err != nil {
				continue
			}
			ap := netip.AddrPortFrom(ip, uint16(port))
			if ip.Is4() {
				v4 = append(v4, ap)
			} else {
				v6 = append(v6, ap)
			}
		}
		var out []netip.AddrPort
		if hasV4 {
			out = append(out, v4...)
		}
		if hasV6 {
			out = append(out, v6...)
		}
		if len(out) == 0 {
			out = append(v4, v6...)
		}
		if len(out) == 0 {
			return nil, fmt.Errorf("resolving %s: no usable addresses", host)
		}
		return out, nil
	}

	srv := &socks5.Server{
		Dial: func(ctx context.Context, dest string) (net.Conn, error) {
			candidates, err := resolveAll(dest)
			if err != nil {
				return nil, err
			}
			var lastErr error
			for _, addrPort := range candidates {
				dctx, cancel := context.WithTimeout(ctx, 10*time.Second)
				conn, err := tnet.DialContextTCPAddrPort(dctx, addrPort)
				cancel()
				if err == nil {
					return conn, nil
				}
				lastErr = err
			}
			return nil, lastErr
		},
		DialUDP: func(ctx context.Context, dest string) (net.PacketConn, error) {
			candidates, err := resolveAll(dest)
			addrPort := netip.AddrPort{}
			if err == nil && len(candidates) > 0 {
				addrPort = candidates[0]
			}
			if err != nil {
				return nil, err
			}
			udpConn, err := tnet.DialUDPAddrPort(netip.AddrPort{}, addrPort)
			if err != nil {
				return nil, err
			}
			return &connectedPacketConn{Conn: udpConn, remote: addrPort}, nil
		},
	}
	if err := socks5.ListenAndServe(cfg.Listen, srv); err != nil {
		log.Fatal(fmt.Errorf("awg sidecar: %w", err))
	}
}

// connectedPacketConn adapts a connected gonet UDP conn to PacketConn.
type connectedPacketConn struct {
	net.Conn
	remote netip.AddrPort
}

func (c *connectedPacketConn) ReadFrom(p []byte) (int, net.Addr, error) {
	n, err := c.Conn.Read(p)
	return n, net.UDPAddrFromAddrPort(c.remote), err
}

func (c *connectedPacketConn) WriteTo(p []byte, _ net.Addr) (int, error) {
	return c.Conn.Write(p)
}

// resolveEndpoint resolves a hostname endpoint OUTSIDE the tunnel
// (system resolver, IPv4 preferred) like Nekoray's direct mapping.
// IP endpoints pass through unchanged.
func resolveEndpoint(endpoint string) string {
	host, port, err := net.SplitHostPort(endpoint)
	if err != nil {
		return endpoint
	}
	if ip, err := netip.ParseAddr(host); err == nil {
		return net.JoinHostPort(ip.String(), port)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	ips, err := net.DefaultResolver.LookupIPAddr(ctx, host)
	if err != nil || len(ips) == 0 {
		log.Printf("awg: endpoint resolve %s failed: %v (using hostname)", host, err)
		return endpoint
	}
	for _, ipa := range ips {
		if ipa.IP.To4() != nil {
			log.Printf("awg: endpoint %s resolved to %s", host, ipa.IP)
			return net.JoinHostPort(ipa.IP.String(), port)
		}
	}
	log.Printf("awg: endpoint %s resolved to %s", host, ips[0].IP)
	return net.JoinHostPort(ips[0].IP.String(), port)
}

// warmup sends DNS queries through the tunnel until one answers, so
// the handshake completes at startup instead of on first user packet
// (Nekoray wgcore pattern: retry 700ms, up to 25s).
func warmup(tnet *netstack.Net, dnsAddrs []netip.Addr) {
	if len(dnsAddrs) == 0 {
		return
	}
	query := []byte{
		0x12, 0x34, 0x01, 0x00, 0x00, 0x01, 0x00, 0x00,
		0x00, 0x00, 0x00, 0x00,
		7, 'e', 'x', 'a', 'm', 'p', 'l', 'e',
		3, 'c', 'o', 'm', 0x00, 0x00, 0x01, 0x00, 0x01,
	}
	deadline := time.Now().Add(25 * time.Second)
	for time.Now().Before(deadline) {
		for _, dns := range dnsAddrs {
			conn, err := tnet.DialUDPAddrPort(
				netip.AddrPort{}, netip.AddrPortFrom(dns, 53))
			if err != nil {
				continue
			}
			_ = conn.SetDeadline(time.Now().Add(3 * time.Second))
			if _, err := conn.Write(query); err == nil {
				buf := make([]byte, 512)
				if _, err := conn.Read(buf); err == nil {
					log.Printf("awg: handshake warmup OK (DNS via %s)", dns)
					_ = conn.Close()
					return
				}
			}
			_ = conn.Close()
		}
		time.Sleep(700 * time.Millisecond)
	}
	log.Printf("awg: handshake warmup timed out after 25s (no DNS response through tunnel)")
}

// statusLogger logs first handshake completion + rx/tx so failures
// are diagnosable from the app log.
func statusLogger(dev *device.Device) {
	reported := false
	for i := 0; i < 30; i++ {
		time.Sleep(2 * time.Second)
		out, err := dev.IpcGet()
		if err != nil {
			continue
		}
		var handshake, rx, tx string
		for _, line := range strings.Split(out, "\n") {
			k, v, ok := strings.Cut(line, "=")
			if !ok {
				continue
			}
			switch k {
			case "last_handshake_time_sec":
				handshake = v
			case "rx_bytes":
				rx = v
			case "tx_bytes":
				tx = v
			}
		}
		if handshake != "" && handshake != "0" && !reported {
			age := time.Now().Unix()
			if hs, err := strconv.ParseInt(handshake, 10, 64); err == nil {
				age -= hs
			}
			log.Printf("awg: handshake complete, last_handshake_age=%ds rx=%s tx=%s", age, rx, tx)
			reported = true
			return
		}
	}
	if !reported {
		log.Printf("awg: no handshake after 60s (check endpoint/keys/params)")
	}
}

// simpleBind is a minimal conn.Bind: one dual-stack UDP socket,
// BatchSize 1, plain WriteTo per packet. The default bind uses
// sendmmsg/GSO batching which fails on some kernels/sandboxes
// ("sendmmsg: operation not permitted" = handshake never leaves).
// Nekoray's wgcore uses the same approach. It also injects WARP
// reserved bytes into header bytes 1-3 for plain WireGuard.
type simpleEndpoint struct{ dst netip.AddrPort }

func (e *simpleEndpoint) ClearSrc()           {}
func (e *simpleEndpoint) SrcToString() string { return "" }
func (e *simpleEndpoint) DstToString() string { return e.dst.String() }
func (e *simpleEndpoint) DstIP() netip.Addr   { return e.dst.Addr() }
func (e *simpleEndpoint) SrcIP() netip.Addr   { return netip.Addr{} }
func (e *simpleEndpoint) DstToBytes() []byte {
	b := e.dst.Addr().As16()
	port := e.dst.Port()
	return append(b[:], byte(port>>8), byte(port))
}

type simpleBind struct {
	conn     *net.UDPConn
	reserved [3]byte
}

func (b *simpleBind) Open(port uint16) ([]conn.ReceiveFunc, uint16, error) {
	if b.conn != nil {
		return nil, 0, conn.ErrBindAlreadyOpen
	}
	c, err := net.ListenUDP("udp", &net.UDPAddr{Port: int(port)})
	if err != nil {
		return nil, 0, err
	}
	b.conn = c
	actual := uint16(c.LocalAddr().(*net.UDPAddr).Port)
	recv := func(packets [][]byte, sizes []int, eps []conn.Endpoint) (int, error) {
		n, addr, err := c.ReadFromUDPAddrPort(packets[0])
		if err != nil {
			return 0, err
		}
		sizes[0] = n
		eps[0] = &simpleEndpoint{dst: addr}
		return 1, nil
	}
	return []conn.ReceiveFunc{recv}, actual, nil
}

func (b *simpleBind) Close() error {
	if b.conn == nil {
		return nil
	}
	err := b.conn.Close()
	b.conn = nil
	return err
}

func (b *simpleBind) SetMark(mark uint32) error { return nil }
func (b *simpleBind) BatchSize() int            { return 1 }

func (b *simpleBind) Send(bufs [][]byte, ep conn.Endpoint) error {
	dst := ep.(*simpleEndpoint).dst
	for _, buf := range bufs {
		if len(buf) >= 4 && (b.reserved != [3]byte{}) {
			buf[1], buf[2], buf[3] = b.reserved[0], b.reserved[1], b.reserved[2]
		}
		if _, err := b.conn.WriteToUDPAddrPort(buf, dst); err != nil {
			return err
		}
	}
	return nil
}

func (b *simpleBind) ParseEndpoint(s string) (conn.Endpoint, error) {
	ap, err := netip.ParseAddrPort(s)
	if err != nil {
		return nil, err
	}
	return &simpleEndpoint{dst: ap}, nil
}
