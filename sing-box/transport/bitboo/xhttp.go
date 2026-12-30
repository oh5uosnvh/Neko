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
//
// One HTTP/2 connection is shared by all streams so the (slow) handshake to the
// BitBoo edge is paid once. DialContext never waits for the HTTP response
// headers: stream-one servers only start proxying after they receive the VLESS
// request in the POST body, so waiting here deadlocks until the request times
// out. The HTTP/2 round trip runs in the background and Read waits for it.
type xhttpTransport struct {
	opts *transportOptions

	mu     sync.Mutex
	client *http2.ClientConn
	raw    net.Conn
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

func (t *xhttpTransport) dropClient() {
	t.mu.Lock()
	defer t.mu.Unlock()
	if t.raw != nil {
		_ = t.raw.Close()
	}
	t.raw = nil
	t.client = nil
}

func (t *xhttpTransport) getClient(ctx context.Context) (*http2.ClientConn, error) {
	t.mu.Lock()
	defer t.mu.Unlock()
	if t.client != nil && t.client.CanTakeNewRequest() {
		return t.client, nil
	}
	if t.raw != nil {
		_ = t.raw.Close()
		t.raw = nil
	}
	raw, err := t.opts.dialer.DialContext(ctx, N.NetworkTCP, t.opts.serverAddr)
	if err != nil {
		return nil, err
	}
	tlsConn := tls.Client(raw, t.opts.tlsConfig([]string{"h2"}))
	if err = tlsConn.HandshakeContext(ctx); err != nil {
		raw.Close()
		return nil, E.Cause(err, "bitboo: tls handshake")
	}
	transport := &http2.Transport{
		AllowHTTP: false,
		DialTLSContext: func(context.Context, string, string, *tls.Config) (net.Conn, error) {
			return tlsConn, nil
		},
	}
	client, err := transport.NewClientConn(tlsConn)
	if err != nil {
		tlsConn.Close()
		return nil, E.Cause(err, "bitboo: h2 client")
	}
	t.client = client
	t.raw = tlsConn
	return client, nil
}

type roundTripResult struct {
	resp *http.Response
	err  error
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
	referer := "https://" + opts.host + path + "?x_padding=" + strings.Repeat("X", 300)

	client, err := t.getClient(ctx)
	if err != nil {
		return nil, err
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
	req.Header.Set("Accept", "*/*")
	req.Header.Set("User-Agent", "Mozilla/5.0")
	ch := make(chan roundTripResult, 1)
	go func() {
		resp, err := client.RoundTrip(req)
		ch <- roundTripResult{resp: resp, err: err}
	}()
	conn := &streamConn{
		writer: pw,
		ready:  make(chan struct{}),
		cancel: cancel,
		drop:   t.dropClient,
	}
	go conn.awaitResponse(ch)
	return conn, nil
}

// streamConn adapts a HTTP request body/response body pair to net.Conn.
type streamConn struct {
	writer *io.PipeWriter
	cancel context.CancelFunc
	drop   func()

	ready   chan struct{}
	resp    *http.Response
	respErr error

	closeOnce sync.Once
	closeErr  error
	closed    bool

	deadlineMu sync.Mutex
	readTimer  *time.Timer
	writeTimer *time.Timer
}

func (c *streamConn) awaitResponse(ch <-chan roundTripResult) {
	r := <-ch
	if r.err != nil {
		c.respErr = E.Cause(r.err, "bitboo-D: round trip")
		c.drop()
	} else if r.resp.StatusCode < 200 || r.resp.StatusCode >= 300 {
		c.respErr = E.New("bitboo-D: server returned ", strconv.Itoa(r.resp.StatusCode))
		r.resp.Body.Close()
	} else {
		c.resp = r.resp
	}
	close(c.ready)
}

func (c *streamConn) Read(p []byte) (int, error) {
	<-c.ready
	if c.respErr != nil {
		return 0, c.respErr
	}
	n, err := c.resp.Body.Read(p)
	if err != nil && err != io.EOF {
		// A broken stream must not poison the shared connection.
		c.drop()
	}
	return n, err
}

func (c *streamConn) Write(p []byte) (int, error) {
	if c.isClosed() {
		return 0, io.ErrClosedPipe
	}
	return c.writer.Write(p)
}

func (c *streamConn) isClosed() bool {
	c.deadlineMu.Lock()
	defer c.deadlineMu.Unlock()
	return c.closed
}

func (c *streamConn) Close() error {
	c.closeOnce.Do(func() {
		c.deadlineMu.Lock()
		c.closed = true
		if c.readTimer != nil {
			c.readTimer.Stop()
		}
		if c.writeTimer != nil {
			c.writeTimer.Stop()
		}
		c.deadlineMu.Unlock()
		_ = c.writer.Close()
		select {
		case <-c.ready:
			if c.resp != nil {
				_ = c.resp.Body.Close()
			}
		default:
			// Round trip may still be running; let the context cancel it.
		}
		c.cancel()
	})
	return c.closeErr
}

func (c *streamConn) LocalAddr() net.Addr  { return dummyAddr("bitboo-local") }
func (c *streamConn) RemoteAddr() net.Addr { return dummyAddr("bitboo-remote") }

func (c *streamConn) SetDeadline(t time.Time) error {
	_ = c.SetReadDeadline(t)
	return c.SetWriteDeadline(t)
}

// Deadlines are enforced by closing the stream: the shared HTTP/2 connection has
// no per-stream deadlines.
func (c *streamConn) SetReadDeadline(t time.Time) error {
	c.deadlineMu.Lock()
	defer c.deadlineMu.Unlock()
	if c.readTimer != nil {
		c.readTimer.Stop()
		c.readTimer = nil
	}
	if !t.IsZero() && !c.closed {
		delay := time.Until(t)
		if delay < 0 {
			delay = 0
		}
		c.readTimer = time.AfterFunc(delay, func() {
			_ = c.writer.Close()
		})
	}
	return nil
}

func (c *streamConn) SetWriteDeadline(t time.Time) error {
	c.deadlineMu.Lock()
	defer c.deadlineMu.Unlock()
	if c.writeTimer != nil {
		c.writeTimer.Stop()
		c.writeTimer = nil
	}
	if !t.IsZero() && !c.closed {
		delay := time.Until(t)
		if delay < 0 {
			delay = 0
		}
		c.writeTimer = time.AfterFunc(delay, func() {
			_ = c.writer.Close()
		})
	}
	return nil
}

type dummyAddr string

func (a dummyAddr) Network() string { return "bitboo" }
func (a dummyAddr) String() string  { return string(a) }
