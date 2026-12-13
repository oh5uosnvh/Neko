package masque

import (
	"bytes"
	"context"
	"crypto/ecdsa"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"encoding/base64"
	"errors"
	"fmt"
	"io"
	"math/big"
	"net"
	"net/http"
	"net/url"
	"time"

	"github.com/sagernet/quic-go"
	"github.com/sagernet/quic-go/http3"
	"github.com/sagernet/quic-go/quicvarint"
	"github.com/sagernet/sing-box/common/congestion"
	"github.com/sagernet/sing/common/bufio"
	"golang.org/x/net/http2"
)

func clientTLS(priv, pub, sni string, insecure bool) (*tls.Config, error) {
	b, e := base64.StdEncoding.DecodeString(priv)
	if e != nil {
		return nil, fmt.Errorf("invalid MASQUE private key encoding")
	}
	key, e := x509.ParseECPrivateKey(b)
	if e != nil {
		return nil, e
	}
	b, e = base64.StdEncoding.DecodeString(pub)
	if e != nil {
		return nil, e
	}
	pk, e := x509.ParsePKIXPublicKey(b)
	if e != nil {
		return nil, e
	}
	peer, ok := pk.(*ecdsa.PublicKey)
	if !ok {
		return nil, errors.New("MASQUE peer key must be ECDSA")
	}
	return &tls.Config{ServerName: sni, MinVersion: tls.VersionTLS12, InsecureSkipVerify: true, GetClientCertificate: func(*tls.CertificateRequestInfo) (*tls.Certificate, error) {
		now := time.Now()
		tmpl := &x509.Certificate{SerialNumber: big.NewInt(0), NotBefore: now.Add(-time.Minute), NotAfter: now.Add(24 * time.Hour)}
		der, err := x509.CreateCertificate(rand.Reader, tmpl, tmpl, &key.PublicKey, key)
		if err != nil {
			return nil, err
		}
		return &tls.Certificate{Certificate: [][]byte{der}, PrivateKey: key}, nil
	}, VerifyConnection: func(s tls.ConnectionState) error {
		if insecure {
			return nil
		}
		if len(s.PeerCertificates) == 0 || !peer.Equal(s.PeerCertificates[0].PublicKey) {
			return errors.New("MASQUE peer key mismatch")
		}
		return nil
	}}, nil
}

type packetLink interface {
	read(context.Context) ([]byte, error)
	write([]byte) error
	Close() error
}
type h2Link struct {
	body   io.ReadCloser
	up     *io.PipeWriter
	conn   net.Conn
	cancel context.CancelFunc
}

func (h *h2Link) Close() error { h.cancel(); h.up.Close(); h.body.Close(); return h.conn.Close() }
func (h *h2Link) read(_ context.Context) ([]byte, error) {
	r := quicvarint.NewReader(h.body)
	for {
		t, e := quicvarint.Read(r)
		if e != nil {
			return nil, e
		}
		n, e := quicvarint.Read(r)
		if e != nil {
			return nil, e
		}
		if n > 65535 {
			return nil, errors.New("oversized H2 capsule")
		}
		if t != 0 {
			if _, e = io.CopyN(io.Discard, h.body, int64(n)); e != nil {
				return nil, e
			}
			continue
		}
		b := make([]byte, n)
		_, e = io.ReadFull(h.body, b)
		return b, e
	}
}
func (h *h2Link) write(p []byte) error {
	buf := quicvarint.Append([]byte{0}, uint64(len(p)))
	_, e := h.up.Write(append(buf, p...))
	return e
}
func (o *Outbound) openH2(ctx context.Context) (packetLink, error) {
	raw, e := o.dial.DialContext(ctx, "tcp", o.server)
	if e != nil {
		return nil, e
	}
	cfg := o.tls.Clone()
	cfg.NextProtos = []string{"h2"}
	c := tls.Client(raw, cfg)
	ok := false
	defer func() {
		if !ok {
			c.Close()
		}
	}()
	if e = c.HandshakeContext(ctx); e != nil {
		return nil, e
	}
	if c.ConnectionState().NegotiatedProtocol != "h2" {
		return nil, errors.New("MASQUE server did not negotiate h2")
	}
	cc, e := (&http2.Transport{}).NewClientConn(c)
	if e != nil {
		return nil, e
	}
	life, cancel := context.WithCancel(o.ctx)
	stop := context.AfterFunc(ctx, cancel)
	defer stop()
	r, w := io.Pipe()
	req, e := http.NewRequestWithContext(life, "CONNECT", o.uri, r)
	if e != nil {
		cancel()
		r.Close()
		w.Close()
		return nil, e
	}
	if req.URL.Port() == "" {
		req.Host = net.JoinHostPort(req.URL.Hostname(), "443")
	}
	req.ContentLength = -1
	req.Header = http.Header{"Cf-Connect-Proto": {"cf-connect-ip"}, "Pq-Enabled": {"false"}, "User-Agent": {""}}
	rsp, e := cc.RoundTrip(req)
	if e != nil || rsp.StatusCode != 200 {
		cancel()
		r.Close()
		w.Close()
		if e == nil {
			rsp.Body.Close()
			e = fmt.Errorf("MASQUE H2 status %d", rsp.StatusCode)
		}
		return nil, e
	}
	ok = true
	return &h2Link{rsp.Body, w, c, cancel}, nil
}

type h3Conn struct {
	q   quic.Connection
	t   *quic.Transport
	raw net.Conn
	h   *http3.ClientConn
}

func (c *h3Conn) Close() error { c.q.CloseWithError(0, ""); c.t.Close(); return c.raw.Close() }
func (o *Outbound) openH3(ctx context.Context) (*h3Conn, error) {
	raw, e := o.dial.DialContext(ctx, "udp", o.server)
	if e != nil {
		return nil, e
	}
	t := &quic.Transport{Conn: bufio.NewUnbindPacketConn(raw), ConnectionIDLength: 20}
	cfg := o.tls.Clone()
	cfg.NextProtos = []string{"h3"}
	q, e := t.Dial(ctx, raw.RemoteAddr(), cfg, &quic.Config{EnableDatagrams: true, InitialPacketSize: 1242, KeepAlivePeriod: 30 * time.Second})
	if e != nil {
		t.Close()
		raw.Close()
		return nil, e
	}
	cc, _ := congestion.NewCongestionControl(o.cc, o.cwnd, nil)
	q.SetCongestionControl(cc(q))
	h := (&http3.Transport{EnableDatagrams: true, AdditionalSettings: map[uint64]uint64{0x276: 1}, DisableCompression: true}).NewClientConn(q)
	return &h3Conn{q, t, raw, h}, nil
}

type h3Link struct {
	*h3Conn
	s http3.RequestStream
}

func (h *h3Link) read(ctx context.Context) ([]byte, error) {
	for {
		b, e := h.s.ReceiveDatagram(ctx)
		if e != nil {
			return nil, e
		}
		id, n, e := quicvarint.Parse(b)
		if e != nil {
			return nil, e
		}
		if id == 0 {
			return b[n:], nil
		}
	}
}
func (h *h3Link) write(p []byte) error { return h.s.SendDatagram(append([]byte{0}, p...)) }
func (c *h3Conn) connect(ctx context.Context, u *url.URL, proto string) (http3.RequestStream, error) {
	s, e := c.h.OpenRequestStream(ctx)
	if e != nil {
		return nil, e
	}
	stop := context.AfterFunc(ctx, func() { s.CancelRead(0); s.CancelWrite(0) })
	defer stop()
	hdr := http.Header{"User-Agent": {""}}
	if proto != "" {
		hdr.Set("Capsule-Protocol", "?1")
	}
	e = s.SendRequestHeader(&http.Request{Method: "CONNECT", URL: u, Host: u.Host, Proto: proto, Header: hdr})
	if e == nil {
		var rsp *http.Response
		rsp, e = s.ReadResponse()
		if e == nil && (rsp.StatusCode < 200 || rsp.StatusCode >= 300) {
			e = fmt.Errorf("MASQUE CONNECT status %d", rsp.StatusCode)
		}
	}
	if e != nil {
		s.CancelRead(0)
		s.CancelWrite(0)
		return nil, e
	}
	return s, nil
}
func (o *Outbound) openLink(ctx context.Context) (packetLink, error) {
	if o.mode == "h2" {
		return o.openH2(ctx)
	}
	c, e := o.openH3(ctx)
	if e != nil {
		return nil, e
	}
	u, _ := url.Parse(o.uri)
	select {
	case <-ctx.Done():
		c.Close()
		return nil, ctx.Err()
	case <-c.q.Context().Done():
		c.Close()
		return nil, context.Cause(c.q.Context())
	case <-c.h.ReceivedSettings():
	}
	if !c.h.Settings().EnableDatagrams {
		c.Close()
		return nil, errors.New("H3 datagrams not negotiated")
	}
	s, e := c.connect(ctx, u, "cf-connect-ip")
	if e != nil {
		c.Close()
		return nil, e
	}
	route := []byte{}
	for _, a := range []struct {
		version byte
		size    int
	}{{4, 4}, {6, 16}} {
		route = append(route, a.version)
		route = append(route, make([]byte, a.size)...)
		route = append(route, bytes.Repeat([]byte{255}, a.size)...)
		route = append(route, 0)
	}
	stop := context.AfterFunc(ctx, func() { s.CancelWrite(0) })
	e = http3.WriteCapsule(quicvarint.NewWriter(s), 3, route)
	stop()
	if e != nil {
		c.Close()
		return nil, e
	}
	go func() { io.Copy(io.Discard, s) }()
	return &h3Link{c, s}, nil
}
