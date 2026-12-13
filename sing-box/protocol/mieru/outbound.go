// Package mieru integrates the Mieru v3 client API directly with sing-box's per-instance dialer and DNS router.
package mieru

import (
	"context"
	"fmt"
	"net"
	"os"
	"strings"
	"sync"

	client "github.com/enfein/mieru/v3/apis/client"
	mc "github.com/enfein/mieru/v3/apis/common"
	"github.com/enfein/mieru/v3/apis/model"
	"github.com/enfein/mieru/v3/apis/trafficpattern"
	pb "github.com/enfein/mieru/v3/pkg/appctl/appctlpb"
	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/adapter/outbound"
	"github.com/sagernet/sing-box/common/dialer"
	C "github.com/sagernet/sing-box/constant"
	"github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing/common/bufio"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
	"github.com/sagernet/sing/service"
	"google.golang.org/protobuf/proto"
)

func RegisterOutbound(r *outbound.Registry) {
	outbound.Register[option.MieruOutboundOptions](r, "mieru", NewOutbound)
}

type Outbound struct {
	outbound.Adapter
	client client.Client
	udp    bool
	mu     sync.Mutex
	closed bool
}
type sockets struct {
	dial   N.Dialer
	router adapter.DNSRouter
	query  adapter.DNSQueryOptions
}

func (s sockets) DialContext(ctx context.Context, n, a string) (net.Conn, error) {
	return s.dial.DialContext(ctx, n, M.ParseSocksaddr(a))
}
func (s sockets) ListenPacket(ctx context.Context, n, l, r string) (net.PacketConn, error) {
	if l != "" {
		return nil, fmt.Errorf("unexpected Mieru local bind %q", l)
	}
	return s.dial.ListenPacket(ctx, M.ParseSocksaddr(r))
}
func (s sockets) LookupIP(ctx context.Context, n, host string) ([]net.IP, error) {
	if s.router == nil {
		return nil, fmt.Errorf("Mieru DNS router missing")
	}
	q := s.query
	switch n {
	case "ip4":
		q.Strategy = C.DomainStrategyIPv4Only
	case "ip6":
		q.Strategy = C.DomainStrategyIPv6Only
	case "ip", "":
	default:
		return nil, net.UnknownNetworkError(n)
	}
	ips, err := s.router.Lookup(ctx, host, q)
	if err != nil {
		return nil, err
	}
	var out []net.IP
	for _, ip := range ips {
		ip = ip.Unmap()
		if n == "ip4" && !ip.Is4() || n == "ip6" && !ip.Is6() {
			continue
		}
		out = append(out, net.IP(ip.AsSlice()))
	}
	if len(out) == 0 {
		return nil, os.ErrNotExist
	}
	return out, nil
}
func profile(tag string, o option.MieruOutboundOptions) (*pb.ClientProfile, error) {
	tr := strings.ToUpper(strings.TrimSpace(o.Transport))
	if tr == "" {
		tr = "TCP"
	}
	if tr != "TCP" && tr != "UDP" {
		return nil, fmt.Errorf("invalid Mieru transport")
	}
	binding := &pb.PortBinding{Protocol: pb.TransportProtocol(pb.TransportProtocol_value[tr]).Enum()}
	if o.PortRange != "" {
		r := strings.NewReplacer(":", "-", " ", "").Replace(o.PortRange)
		binding.PortRange = proto.String(r)
	} else {
		binding.Port = proto.Int32(int32(o.ServerPort))
	}
	endpoint := &pb.ServerEndpoint{PortBindings: []*pb.PortBinding{binding}}
	server := strings.Trim(strings.TrimSpace(o.Server), "[]")
	if net.ParseIP(server) != nil {
		endpoint.IpAddress = &server
	} else {
		endpoint.DomainName = &server
	}
	if tag == "" {
		tag = "mieru"
	}
	p := &pb.ClientProfile{ProfileName: &tag, Servers: []*pb.ServerEndpoint{endpoint}, User: &pb.User{Name: &o.UserName, Password: &o.Password}}
	if o.MTU != 0 {
		p.Mtu = &o.MTU
	}
	if o.Multiplexing != "" {
		n, ok := pb.MultiplexingLevel_value[strings.ToUpper(o.Multiplexing)]
		if !ok {
			return nil, fmt.Errorf("invalid Mieru multiplexing")
		}
		p.Multiplexing = &pb.MultiplexingConfig{Level: pb.MultiplexingLevel(n).Enum()}
	}
	if o.HandshakeMode != "" {
		n, ok := pb.HandshakeMode_value[strings.ToUpper(o.HandshakeMode)]
		if !ok {
			return nil, fmt.Errorf("invalid Mieru handshake mode")
		}
		p.HandshakeMode = pb.HandshakeMode(n).Enum()
	}
	if o.TrafficPattern != "" {
		t, e := trafficpattern.Decode(o.TrafficPattern)
		if e != nil {
			return nil, e
		}
		if e = trafficpattern.Validate(t); e != nil {
			return nil, e
		}
		p.TrafficPattern = t
	}
	return p, nil
}
func NewOutbound(ctx context.Context, _ adapter.Router, _ log.ContextLogger, tag string, o option.MieruOutboundOptions) (adapter.Outbound, error) {
	p, err := profile(tag, o)
	if err != nil {
		return nil, err
	}
	d, err := dialer.New(ctx, o.DialerOptions, o.ServerIsDomain())
	if err != nil {
		return nil, err
	}
	s := sockets{dial: d, router: service.FromContext[adapter.DNSRouter](ctx)}
	if rd, ok := d.(dialer.ResolveDialer); ok {
		s.query = rd.QueryOptions()
	}
	c := client.NewClient()
	if err = c.Store(&client.ClientConfig{Profile: p, Dialer: s, PacketDialer: s, Resolver: s, DNSConfig: &mc.ClientDNSConfig{BypassDialerDNS: true}}); err != nil {
		return nil, err
	}
	udp := o.UDP == nil || *o.UDP
	networks := []string{N.NetworkTCP}
	if udp {
		networks = append(networks, N.NetworkUDP)
	}
	return &Outbound{Adapter: outbound.NewAdapterWithDialerOptions("mieru", tag, networks, o.DialerOptions), client: c, udp: udp}, nil
}
func (o *Outbound) open(ctx context.Context, n string, d M.Socksaddr) (net.Conn, error) {
	o.mu.Lock()
	if o.closed {
		o.mu.Unlock()
		return nil, net.ErrClosed
	}
	if !o.client.IsRunning() {
		if err := o.client.Start(); err != nil {
			o.mu.Unlock()
			return nil, err
		}
	}
	o.mu.Unlock()
	return o.client.DialContext(ctx, model.NetAddrSpec{Net: n, AddrSpec: model.AddrSpec{IP: net.IP(d.Addr.AsSlice()), FQDN: d.Fqdn, Port: int(d.Port)}})
}
func (o *Outbound) DialContext(ctx context.Context, n string, d M.Socksaddr) (net.Conn, error) {
	switch N.NetworkName(n) {
	case N.NetworkTCP:
		return o.open(ctx, N.NetworkTCP, d)
	case N.NetworkUDP:
		pc, err := o.ListenPacket(ctx, d)
		if err != nil {
			return nil, err
		}
		return bufio.NewBindPacketConn(pc, d), nil
	}
	return nil, net.UnknownNetworkError(n)
}
func (o *Outbound) ListenPacket(ctx context.Context, d M.Socksaddr) (net.PacketConn, error) {
	if !o.udp {
		return nil, fmt.Errorf("Mieru UDP disabled")
	}
	c, e := o.open(ctx, N.NetworkUDP, d)
	if e != nil {
		return nil, e
	}
	return &packetConn{PacketConn: mc.NewUDPAssociateWrapper(mc.NewPacketOverStreamTunnel(c), mc.UDPAssociateReadFromFQDN{})}, nil
}

type packetConn struct {
	net.PacketConn
	read  sync.Mutex
	write sync.Mutex
}

func (p *packetConn) ReadFrom(b []byte) (int, net.Addr, error) {
	p.read.Lock()
	defer p.read.Unlock()
	n, a, e := p.PacketConn.ReadFrom(b)
	if d, ok := a.(model.NetAddrSpec); ok {
		a = M.ParseSocksaddr(d.String())
	}
	return n, a, e
}
func (p *packetConn) WriteTo(b []byte, a net.Addr) (int, error) {
	p.write.Lock()
	defer p.write.Unlock()
	return p.PacketConn.WriteTo(b, a)
}
func (o *Outbound) Close() error {
	o.mu.Lock()
	defer o.mu.Unlock()
	o.closed = true
	if o.client.IsRunning() {
		return o.client.Stop()
	}
	return nil
}
