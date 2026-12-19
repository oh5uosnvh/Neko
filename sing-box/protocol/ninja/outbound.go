package ninja

import (
	"context"
	"net"
	"strings"
	"time"

	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/adapter/outbound"
	"github.com/sagernet/sing-box/common/dialer"
	"github.com/sagernet/sing-box/common/tls"
	"github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
	wire "github.com/sagernet/sing-box/transport/ninja"
	E "github.com/sagernet/sing/common/exceptions"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
)

const TypeNinja = "ninja"

type Options struct {
	option.DialerOptions
	option.ServerOptions
	Method            string       `json:"method"`
	Password          string       `json:"password"`
	NodePassword      string       `json:"node_password"`
	TLS               bool         `json:"tls,omitempty"`
	ServerName        string       `json:"servername,omitempty"`
	SkipCertVerify    bool         `json:"skip_cert_verify,omitempty"`
	ClientFingerprint string       `json:"client_fingerprint,omitempty"`
	Network           string       `json:"network,omitempty"`
	WSOptions         *WSOptions   `json:"ws_options,omitempty"`
	Pass              bool         `json:"pass,omitempty"`
	PassOptions       *PassOptions `json:"pass_options,omitempty"`
}
type WSOptions struct {
	Path    string            `json:"path,omitempty"`
	Headers map[string]string `json:"headers,omitempty"`
}
type PassOptions struct {
	Method      string `json:"method,omitempty"`
	Password    string `json:"password,omitempty"`
	PaddingMode string `json:"padding_mode,omitempty"`
	PaddingMin  int    `json:"padding_min,omitempty"`
	PaddingMax  int    `json:"padding_random_max,omitempty"`
}

func RegisterOutbound(r *outbound.Registry) { outbound.Register[Options](r, TypeNinja, NewOutbound) }

type Outbound struct {
	outbound.Adapter
	dialer         N.Dialer
	server         M.Socksaddr
	config         *wire.Config
	pass           *wire.PassConfig
	wsHost, wsPath string
	wsHeaders      map[string]string
}

var _ adapter.Outbound = (*Outbound)(nil)

func NewOutbound(ctx context.Context, router adapter.Router, logger log.ContextLogger, tag string, options Options) (adapter.Outbound, error) {
	if options.Server == "" || options.ServerPort == 0 {
		return nil, E.New("ninja: server and server_port are required")
	}
	method := wire.Method(options.Method)
	if !method.Valid() {
		return nil, E.New("ninja: unsupported method")
	}
	if options.Password == "" || options.NodePassword == "" {
		return nil, E.New("ninja: password and node_password are required")
	}
	network := strings.ToLower(options.Network)
	if network != "" && network != "tcp" && network != "ws" {
		return nil, E.New("ninja: network must be tcp or ws")
	}
	d, err := dialer.New(ctx, options.DialerOptions, options.ServerIsDomain())
	if err != nil {
		return nil, err
	}
	if options.TLS {
		fp := options.ClientFingerprint
		if fp == "" {
			fp = "chrome"
		}
		tlsOptions := option.OutboundTLSOptions{Enabled: true, ServerName: options.ServerName, Insecure: options.SkipCertVerify, ALPN: []string{"http/1.1"}}
		if fp != "golang" {
			tlsOptions.UTLS = &option.OutboundUTLSOptions{Enabled: true, Fingerprint: fp}
		}
		cfg, err := tls.NewClientWithOptions(tls.ClientOptions{Context: ctx, Logger: logger, ServerAddress: options.Server, Options: tlsOptions, DomainResolver: options.DomainResolver})
		if err != nil {
			return nil, err
		}
		d = tls.NewDialer(d, cfg)
	}
	o := &Outbound{Adapter: outbound.NewAdapterWithDialerOptions(TypeNinja, tag, []string{N.NetworkTCP}, options.DialerOptions), dialer: d, server: options.ServerOptions.Build(), config: &wire.Config{Method: method, Password: options.Password, NodePassword: options.NodePassword, Padding: wire.PaddingConfig{Mode: wire.PaddingMinRandom, Min: 64, Max: 256}}}
	if options.Pass {
		p := options.PassOptions
		if p == nil || p.Password == "" {
			return nil, E.New("ninja: pass_options.password is required when pass is enabled")
		}
		pm := wire.Method(p.Method)
		if pm == "" {
			pm = method
		}
		o.pass, err = wire.NewPassConfig(pm, p.Password)
		if err != nil {
			return nil, err
		}
		mode := wire.PaddingMode(p.PaddingMode)
		if mode == "" {
			mode = wire.PaddingMinRandom
		}
		if mode != wire.PaddingMin && mode != wire.PaddingRandom && mode != wire.PaddingMinRandom {
			return nil, E.New("ninja: invalid pass padding mode")
		}
		if p.PaddingMin < 0 || p.PaddingMax < 0 || p.PaddingMin > 32768 || p.PaddingMax > 32768 {
			return nil, E.New("ninja: invalid pass padding range")
		}
		o.pass.Padding = wire.PaddingConfig{Mode: mode, Min: p.PaddingMin, Max: p.PaddingMax}
	}
	if network == "ws" {
		o.wsHost = options.ServerName
		if o.wsHost == "" {
			o.wsHost = options.Server
		}
		o.wsPath = "/"
		if w := options.WSOptions; w != nil {
			o.wsHeaders = make(map[string]string, len(w.Headers))
			for k, v := range w.Headers {
				o.wsHeaders[k] = v
			}
			if w.Path != "" {
				o.wsPath = w.Path
			}
			for k, v := range w.Headers {
				if strings.EqualFold(k, "Host") {
					o.wsHost = v
				}
				if strings.ContainsAny(k, "\r\n: \t") || strings.ContainsAny(v, "\r\n") {
					return nil, E.New("ninja: invalid WS header")
				}

			}
		}
		if strings.ContainsAny(o.wsHost, "\r\n") || strings.ContainsAny(o.wsPath, "\r\n ") || !strings.HasPrefix(o.wsPath, "/") {
			return nil, E.New("ninja: invalid websocket host/path")
		}
	}
	return o, nil
}
func (o *Outbound) DialContext(ctx context.Context, network string, destination M.Socksaddr) (net.Conn, error) {
	if N.NetworkName(network) != N.NetworkTCP {
		return nil, E.New("ninja: UDP is not supported")
	}
	addr, err := wire.EncodeSocksAddr(destination.AddrString(), destination.Port)
	if err != nil {
		return nil, err
	}
	raw, err := o.dialer.DialContext(ctx, N.NetworkTCP, o.server)
	if err != nil {
		return nil, err
	}
	conn := raw
	if o.wsHost != "" {
		deadline := time.Now().Add(15 * time.Second)
		if d, ok := ctx.Deadline(); ok && d.Before(deadline) {
			deadline = d
		}
		raw.SetDeadline(deadline)
		done := make(chan struct{})
		stop := context.AfterFunc(ctx, func() { raw.Close(); close(done) })
		conn, err = wire.NewWSConnWithHeaders(raw, o.wsHost, o.wsPath, o.wsHeaders)
		if !stop() {
			<-done
		}
		if err != nil {
			raw.Close()
			return nil, err
		}
		if ctx.Err() != nil {
			raw.Close()
			return nil, ctx.Err()
		}
		raw.SetDeadline(time.Time{})
	}
	if o.pass != nil {
		conn = wire.NewPassConn(conn, o.pass, nil)
	}
	stream := wire.NewConn(conn, o.config, true)
	stream.SetAddr(addr)
	return stream, nil
}
func (o *Outbound) ListenPacket(context.Context, M.Socksaddr) (net.PacketConn, error) {
	return nil, E.New("ninja: UDP is not supported")
}
