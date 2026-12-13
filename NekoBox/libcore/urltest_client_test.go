package libcore

import (
	"context"
	"errors"
	"io"
	"net"
	"net/http"
	"testing"
	"time"

	"github.com/sagernet/sing-box/adapter"
	M "github.com/sagernet/sing/common/metadata"
)

type probeTestManager struct {
	adapter.OutboundManager
	proxy, fallback adapter.Outbound
}

func (m probeTestManager) Outbound(tag string) (adapter.Outbound, bool) {
	if tag == "proxy" && m.proxy != nil {
		return m.proxy, true
	}
	return nil, false
}
func (m probeTestManager) Default() adapter.Outbound { return m.fallback }

type blockingProbe struct {
	adapter.Outbound
	entered chan M.Socksaddr
	done    chan error
}

func (d blockingProbe) DialContext(ctx context.Context, network string, dest M.Socksaddr) (net.Conn, error) {
	d.entered <- dest
	<-ctx.Done()
	d.done <- ctx.Err()
	return nil, ctx.Err()
}
func TestProbeRouterAndCancellationReachDial(t *testing.T) {
	for _, explicit := range []bool{true, false} {
		cancel := NewLatencyCancellation()
		budget, stop := cancel.withTimeout(time.Second)
		d := blockingProbe{entered: make(chan M.Socksaddr, 1), done: make(chan error, 1)}
		m := probeTestManager{fallback: d}
		if explicit {
			m.proxy = d
			m.fallback = nil
		}
		client := createProxyHttpClient(budget, m, time.Second)
		req, err := http.NewRequestWithContext(budget, http.MethodGet, "http://probe.invalid:8080", nil)
		if err != nil {
			t.Fatal(err)
		}
		result := make(chan error, 1)
		go func() { _, err := client.Do(req); result <- err }()
		select {
		case dest := <-d.entered:
			if dest.Fqdn != "probe.invalid" || dest.Port != 8080 {
				t.Fatal(dest)
			}
		case <-time.After(time.Second):
			t.Fatal("route not used")
		}
		cancel.Cancel()
		if err := <-result; !errors.Is(err, context.Canceled) {
			t.Fatal(err)
		}
		select {
		case e := <-d.done:
			if !errors.Is(e, context.Canceled) {
				t.Fatal(e)
			}
		case <-time.After(time.Second):
			t.Fatal("detached HTTP dial was not canceled")
		}
		stop()
		client.CloseIdleConnections()
	}
}

type recordingProbe struct {
	adapter.Outbound
	ctx  context.Context
	conn net.Conn
	err  error
}

func (d *recordingProbe) DialContext(ctx context.Context, _ string, _ M.Socksaddr) (net.Conn, error) {
	d.ctx = ctx
	return d.conn, d.err
}

func TestProbeDialLifetime(t *testing.T) {
	for _, mode := range []string{"close", "cancel", "dial-error"} {
		t.Run(mode, func(t *testing.T) {
			left, right := net.Pipe()
			defer left.Close()
			defer right.Close()
			d := &recordingProbe{conn: left}
			if mode == "dial-error" {
				d.err = errors.New("fixture dial failure")
			}
			deadline := time.Now().Add(5 * time.Second)
			budget, stop := context.WithDeadline(context.Background(), deadline)
			defer stop()
			client := createProxyHttpClient(budget, probeTestManager{proxy: d}, time.Second)
			defer client.CloseIdleConnections()
			// The release speedtest marks the request context after deriving its budget.
			req := context.WithValue(context.Background(), "nb4a_no_concurrent_dial", true)
			conn, err := client.Transport.(*http.Transport).DialContext(req, "tcp", "probe.invalid:80")
			if got, ok := d.ctx.Deadline(); !ok || !got.Equal(deadline) || d.ctx.Value("nb4a_no_concurrent_dial") != true {
				t.Fatal("lost original budget or request value")
			}
			if d.err != nil {
				if conn != nil || !errors.Is(err, d.err) {
					t.Fatalf("dial error: %v", err)
				}
			} else {
				if err != nil {
					t.Fatal(err)
				}
				defer conn.Close()
				if err := d.ctx.Err(); err != nil {
					t.Fatalf("dial context dead before first I/O: %v", err)
				}
				if mode == "cancel" {
					stop()
				} else if err := conn.Close(); err != nil {
					t.Fatal(err)
				}
			}
			select {
			case <-d.ctx.Done():
			case <-time.After(time.Second):
				t.Fatal("dial context not released")
			}
			if mode != "cancel" {
				_ = right.SetReadDeadline(time.Now().Add(time.Second))
				if _, err := right.Read(make([]byte, 1)); !errors.Is(err, io.EOF) {
					t.Fatalf("underlying connection not closed: %v", err)
				}
			}
		})
	}
}

func TestProbeMissingRouteDoesNotDirectDial(t *testing.T) {
	ctx, stop := context.WithTimeout(context.Background(), time.Second)
	defer stop()
	client := createProxyHttpClient(ctx, probeTestManager{}, time.Second)
	defer client.CloseIdleConnections()
	_, err := client.Transport.(*http.Transport).DialContext(ctx, "tcp", "127.0.0.1:1")
	if err == nil || err.Error() != "URL test: missing default outbound" {
		t.Fatalf("missing route error: %v", err)
	}
}
