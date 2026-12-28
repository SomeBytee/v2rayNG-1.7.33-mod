package dnsttclient

// Session management glue written for v2rayNG Mod, following the
// dnstt-client main program (CC0): KCP over the DNS PacketConn, Noise
// channel, smux session; each tunnel stream is one smux stream.

import (
	"context"
	"crypto/tls"
	"errors"
	"fmt"
	"log"
	"net"
	"net/http"
	"sync"
	"time"

	utls "github.com/refraction-networking/utls"
	"github.com/xtaci/kcp-go/v5"
	"github.com/xtaci/smux"
	"www.bamsoftware.com/git/dnstt.git/dns"
	"www.bamsoftware.com/git/dnstt.git/noise"
	"www.bamsoftware.com/git/dnstt.git/turbotunnel"
)

const idleTimeout = 2 * time.Minute

const defaultUTLSDistribution = "4*random,3*Firefox_120,1*Firefox_105,3*Chrome_120,1*Chrome_102,1*iOS_14,1*iOS_13"

type Config struct {
	Domain   string
	Pubkey   string // hex
	Mode     string // udp | doh | dot
	Resolver string // udp/dot: host:port; doh: URL
}

type Client struct {
	cfg Config

	mu   sync.Mutex
	sess *smux.Session
	conn *kcp.UDPSession
}

func New(cfg Config) *Client { return &Client{cfg: cfg} }

func dnsNameCapacity(domain dns.Name) int {
	capacity := 255 - 1
	for _, label := range domain {
		capacity -= len(label) + 1
	}
	capacity = capacity * 63 / 64
	capacity = capacity * 5 / 8
	return capacity
}

func sampleUTLSDistribution(spec string) (*utls.ClientHelloID, error) {
	weights, labels, err := parseWeightedList(spec)
	if err != nil {
		return nil, err
	}
	ids := make([]*utls.ClientHelloID, 0, len(labels))
	for _, label := range labels {
		var id *utls.ClientHelloID
		if label == "none" {
			id = nil
		} else {
			id = utlsLookup(label)
			if id == nil {
				return nil, fmt.Errorf("unknown TLS fingerprint %q", label)
			}
		}
		ids = append(ids, id)
	}
	return ids[sampleWeighted(weights)], nil
}

func (c *Client) connect() (*smux.Session, error) {
	domain, err := dns.ParseName(c.cfg.Domain)
	if err != nil {
		return nil, fmt.Errorf("invalid domain %q: %w", c.cfg.Domain, err)
	}
	pubkey, err := noise.DecodeKey(c.cfg.Pubkey)
	if err != nil {
		return nil, fmt.Errorf("pubkey format error: %w", err)
	}
	utlsID, err := sampleUTLSDistribution(defaultUTLSDistribution)
	if err != nil {
		return nil, err
	}

	var remoteAddr net.Addr
	var pconn net.PacketConn
	switch c.cfg.Mode {
	case "doh":
		remoteAddr = turbotunnel.DummyAddr{}
		var rt http.RoundTripper
		if utlsID == nil {
			transport := http.DefaultTransport.(*http.Transport).Clone()
			transport.Proxy = nil
			rt = transport
		} else {
			rt = NewUTLSRoundTripper(nil, utlsID)
		}
		pconn, err = NewHTTPPacketConn(rt, c.cfg.Resolver, 32)
	case "dot":
		remoteAddr = turbotunnel.DummyAddr{}
		var dialTLSContext func(ctx context.Context, network, addr string) (net.Conn, error)
		if utlsID == nil {
			dialTLSContext = (&tls.Dialer{}).DialContext
		} else {
			dialTLSContext = func(ctx context.Context, network, addr string) (net.Conn, error) {
				return utlsDialContext(ctx, network, addr, nil, utlsID)
			}
		}
		pconn, err = NewTLSPacketConn(c.cfg.Resolver, dialTLSContext)
	case "udp", "":
		var addr *net.UDPAddr
		addr, err = net.ResolveUDPAddr("udp", c.cfg.Resolver)
		if err == nil {
			remoteAddr = addr
			pconn, err = net.ListenUDP("udp", nil)
		}
	default:
		return nil, fmt.Errorf("unknown resolver mode %q", c.cfg.Mode)
	}
	if err != nil {
		return nil, err
	}
	pconn = NewDNSPacketConn(pconn, remoteAddr, domain)

	mtu := dnsNameCapacity(domain) - 8 - 1 - numPadding - 1
	if mtu < 80 {
		pconn.Close()
		return nil, fmt.Errorf("domain %s leaves only %d bytes for payload", domain, mtu)
	}
	log.Printf("dnstt: effective MTU %d via %s %s", mtu, c.cfg.Mode, c.cfg.Resolver)

	conn, err := kcp.NewConn2(remoteAddr, nil, 0, 0, pconn)
	if err != nil {
		pconn.Close()
		return nil, fmt.Errorf("opening KCP conn: %w", err)
	}
	conn.SetStreamMode(true)
	conn.SetNoDelay(0, 0, 0, 1)
	conn.SetWindowSize(turbotunnel.QueueSize/2, turbotunnel.QueueSize/2)
	if rc := conn.SetMtu(mtu); !rc {
		conn.Close()
		return nil, errors.New("setting KCP MTU failed")
	}
	rw, err := noise.NewClient(conn, pubkey)
	if err != nil {
		conn.Close()
		return nil, err
	}
	smuxConfig := smux.DefaultConfig()
	smuxConfig.Version = 2
	smuxConfig.KeepAliveTimeout = idleTimeout
	smuxConfig.MaxStreamBuffer = 1 * 1024 * 1024
	sess, err := smux.Client(rw, smuxConfig)
	if err != nil {
		conn.Close()
		return nil, fmt.Errorf("opening smux session: %w", err)
	}
	c.conn = conn
	return sess, nil
}

func (c *Client) session() (*smux.Session, error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.sess != nil && !c.sess.IsClosed() {
		return c.sess, nil
	}
	sess, err := c.connect()
	if err != nil {
		return nil, err
	}
	c.sess = sess
	return sess, nil
}

// OpenStream opens one stream through the tunnel to the server's fixed
// upstream service, reconnecting the session once on failure.
func (c *Client) OpenStream(ctx context.Context) (net.Conn, error) {
	sess, err := c.session()
	if err != nil {
		return nil, err
	}
	stream, err := sess.OpenStream()
	if err == nil {
		return stream, nil
	}
	c.mu.Lock()
	if c.sess == sess {
		c.sess = nil
	}
	c.mu.Unlock()
	sess.Close()
	sess, err = c.session()
	if err != nil {
		return nil, err
	}
	return sess.OpenStream()
}
