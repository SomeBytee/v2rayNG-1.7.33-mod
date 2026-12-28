package main

import (
	"encoding/json"
	"testing"
)

// Fabricated configs only; no real server or credentials.
func TestConfigInterface(t *testing.T) {
	raw := []byte(`{"listen":"127.0.0.1:10808","server":"hy1.example.com","port":443,` +
		`"auth":"fabricated-auth","peer":"sni.example.com","insecure":true,` +
		`"upMbps":0,"downMbps":0,"obfs":"fabricated-obfs","alpn":["h3"],"protocol":"udp"}`)
	var cfg config
	if err := json.Unmarshal(raw, &cfg); err != nil {
		t.Fatal(err)
	}
	if err := cfg.normalize(); err != nil {
		t.Fatal(err)
	}
	if cfg.UpMbps != 10 || cfg.DownMbps != 50 {
		t.Fatalf("rate defaults: up=%v down=%v", cfg.UpMbps, cfg.DownMbps)
	}
	if len(cfg.ALPN) != 1 || cfg.ALPN[0] != "h3" {
		t.Fatalf("alpn kept as given: %v", cfg.ALPN)
	}
	auth, err := cfg.authBytes()
	if err != nil || string(auth) != "fabricated-auth" {
		t.Fatalf("auth is plain auth_str bytes: %q %v", auth, err)
	}
}

func TestConfigNullsAndOmitted(t *testing.T) {
	raw := []byte(`{"listen":"127.0.0.1:10809","server":"hy1.example.com","port":null,` +
		`"auth":null,"peer":null,"insecure":null,"upMbps":null,"downMbps":null,` +
		`"obfs":null,"alpn":null,"protocol":null}`)
	var cfg config
	if err := json.Unmarshal(raw, &cfg); err != nil {
		t.Fatal(err)
	}
	if err := cfg.normalize(); err != nil {
		t.Fatal(err)
	}
	if cfg.Port != 443 || cfg.Peer != "hy1.example.com" || cfg.Protocol != "udp" {
		t.Fatalf("defaults: %+v", cfg)
	}
	if len(cfg.ALPN) != 1 || cfg.ALPN[0] != "hysteria" {
		t.Fatalf("alpn default: %v", cfg.ALPN)
	}
}

func TestConfigVariants(t *testing.T) {
	var cfg config
	raw := []byte(`{"listen":"127.0.0.1:10810","server":"hy1.example.com:8443",` +
		`"alpn":"hysteria","protocol":"wechat","authBase64":"Zm9v"}`)
	if err := json.Unmarshal(raw, &cfg); err != nil {
		t.Fatal(err)
	}
	if err := cfg.normalize(); err != nil {
		t.Fatal(err)
	}
	if cfg.Server != "hy1.example.com" || cfg.Port != 8443 || cfg.Protocol != "wechat-video" {
		t.Fatalf("variants: %+v", cfg)
	}
	auth, err := cfg.authBytes()
	if err != nil || string(auth) != "foo" {
		t.Fatalf("authBase64 fallback: %q %v", auth, err)
	}

	bad := config{Listen: "127.0.0.1:1", Server: "hy1.example.com", Protocol: "bogus"}
	if err := bad.normalize(); err == nil {
		t.Fatal("bogus protocol must be rejected")
	}
}
