// libslipstream is the Slipstream sidecar for v2rayNG Mod. It reads a
// JSON config file (path in argv[1]), starts a Slipstream client
// (dns-go-core, a Go port of the slipstream DNS tunnel, wire-compatible
// with the original C implementation) forwarding to the server's fixed
// upstream service, and exposes a loopback SOCKS5 proxy that chains
// the inner backend protocol (SOCKS5 / SSH / Shadowsocks) over tunnel
// streams. TCP only; UDP ASSOCIATE is rejected.
//
// Note: dns-go-core does not expose certificate pinning, so a cert in
// the profile is stored/exported but cannot be enforced by this core
// yet; the QUIC TLS layer accepts the server's (typically self-signed)
// certificate. The inner backend credentials still authenticate the
// actual proxy service.
package main

import (
	"context"
	"encoding/json"
	"fmt"
	"log"
	"net"
	"os"
	"strings"
	"time"

	slipclient "github.com/aminsaedi/dns-go-core/pkg/client"

	"github.com/SomeBytee/v2rayNG-1.7.33-mod/mod-plugins/internal/backend"
	"github.com/SomeBytee/v2rayNG-1.7.33-mod/mod-plugins/internal/socks5"
)

type config struct {
	Listen      string         `json:"listen"`
	Domain      string         `json:"domain"`
	Resolvers   []string       `json:"resolvers"`
	Congestion  string         `json:"congestion,omitempty"` // bbr | dcubic
	KeepAliveMs int            `json:"keepAliveMs,omitempty"`
	Cert        string         `json:"cert,omitempty"`
	Inner       backend.Config `json:"inner"`
}

func freePort() (int, error) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		return 0, err
	}
	defer ln.Close()
	return ln.Addr().(*net.TCPAddr).Port, nil
}

func main() {
	log.SetFlags(log.LstdFlags | log.LUTC)
	if len(os.Args) < 2 {
		log.Fatal("usage: libslipstream <config.json>")
	}
	data, err := os.ReadFile(os.Args[1])
	if err != nil {
		log.Fatal(err)
	}
	var cfg config
	if err := json.Unmarshal(data, &cfg); err != nil {
		log.Fatal(err)
	}
	if cfg.Cert != "" {
		log.Printf("slipstream: profile carries a pinned cert, but this core cannot enforce pinning yet")
	}
	internalPort, err := freePort()
	if err != nil {
		log.Fatal(err)
	}
	slipCfg := slipclient.DefaultConfig()
	slipCfg.ListenAddr = "127.0.0.1"
	slipCfg.ListenPort = internalPort
	slipCfg.Domain = cfg.Domain
	slipCfg.Resolvers = cfg.Resolvers
	switch strings.ToLower(cfg.Congestion) {
	case "dcubic":
		slipCfg.CongestionControl = slipclient.CongestionControlDCUBIC
	default:
		slipCfg.CongestionControl = slipclient.CongestionControlBBR
	}
	if cfg.KeepAliveMs > 0 {
		slipCfg.KeepAliveInterval = time.Duration(cfg.KeepAliveMs) * time.Millisecond
	}
	client, err := slipclient.New(slipCfg)
	if err != nil {
		log.Fatalf("slipstream config: %v", err)
	}
	if err := client.Start(); err != nil {
		log.Fatalf("slipstream start: %v", err)
	}
	defer client.Stop()
	log.Printf("slipstream: client up, domain %s via %v", cfg.Domain, cfg.Resolvers)

	internalAddr := fmt.Sprintf("127.0.0.1:%d", internalPort)
	tunnel := func(ctx context.Context) (net.Conn, error) {
		var d net.Dialer
		d.Timeout = 30 * time.Second
		return d.DialContext(ctx, "tcp", internalAddr)
	}
	dialer := backend.New(cfg.Inner, tunnel)
	srv := &socks5.Server{Dial: dialer.Dial}
	if err := socks5.ListenAndServe(cfg.Listen, srv); err != nil {
		log.Fatal(fmt.Errorf("slipstream sidecar: %w", err))
	}
}
