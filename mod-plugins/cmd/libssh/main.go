// libssh is the SSH tunnel sidecar for v2rayNG Mod. It reads a JSON
// config file (path in argv[1]), connects to the SSH server and exposes
// a loopback SOCKS5 proxy whose destinations are dialed through SSH
// direct-tcpip channels. TCP only; UDP ASSOCIATE is rejected.
package main

import (
	"context"
	"encoding/json"
	"fmt"
	"log"
	"net"
	"os"
	"strconv"
	"time"

	"github.com/SomeBytee/v2rayNG-1.7.33-mod/mod-plugins/internal/socks5"
	"github.com/SomeBytee/v2rayNG-1.7.33-mod/mod-plugins/internal/sshclient"
)

type config struct {
	Listen string `json:"listen"`
	Server string `json:"server"`
	Port   int    `json:"port"`
	sshclient.Config
}

func main() {
	log.SetFlags(log.LstdFlags | log.LUTC)
	if len(os.Args) < 2 {
		log.Fatal("usage: libssh <config.json>")
	}
	data, err := os.ReadFile(os.Args[1])
	if err != nil {
		log.Fatal(err)
	}
	var cfg config
	if err := json.Unmarshal(data, &cfg); err != nil {
		log.Fatal(err)
	}
	if cfg.Port == 0 {
		cfg.Port = 22
	}
	target := net.JoinHostPort(cfg.Server, strconv.Itoa(cfg.Port))
	mgr := sshclient.New(cfg.Config, func(ctx context.Context) (net.Conn, error) {
		var d net.Dialer
		d.Timeout = 30 * time.Second
		return d.DialContext(ctx, "tcp", target)
	})
	srv := &socks5.Server{Dial: mgr.Dial}
	if err := socks5.ListenAndServe(cfg.Listen, srv); err != nil {
		log.Fatal(fmt.Errorf("ssh sidecar: %w", err))
	}
}
