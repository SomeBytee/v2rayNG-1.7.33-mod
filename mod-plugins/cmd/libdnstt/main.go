// libdnstt is the DNSTT sidecar for v2rayNG Mod. It reads a JSON config
// file (path in argv[1]), opens a DNSTT session to the tunnel server
// and exposes a loopback SOCKS5 proxy. Each destination is dialed by
// speaking the inner backend protocol (SOCKS5 / SSH / Shadowsocks) over
// a fresh tunnel stream, because the DNSTT server forwards to one fixed
// upstream service. TCP only; UDP ASSOCIATE is rejected.
package main

import (
	"encoding/json"
	"fmt"
	"log"
	"os"

	"github.com/SomeBytee/v2rayNG-1.7.33-mod/mod-plugins/internal/backend"
	"github.com/SomeBytee/v2rayNG-1.7.33-mod/mod-plugins/internal/dnsttclient"
	"github.com/SomeBytee/v2rayNG-1.7.33-mod/mod-plugins/internal/socks5"
)

type config struct {
	Listen       string         `json:"listen"`
	Domain       string         `json:"domain"`
	Pubkey       string         `json:"pubkey"`
	ResolverMode string         `json:"resolverMode"` // udp | doh | dot
	Resolver     string         `json:"resolver"`
	Inner        backend.Config `json:"inner"`
}

func main() {
	log.SetFlags(log.LstdFlags | log.LUTC)
	if len(os.Args) < 2 {
		log.Fatal("usage: libdnstt <config.json>")
	}
	data, err := os.ReadFile(os.Args[1])
	if err != nil {
		log.Fatal(err)
	}
	var cfg config
	if err := json.Unmarshal(data, &cfg); err != nil {
		log.Fatal(err)
	}
	client := dnsttclient.New(dnsttclient.Config{
		Domain:   cfg.Domain,
		Pubkey:   cfg.Pubkey,
		Mode:     cfg.ResolverMode,
		Resolver: cfg.Resolver,
	})
	dialer := backend.New(cfg.Inner, client.OpenStream)
	srv := &socks5.Server{Dial: dialer.Dial}
	if err := socks5.ListenAndServe(cfg.Listen, srv); err != nil {
		log.Fatal(fmt.Errorf("dnstt sidecar: %w", err))
	}
}
