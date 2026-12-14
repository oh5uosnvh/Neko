package anytls

import (
	"context"
	"net"
	"os"
	"sync"

	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/adapter/outbound"
	"github.com/sagernet/sing-box/common/dialer"
	"github.com/sagernet/sing-box/common/tls"
	C "github.com/sagernet/sing-box/constant"
	"github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing/common"
	E "github.com/sagernet/sing/common/exceptions"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
	"github.com/sagernet/sing/common/uot"

	anytls "github.com/anytls/sing-anytls"
)

var _ adapter.InterfaceUpdateListener = (*Outbound)(nil)

func RegisterOutbound(registry *outbound.Registry) {
	outbound.Register[option.AnyTLSOutboundOptions](registry, C.TypeAnyTLS, NewOutbound)
}

type Outbound struct {
	outbound.Adapter
	dialer    N.Dialer
	server    M.Socksaddr
	tlsConfig tls.Config
	client    *anytls.Client
	uotClient *uot.Client
	logger    log.ContextLogger

	clientConfig   anytls.ClientConfig
	clientCtx      context.Context
	clientLifetime context.Context
	clientCancel   context.CancelFunc
	clientMu       sync.RWMutex
	closed         bool
}

func NewOutbound(ctx context.Context, router adapter.Router, logger log.ContextLogger, tag string, options option.AnyTLSOutboundOptions) (adapter.Outbound, error) {
	outbound := &Outbound{
		Adapter: outbound.NewAdapterWithDialerOptions(C.TypeAnyTLS, tag, []string{N.NetworkTCP, N.NetworkUDP}, options.DialerOptions),
		server:  options.ServerOptions.Build(),
		logger:  logger,
	}
	if options.TLS == nil || !options.TLS.Enabled {
		return nil, C.ErrTLSRequired
	}
	// TCP Fast Open is incompatible with anytls because TFO creates a lazy connection
	// that only establishes on first write. The lazy connection returns an empty address
	// before establishment, but anytls SOCKS wrapper tries to access the remote address
	// during handshake, causing a null pointer dereference crash.
	if options.DialerOptions.TCPFastOpen {
		return nil, E.New("tcp_fast_open is not supported with anytls outbound")
	}

	tlsConfig, err := tls.NewClient(ctx, options.Server, common.PtrValueOrDefault(options.TLS))
	if err != nil {
		return nil, err
	}
	outbound.tlsConfig = tlsConfig

	outboundDialer, err := dialer.NewWithOptions(dialer.Options{
		Context:        ctx,
		Options:        options.DialerOptions,
		RemoteIsDomain: options.ServerIsDomain(),
	})
	if err != nil {
		return nil, err
	}
	outbound.dialer = outboundDialer

	outbound.clientCtx = ctx
	outbound.clientConfig = anytls.ClientConfig{
		Password:                 options.Password,
		IdleSessionCheckInterval: options.IdleSessionCheckInterval.Build(),
		IdleSessionTimeout:       options.IdleSessionTimeout.Build(),
		MinIdleSession:           options.MinIdleSession,
		DialOut:                  outbound.dialOut,
		Logger:                   logger,
	}
	outbound.clientLifetime, outbound.clientCancel = context.WithCancel(ctx)
	client, err := anytls.NewClient(outbound.clientLifetime, outbound.clientConfig)
	if err != nil {
		outbound.clientCancel()
		return nil, err
	}
	outbound.client = client

	outbound.uotClient = &uot.Client{
		Dialer:  anytlsDialer(outbound.createProxy),
		Version: uot.Version,
	}
	return outbound, nil
}

type anytlsDialer func(ctx context.Context, destination M.Socksaddr) (net.Conn, error)

func (d anytlsDialer) DialContext(ctx context.Context, network string, destination M.Socksaddr) (net.Conn, error) {
	return d(ctx, destination)
}

func (d anytlsDialer) ListenPacket(ctx context.Context, destination M.Socksaddr) (net.PacketConn, error) {
	return nil, os.ErrInvalid
}

func (h *Outbound) dialOut(ctx context.Context) (net.Conn, error) {
	conn, err := h.dialer.DialContext(ctx, N.NetworkTCP, h.server)
	if err != nil {
		return nil, err
	}
	tlsConn, err := tls.ClientHandshake(ctx, conn, h.tlsConfig)
	if err != nil {
		common.Close(tlsConn, conn)
		return nil, err
	}
	return tlsConn, nil
}

func (h *Outbound) DialContext(ctx context.Context, network string, destination M.Socksaddr) (net.Conn, error) {
	ctx, metadata := adapter.ExtendContext(ctx)
	metadata.Outbound = h.Tag()
	metadata.Destination = destination
	switch N.NetworkName(network) {
	case N.NetworkTCP:
		h.logger.InfoContext(ctx, "outbound connection to ", destination)
		return h.createProxy(ctx, destination)
	case N.NetworkUDP:
		h.logger.InfoContext(ctx, "outbound UoT packet connection to ", destination)
		return h.uotClient.DialContext(ctx, network, destination)
	}
	return nil, os.ErrInvalid
}

func (h *Outbound) ListenPacket(ctx context.Context, destination M.Socksaddr) (net.PacketConn, error) {
	ctx, metadata := adapter.ExtendContext(ctx)
	metadata.Outbound = h.Tag()
	metadata.Destination = destination
	h.logger.InfoContext(ctx, "outbound UoT packet connection to ", destination)
	return h.uotClient.ListenPacket(ctx, destination)
}

// createProxy snapshots the current generation without holding clientMu over a
// potentially blocking dial. UoT must also come through here, rather than retain
// a method value bound to a client that has been retired by InterfaceUpdated.
func (h *Outbound) createProxy(ctx context.Context, destination M.Socksaddr) (net.Conn, error) {
	h.clientMu.RLock()
	client, lifetime := h.client, h.clientLifetime
	closed := h.closed
	h.clientMu.RUnlock()
	if closed || client == nil {
		return nil, net.ErrClosed
	}

	dialCtx, cancel := context.WithCancel(ctx)
	stop := context.AfterFunc(lifetime, cancel)
	defer stop()
	defer cancel()
	conn, err := client.CreateProxy(dialCtx, destination)

	h.clientMu.RLock()
	retired := h.closed || h.client != client
	h.clientMu.RUnlock()
	if retired {
		common.Close(conn)
		// A dial may finish after Client.Close took its session snapshot. Close
		// again to collect that late session, and never return its stream.
		client.Close()
		return nil, net.ErrClosed
	}
	return conn, err
}

func (h *Outbound) InterfaceUpdated() {
	h.clientMu.Lock()
	if h.closed {
		h.clientMu.Unlock()
		return
	}
	lifetime, cancel := context.WithCancel(h.clientCtx)
	client, err := anytls.NewClient(lifetime, h.clientConfig)
	if err != nil {
		h.clientMu.Unlock()
		cancel()
		h.logger.Error("reset AnyTLS client: ", err)
		return
	}
	oldClient, oldCancel := h.client, h.clientCancel
	h.client, h.clientLifetime, h.clientCancel = client, lifetime, cancel
	h.clientMu.Unlock()

	oldCancel()
	oldClient.Close()
}

func (h *Outbound) Close() error {
	h.clientMu.Lock()
	if h.closed {
		h.clientMu.Unlock()
		return nil
	}
	h.closed = true
	client, cancel := h.client, h.clientCancel
	h.client = nil
	h.clientMu.Unlock()

	cancel()
	return client.Close()
}
