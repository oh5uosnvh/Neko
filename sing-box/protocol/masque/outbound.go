// Package masque implements Cloudflare CONNECT-IP over H2 and H3, and H3 L4 CONNECT.
package masque

import (
	"context"
	"crypto/tls"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/sagernet/quic-go"
	"github.com/sagernet/quic-go/http3"
	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/adapter/outbound"
	"github.com/sagernet/sing-box/common/congestion"
	"github.com/sagernet/sing-box/common/dialer"
	"github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
	stack "github.com/sagernet/sing-box/transport/wireguard"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
	"github.com/sagernet/sing/service"
)

func RegisterOutbound(r *outbound.Registry) {
	outbound.Register[option.MasqueOutboundOptions](r, "masque", NewOutbound)
}

type session struct {
	device stack.Device
	link   packetLink
	once   sync.Once
}

func (s *session) close() { s.once.Do(func() { s.link.Close(); s.device.Close() }) }

type Outbound struct {
	outbound.Adapter
	ctx           context.Context
	cancel        context.CancelFunc
	tls           *tls.Config
	dial          N.Dialer
	server        M.Socksaddr
	uri, mode, cc string
	cwnd          int
	udp, remote   bool
	prefixes      []netip.Prefix
	mtu           uint32
	router        adapter.DNSRouter
	dns           []string
	logger        log.ContextLogger
	gate          chan struct{}
	mu            sync.Mutex
	s             *session
	h3            *h3Conn
}

func NewOutbound(ctx context.Context, _ adapter.Router, l log.ContextLogger, tag string, v option.MasqueOutboundOptions) (adapter.Outbound, error) {
	mode := strings.ToLower(strings.TrimSpace(v.Network))
	if mode == "" {
		mode = "h3"
	}
	if mode != "h2" && mode != "h3" && mode != "h3-l4proxy" {
		return nil, fmt.Errorf("invalid MASQUE network")
	}
	sni := v.ServerName
	if sni == "" {
		sni = "consumer-masque.cloudflareclient.com"
		if mode == "h3-l4proxy" {
			sni = "consumer-masque-proxy.cloudflareclient.com"
		}
	}
	cfg, e := clientTLS(v.PrivateKey, v.PublicKey, sni, v.SkipCertVerify)
	if e != nil {
		return nil, e
	}
	if v.ServerPort == 0 {
		v.ServerPort = 443
	}
	v.Server = strings.Trim(v.Server, "[]")
	if v.Server == "" {
		return nil, errors.New("MASQUE: missing server")
	}
	d, e := dialer.New(ctx, v.DialerOptions, v.ServerIsDomain())
	if e != nil {
		return nil, e
	}
	uri := v.URI
	if uri == "" {
		uri = "https://cloudflareaccess.com"
	}
	u, e := url.Parse(uri)
	if e != nil || u.Scheme != "https" || u.Host == "" || strings.ContainsAny(uri, "{}") {
		return nil, errors.New("invalid MASQUE URI")
	}
	cc := v.CongestionController
	if cc == "new_reno" {
		cc = "reno"
	}
	if cc == "bbr_meta_v2" {
		cc = "bbr"
	}
	if _, e = congestion.NewCongestionControl(cc, v.CWND, nil); e != nil {
		return nil, e
	}
	if v.CWND < 0 {
		return nil, fmt.Errorf("invalid MASQUE cwnd")
	}
	if v.MTU == 0 {
		v.MTU = 1280
	}
	if v.MTU < 576 || v.MTU > 65535 {
		return nil, errors.New("invalid MASQUE MTU")
	}
	var prefixes []netip.Prefix
	if v.LocalAddressIPv4 == "" && v.LocalAddressIPv6 == "" {
		v.LocalAddressIPv4 = "172.16.0.2/32"
	}
	for i, raw := range []string{v.LocalAddressIPv4, v.LocalAddressIPv6} {
		if raw == "" {
			continue
		}
		if !strings.Contains(raw, "/") {
			a, e := netip.ParseAddr(raw)
			if e != nil {
				return nil, e
			}
			raw += "/" + strconv.Itoa(a.BitLen())
		}
		p, e := netip.ParsePrefix(raw)
		if e != nil || p.Addr().Is6() != (i == 1) {
			return nil, fmt.Errorf("invalid MASQUE interface prefix")
		}
		prefixes = append(prefixes, p)
	}
	udp := (v.UDP == nil || *v.UDP) && mode != "h3-l4proxy"
	networks := []string{"tcp"}
	if udp {
		networks = append(networks, "udp")
	}
	if v.RemoteDNSResolve && len(v.DNS) == 0 {
		v.DNS = []string{"1.1.1.1", "2606:4700:4700::1111"}
	}
	for _, s := range v.DNS {
		if _, _, e := dnsAddress(s, mode); e != nil {
			return nil, e
		}
	}
	life, cancel := context.WithCancel(ctx)
	return &Outbound{Adapter: outbound.NewAdapterWithDialerOptions("masque", tag, networks, v.DialerOptions), ctx: life, cancel: cancel, tls: cfg, dial: d, server: v.Build(), uri: uri, mode: mode, cc: cc, cwnd: v.CWND, udp: udp, remote: v.RemoteDNSResolve, prefixes: prefixes, mtu: uint32(v.MTU), router: service.FromContext[adapter.DNSRouter](ctx), logger: l, dns: v.DNS, gate: make(chan struct{}, 1)}, nil
}
func (o *Outbound) ensure(ctx context.Context) (*session, *h3Conn, error) {
	select {
	case o.gate <- struct{}{}:
	case <-ctx.Done():
		return nil, nil, ctx.Err()
	case <-o.ctx.Done():
		return nil, nil, net.ErrClosed
	}
	defer func() { <-o.gate }()
	o.mu.Lock()
	s, h := o.s, o.h3
	o.mu.Unlock()
	if e := o.ctx.Err(); e != nil {
		return nil, nil, e
	}
	if s != nil {
		return s, nil, nil
	}
	if h != nil && h.q.Context().Err() == nil {
		return nil, h, nil
	}
	if h != nil {
		h.Close()
	}
	ctx, cancel := context.WithTimeout(ctx, 20*time.Second)
	stop := context.AfterFunc(o.ctx, cancel)
	defer stop()
	defer cancel()
	if o.mode == "h3-l4proxy" {
		var e error
		h, e = o.openH3(ctx)
		if e != nil {
			return nil, nil, e
		}
		o.mu.Lock()
		o.h3 = h
		o.mu.Unlock()
		return nil, h, nil
	}
	dev, e := stack.NewDevice(stack.DeviceOptions{Context: o.ctx, Logger: o.logger, Address: o.prefixes, MTU: o.mtu})
	if e != nil {
		return nil, nil, e
	}
	link, e := o.openLink(ctx)
	if e != nil {
		dev.Close()
		return nil, nil, e
	}
	s = &session{device: dev, link: link}
	if e = dev.Start(); e != nil {
		s.close()
		return nil, nil, e
	}
	o.mu.Lock()
	o.s = s
	o.mu.Unlock()
	go o.pump(s, true)
	go o.pump(s, false)
	return s, nil, nil
}
func (o *Outbound) pump(s *session, up bool) {
	defer func() {
		s.close()
		o.mu.Lock()
		if o.s == s {
			o.s = nil
		}
		o.mu.Unlock()
	}()
	if up {
		buf := make([]byte, o.mtu)
		sizes := []int{0}
		for {
			_, e := s.device.Read([][]byte{buf}, sizes, 0)
			if e != nil {
				return
			}
			if e = s.link.write(buf[:sizes[0]]); e != nil {
				var tooLarge *quic.DatagramTooLargeError
				if errors.As(e, &tooLarge) {
					continue
				}
				return
			}
		}
	} else {
		for {
			p, e := s.link.read(o.ctx)
			if e != nil {
				return
			}
			if len(p) == 0 || len(p) > 65535 {
				continue
			}
			if p[0]>>4 == 4 && len(p) >= 20 || p[0]>>4 == 6 && len(p) >= 40 {
				if _, e = s.device.Write([][]byte{p}, 0); e != nil {
					return
				}
			}
		}
	}
}
func (o *Outbound) Close() error {
	o.cancel()
	o.gate <- struct{}{}
	defer func() { <-o.gate }()
	o.mu.Lock()
	s, h := o.s, o.h3
	o.s = nil
	o.h3 = nil
	o.mu.Unlock()
	if s != nil {
		s.close()
	}
	if h != nil {
		h.Close()
	}
	return nil
}

type l4Stream struct {
	*http3.RequestStream
	local, remote net.Addr
}

func (c *l4Stream) LocalAddr() net.Addr  { return c.local }
func (c *l4Stream) RemoteAddr() net.Addr { return c.remote }
func (c *l4Stream) Close() error         { c.CancelRead(0); return c.RequestStream.Close() }
func (o *Outbound) direct(ctx context.Context, n string, d M.Socksaddr) (net.Conn, error) {
	s, h, e := o.ensure(ctx)
	if e != nil {
		return nil, e
	}
	if s != nil {
		return s.device.DialContext(ctx, n, d)
	}
	if n != "tcp" {
		return nil, net.UnknownNetworkError(n)
	}
	st, e := h.connect(ctx, &url.URL{Scheme: "https", Host: d.String()}, "")
	if e != nil {
		return nil, e
	}
	return &l4Stream{st, h.q.LocalAddr(), h.q.RemoteAddr()}, nil
}
func (o *Outbound) DialContext(ctx context.Context, n string, d M.Socksaddr) (net.Conn, error) {
	n = N.NetworkName(n)
	if n != "tcp" && (n != "udp" || !o.udp) {
		return nil, net.UnknownNetworkError(n)
	}
	ips, e := o.resolve(ctx, d)
	if e != nil {
		return nil, e
	}
	for _, ip := range ips {
		var c net.Conn
		c, e = o.direct(ctx, n, M.SocksaddrFrom(ip, d.Port))
		if e == nil {
			return c, nil
		}
	}
	return nil, e
}
func (o *Outbound) ListenPacket(ctx context.Context, d M.Socksaddr) (net.PacketConn, error) {
	if !o.udp {
		return nil, net.UnknownNetworkError("udp")
	}
	ips, e := o.resolve(ctx, d)
	if e != nil {
		return nil, e
	}
	s, _, e := o.ensure(ctx)
	if e != nil {
		return nil, e
	}
	pc, e := s.device.ListenPacket(ctx, M.SocksaddrFrom(ips[0], d.Port))
	if e != nil || !d.IsFqdn() {
		return pc, e
	}
	return &mappedPacket{pc, d, ips[0]}, nil
}

type mappedPacket struct {
	net.PacketConn
	domain M.Socksaddr
	ip     netip.Addr
}

func (p *mappedPacket) WriteTo(b []byte, a net.Addr) (int, error) {
	d := M.SocksaddrFromNet(a)
	if strings.EqualFold(d.Fqdn, p.domain.Fqdn) {
		a = M.SocksaddrFrom(p.ip, d.Port).UDPAddr()
	}
	return p.PacketConn.WriteTo(b, a)
}
func (p *mappedPacket) ReadFrom(b []byte) (int, net.Addr, error) {
	n, a, e := p.PacketConn.ReadFrom(b)
	if e == nil {
		d := M.SocksaddrFromNet(a)
		if d.Addr.Unmap() == p.ip.Unmap() {
			a = M.Socksaddr{Fqdn: p.domain.Fqdn, Port: d.Port}
		}
	}
	return n, a, e
}
