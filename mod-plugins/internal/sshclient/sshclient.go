// Package sshclient maintains a reconnecting SSH client connection over
// an arbitrary transport (direct TCP, or a stream through a DNS tunnel)
// and dials destinations with direct-tcpip channels.
package sshclient

import (
	"context"
	"crypto/sha256"
	"encoding/base64"
	"errors"
	"fmt"
	"log"
	"net"
	"strings"
	"sync"
	"time"

	"golang.org/x/crypto/ssh"
)

type Config struct {
	User       string `json:"user"`
	Password   string `json:"password,omitempty"`
	PrivateKey string `json:"privateKey,omitempty"` // PEM
	Passphrase string `json:"passphrase,omitempty"`
	// HostKey is an optional pinned host key fingerprint in OpenSSH
	// format ("SHA256:base64..."). When empty, the first-seen key is
	// accepted and logged (TOFU) so the user can pin it later.
	HostKey string `json:"hostKey,omitempty"`
}

// TransportFunc opens a fresh stream to the SSH server.
type TransportFunc func(ctx context.Context) (net.Conn, error)

type Manager struct {
	cfg       Config
	transport TransportFunc

	mu     sync.Mutex
	client *ssh.Client
}

func New(cfg Config, transport TransportFunc) *Manager {
	return &Manager{cfg: cfg, transport: transport}
}

func (m *Manager) clientConfig() (*ssh.ClientConfig, error) {
	var auth []ssh.AuthMethod
	if m.cfg.PrivateKey != "" {
		var signer ssh.Signer
		var err error
		if m.cfg.Passphrase != "" {
			signer, err = ssh.ParsePrivateKeyWithPassphrase([]byte(m.cfg.PrivateKey), []byte(m.cfg.Passphrase))
		} else {
			signer, err = ssh.ParsePrivateKey([]byte(m.cfg.PrivateKey))
		}
		if err != nil {
			return nil, fmt.Errorf("parsing SSH private key: %w", err)
		}
		auth = append(auth, ssh.PublicKeys(signer))
	}
	if m.cfg.Password != "" {
		auth = append(auth, ssh.Password(m.cfg.Password))
		auth = append(auth, ssh.KeyboardInteractive(
			func(user, instruction string, questions []string, echos []bool) ([]string, error) {
				answers := make([]string, len(questions))
				for i := range answers {
					answers[i] = m.cfg.Password
				}
				return answers, nil
			}))
	}
	if len(auth) == 0 {
		return nil, errors.New("SSH profile has neither password nor private key")
	}
	return &ssh.ClientConfig{
		User:            m.cfg.User,
		Auth:            auth,
		HostKeyCallback: m.hostKeyCallback,
		Timeout:         30 * time.Second,
	}, nil
}

func fingerprint(key ssh.PublicKey) string {
	sum := sha256.Sum256(key.Marshal())
	return "SHA256:" + base64.RawStdEncoding.EncodeToString(sum[:])
}

func (m *Manager) hostKeyCallback(hostname string, remote net.Addr, key ssh.PublicKey) error {
	got := fingerprint(key)
	if m.cfg.HostKey == "" {
		log.Printf("ssh: host key for %s is %s (not pinned; add it to the profile to pin)", hostname, got)
		return nil
	}
	want := strings.TrimSpace(m.cfg.HostKey)
	if !strings.HasPrefix(want, "SHA256:") {
		want = "SHA256:" + want
	}
	want = strings.TrimRight(want, "=")
	if strings.TrimRight(got, "=") != want {
		return fmt.Errorf("ssh host key mismatch: got %s, profile pins %s", got, m.cfg.HostKey)
	}
	return nil
}

func (m *Manager) connect(ctx context.Context) (*ssh.Client, error) {
	cc, err := m.clientConfig()
	if err != nil {
		return nil, err
	}
	raw, err := m.transport(ctx)
	if err != nil {
		return nil, err
	}
	raw.SetDeadline(time.Now().Add(45 * time.Second))
	c, chans, reqs, err := ssh.NewClientConn(raw, "ssh-server", cc)
	if err != nil {
		raw.Close()
		return nil, fmt.Errorf("ssh handshake: %w", err)
	}
	raw.SetDeadline(time.Time{})
	client := ssh.NewClient(c, chans, reqs)
	go m.keepalive(client)
	return client, nil
}

func (m *Manager) keepalive(client *ssh.Client) {
	ticker := time.NewTicker(30 * time.Second)
	defer ticker.Stop()
	for range ticker.C {
		_, _, err := client.SendRequest("keepalive@openssh.com", true, nil)
		if err != nil {
			m.mu.Lock()
			if m.client == client {
				m.client = nil
			}
			m.mu.Unlock()
			client.Close()
			return
		}
	}
}

func (m *Manager) getClient(ctx context.Context) (*ssh.Client, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.client != nil {
		return m.client, nil
	}
	client, err := m.connect(ctx)
	if err != nil {
		return nil, err
	}
	m.client = client
	return client, nil
}

// Dial opens a direct-tcpip channel to dest ("host:port"), reconnecting
// once if the existing SSH connection turns out to be dead.
func (m *Manager) Dial(ctx context.Context, dest string) (net.Conn, error) {
	client, err := m.getClient(ctx)
	if err != nil {
		return nil, err
	}
	conn, err := dialTCP(ctx, client, dest)
	if err == nil {
		return conn, nil
	}
	// Possibly a stale connection: drop it and retry once on a fresh one.
	m.mu.Lock()
	if m.client == client {
		m.client = nil
	}
	m.mu.Unlock()
	client.Close()
	client, err = m.getClient(ctx)
	if err != nil {
		return nil, err
	}
	return dialTCP(ctx, client, dest)
}

func dialTCP(ctx context.Context, client *ssh.Client, dest string) (net.Conn, error) {
	type result struct {
		conn net.Conn
		err  error
	}
	ch := make(chan result, 1)
	go func() {
		conn, err := client.Dial("tcp", dest)
		ch <- result{conn, err}
	}()
	select {
	case <-ctx.Done():
		return nil, ctx.Err()
	case r := <-ch:
		return r.conn, r.err
	}
}
