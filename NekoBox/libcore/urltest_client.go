package libcore

import (
	"context"
	"crypto/tls"
	"errors"
	"net"
	"net/http"
	"time"

	"github.com/sagernet/sing-box/adapter"
	M "github.com/sagernet/sing/common/metadata"
)

// Some outbounds return before the stream handshake completes (e.g. gRPC).
// The private probe owns that context until connection close, not dial return.
type probeConn struct {
	net.Conn
	release func()
}

func (c *probeConn) Close() error {
	c.release()
	return c.Conn.Close()
}

func dialProbe(ctx context.Context, manager adapter.OutboundManager, network, addr string) (net.Conn, error) {
	if manager == nil {
		var d net.Dialer
		return d.DialContext(ctx, network, addr)
	}
	out := probeOutbound(manager)
	if out == nil {
		return nil, errors.New("URL test: missing default outbound")
	}
	return out.DialContext(ctx, network, M.ParseSocksaddr(addr))
}

func probeOutbound(manager adapter.OutboundManager) adapter.Outbound {
	if out, ok := manager.Outbound("proxy"); ok {
		return out
	}
	return manager.Default()
}

func createProxyHttpClient(probeCtx context.Context, manager adapter.OutboundManager, timeout time.Duration) *http.Client {
	return newProbeHTTPClient(probeCtx, timeout, func(ctx context.Context, network, addr string) (net.Conn, error) {
		return dialProbe(ctx, manager, network, addr)
	})
}

func newProbeHTTPClient(probeCtx context.Context, timeout time.Duration, dial func(context.Context, string, string) (net.Conn, error)) *http.Client {
	if timeout <= 0 {
		timeout = 5 * time.Second
	}
	transport := &http.Transport{
		DialContext: func(ctx context.Context, network, addr string) (net.Conn, error) {
			// net/http can detach its dial from request cancellation for reuse.
			// This transport is private to one probe, so also bind dials to its budget.
			deadline, ok := probeCtx.Deadline()
			if !ok {
				deadline = time.Now().Add(timeout)
			}
			if err := probeCtx.Err(); err != nil {
				return nil, err
			}
			ctx, cancel := context.WithDeadline(ctx, deadline)
			stop := context.AfterFunc(probeCtx, cancel)
			release := func() { stop(); cancel() }
			conn, err := dial(ctx, network, addr)
			if err != nil {
				release()
				if conn != nil {
					_ = conn.Close()
				}
				return nil, err
			}
			return &probeConn{Conn: conn, release: release}, nil
		},
		TLSHandshakeTimeout:   timeout,
		ResponseHeaderTimeout: timeout,
		DisableKeepAlives:     false,
		MaxIdleConns:          2,
		IdleConnTimeout:       timeout,
	}
	if roots := currentRootCAs(); roots != nil {
		transport.TLSClientConfig = &tls.Config{RootCAs: roots}
	}
	client := &http.Client{
		Transport: transport,
	}
	return client
}
