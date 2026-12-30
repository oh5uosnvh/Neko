package bitboo

import (
	"context"
	"crypto/tls"
	"io"
	"net"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"time"

	"golang.org/x/net/http2"

	E "github.com/sagernet/sing/common/exceptions"
	N "github.com/sagernet/sing/common/network"
)

// xhttpTransport implements BitBoo "D" series: XHTTP stream-one with psk signature.
type xhttpTransport struct {
	opts *transportOptions
}

func (t *xhttpTransport) Close() error { return nil }

func (t *xhttpTransport) DialContext(ctx context.Context) (net.Conn, error) {
	opts := t.opts
	raw, err := opts.dialer.DialContext(ctx, N.NetworkTCP, opts.serverAddr)
	if err != nil {
		return nil, err
	}
	tlsConn := tls.Client(raw, opts.tlsConfig([]string{"h2"}))
	if err != nil {
		raw.Close()
		return nil, err
	}
	if err = tlsConn.HandshakeContext(ctx); err != nil {
		raw.Close()
		return nil, E.Cause(err, "bitboo: tls handshake")
	}
	sig, err := SignD(opts.psk)
	if err != nil {
		tlsConn.Close()
		return nil, err
	}
	path := opts.path
	if !strings.HasSuffix(path, "/") {
		path += "/"
	}
	referer := "https://" + opts.host + path + "?x_padding=" + strings.Repeat("X", 256)
	pr, pw := io.Pipe()
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, "https://"+opts.host+path, pr)
	if err != nil {
		tlsConn.Close()
		return nil, err
	}
	req.Host = opts.host
	req.Header.Set("Content-Type", "application/grpc")
	req.Header.Set("x-bt-sig", sig)
	req.Header.Set("Referer", referer)
	req.Header.Set("User-Agent", "Mozilla/5.0")
	var once sync.Once
	h2 := &http2.Transport{
		AllowHTTP: false,
		DialTLSContext: func(ctx context.Context, network, addr string, cfg *tls.Config) (net.Conn, error) {
			var out net.Conn = tlsConn
			once.Do(func() {})
			return out, nil
		},
	}
	type result struct {
		resp *http.Response
		err  error
	}
	ch := make(chan result, 1)
	go func() {
		resp, err := h2.RoundTrip(req)
		ch <- result{resp, err}
	}()
	var resp *http.Response
	select {
	case <-ctx.Done():
		pw.CloseWithError(ctx.Err())
		tlsConn.Close()
		return nil, ctx.Err()
	case r := <-ch:
		if r.err != nil {
			pw.CloseWithError(r.err)
			tlsConn.Close()
			return nil, E.Cause(r.err, "bitboo-D: round trip")
		}
		resp = r.resp
	}
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		pw.CloseWithError(E.New("bitboo-D: http ", strconv.Itoa(resp.StatusCode)))
		resp.Body.Close()
		tlsConn.Close()
		return nil, E.New("bitboo-D: server returned ", resp.StatusCode)
	}
	return &streamConn{
		reader: resp.Body,
		writer: pw,
		closer: func() error {
			pw.Close()
			resp.Body.Close()
			return tlsConn.Close()
		},
	}, nil
}

// streamConn adapts a HTTP request body/response body pair to net.Conn.
type streamConn struct {
	reader io.ReadCloser
	writer *io.PipeWriter

	closer    func() error
	closeOnce sync.Once
	closeErr  error

	readDeadline  time.Time
	writeDeadline time.Time
}

func (c *streamConn) Read(p []byte) (int, error)  { return c.reader.Read(p) }
func (c *streamConn) Write(p []byte) (int, error) { return c.writer.Write(p) }
func (c *streamConn) Close() error {
	c.closeOnce.Do(func() { c.closeErr = c.closer() })
	return c.closeErr
}

func (c *streamConn) LocalAddr() net.Addr  { return dummyAddr("bitboo-local") }
func (c *streamConn) RemoteAddr() net.Addr { return dummyAddr("bitboo-remote") }

func (c *streamConn) SetDeadline(t time.Time) error {
	c.readDeadline, c.writeDeadline = t, t
	return nil
}
func (c *streamConn) SetReadDeadline(t time.Time) error  { c.readDeadline = t; return nil }
func (c *streamConn) SetWriteDeadline(t time.Time) error { c.writeDeadline = t; return nil }

type dummyAddr string

func (a dummyAddr) Network() string { return "bitboo" }
func (a dummyAddr) String() string  { return string(a) }
