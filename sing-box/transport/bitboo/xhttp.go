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
// A single HTTP/2 connection is shared by every stream: the handshake to the
// edge takes seconds on mobile networks, so paying it once is the difference
// between a usable node and a hanging first request.
type xhttpTransport struct {
	opts *transportOptions

	mu     sync.Mutex
	client *http2.ClientConn
	raw    net.Conn
}

const firstStreamTimeout = 4 * time.Second

func stopTimer(timer *time.Timer) {
	if timer != nil {
		timer.Stop()
	}
}

func (t *xhttpTransport) dropClient() {
	t.mu.Lock()
	defer t.mu.Unlock()
	if t.raw != nil {
		_ = t.raw.Close()
	}
	t.raw = nil
	t.client = nil
}

func (t *xhttpTransport) Close() error {
	t.mu.Lock()
	defer t.mu.Unlock()
	if t.raw != nil {
		_ = t.raw.Close()
		t.raw = nil
	}
	t.client = nil
	return nil
}

func (t *xhttpTransport) getClient(ctx context.Context) (client *http2.ClientConn, fresh bool, err error) {
	t.mu.Lock()
	defer t.mu.Unlock()
	if t.client != nil && t.client.CanTakeNewRequest() {
		return t.client, false, nil
	}
	if t.raw != nil {
		_ = t.raw.Close()
		t.raw = nil
	}
	raw, dialErr := t.opts.dialer.DialContext(ctx, N.NetworkTCP, t.opts.serverAddr)
	if dialErr != nil {
		return nil, false, dialErr
	}
	tlsConn := tls.Client(raw, t.opts.tlsConfig([]string{"h2"}))
	if hsErr := tlsConn.HandshakeContext(ctx); hsErr != nil {
		raw.Close()
		return nil, false, E.Cause(hsErr, "bitboo: tls handshake")
	}
	transport := &http2.Transport{
		AllowHTTP: false,
		DialTLSContext: func(context.Context, string, string, *tls.Config) (net.Conn, error) {
			return tlsConn, nil
		},
	}
	conn, err := transport.NewClientConn(tlsConn)
	if err != nil {
		tlsConn.Close()
		return nil, false, E.Cause(err, "bitboo: h2 client")
	}
	t.client = conn
	t.raw = tlsConn
	return conn, true, nil
}

func (t *xhttpTransport) DialContext(ctx context.Context) (net.Conn, error) {
	opts := t.opts
	sig, err := SignD(opts.psk)
	if err != nil {
		return nil, err
	}
	path := opts.path
	if path == "" {
		path = "/"
	}
	if !strings.HasSuffix(path, "/") {
		path += "/"
	}
	referer := "https://" + opts.host + path + "?x_padding=" + strings.Repeat("X", 256)

	var lastErr error
	for attempt := 0; attempt < 4; attempt++ {
		client, fresh, err := t.getClient(ctx)
		if err != nil {
			lastErr = err
			continue
		}
		pr, pw := io.Pipe()
		attemptCtx, cancel := context.WithCancel(ctx)
		req, err := http.NewRequestWithContext(attemptCtx, http.MethodPost, "https://"+opts.host+path, pr)
		if err != nil {
			cancel()
			pw.CloseWithError(err)
			return nil, err
		}
		req.Host = opts.host
		req.Header.Set("Content-Type", "application/grpc")
		req.Header.Set("x-bt-sig", sig)
		req.Header.Set("Referer", referer)
		req.Header.Set("User-Agent", "Mozilla/5.0")
		type result struct {
			resp *http.Response
			err  error
		}
		ch := make(chan result, 1)
		go func() {
			resp, err := client.RoundTrip(req)
			ch <- result{resp, err}
		}()
		// A stream can be swallowed by the BitBoo edge (fresh or idle connection)
		// and never answered; the browser then loads forever until the user
		// reloads. Watch every request for a response header and rebuild the
		// connection instead of hanging.
		_ = fresh
		timer := time.NewTimer(firstStreamTimeout)
		watchdog := timer.C
		var resp *http.Response
		select {
		case <-ctx.Done():
			stopTimer(timer)
			cancel()
			pw.CloseWithError(ctx.Err())
			return nil, ctx.Err()
		case <-watchdog:
			cancel()
			pw.CloseWithError(E.New("bitboo-D: first stream timed out"))
			lastErr = E.New("bitboo-D: first stream timed out")
			t.dropClient()
			continue
		case r := <-ch:
			stopTimer(timer)
			if r.err != nil {
				cancel()
				pw.CloseWithError(r.err)
				lastErr = E.Cause(r.err, "bitboo-D: round trip")
				// The shared connection may be dead: drop it and retry once.
				t.dropClient()
				continue
			}
			resp = r.resp
		}
		if resp.StatusCode < 200 || resp.StatusCode >= 300 {
			cancel()
			pw.CloseWithError(E.New("bitboo-D: http ", strconv.Itoa(resp.StatusCode)))
			resp.Body.Close()
			return nil, E.New("bitboo-D: server returned ", resp.StatusCode)
		}
		return &streamConn{
			reader: resp.Body,
			writer: pw,
			closer: func() error {
				cancel()
				pw.Close()
				return resp.Body.Close()
			},
		}, nil
	}
	if lastErr == nil {
		lastErr = E.New("bitboo-D: dial failed")
	}
	return nil, lastErr
}

// streamConn adapts a HTTP request body/response body pair to net.Conn.
type streamConn struct {
	reader io.ReadCloser
	writer *io.PipeWriter

	closer    func() error
	closeOnce sync.Once
	closeErr  error

	deadlineMu    sync.Mutex
	readTimer     *time.Timer
	writeTimer    *time.Timer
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
	_ = c.SetReadDeadline(t)
	return c.SetWriteDeadline(t)
}

// Deadlines are enforced by closing the underlying stream: the shared HTTP/2
// connection cannot carry per-stream deadlines, and a stuck stream must not
// leave the application blocked forever.
func (c *streamConn) SetReadDeadline(t time.Time) error {
	c.deadlineMu.Lock()
	defer c.deadlineMu.Unlock()
	c.readDeadline = t
	if c.readTimer != nil {
		c.readTimer.Stop()
		c.readTimer = nil
	}
	if !t.IsZero() {
		delay := time.Until(t)
		if delay < 0 {
			delay = 0
		}
		c.readTimer = time.AfterFunc(delay, func() { _ = c.reader.Close() })
	}
	return nil
}

func (c *streamConn) SetWriteDeadline(t time.Time) error {
	c.deadlineMu.Lock()
	defer c.deadlineMu.Unlock()
	c.writeDeadline = t
	if c.writeTimer != nil {
		c.writeTimer.Stop()
		c.writeTimer = nil
	}
	if !t.IsZero() {
		delay := time.Until(t)
		if delay < 0 {
			delay = 0
		}
		c.writeTimer = time.AfterFunc(delay, func() { _ = c.writer.Close() })
	}
	return nil
}

type dummyAddr string

func (a dummyAddr) Network() string { return "bitboo" }
func (a dummyAddr) String() string  { return string(a) }
