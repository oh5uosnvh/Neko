package libcore

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"net/url"
	"syscall"
	"testing"
	"time"
)

func TestControlProbeFailureCodesUseWrappedCause(t *testing.T) {
	for _, tc := range []struct {
		err  error
		want int32
	}{
		{context.DeadlineExceeded, ControlProbeTimeout},
		{context.Canceled, ControlProbeCanceled},
		{syscall.ECONNRESET, ControlProbeReset},
		{syscall.ECONNREFUSED, ControlProbeRefused},
		{io.EOF, ControlProbeClosed},
		{io.ErrUnexpectedEOF, ControlProbeClosed},
		{&net.DNSError{IsTimeout: true}, ControlProbeTimeout},
		{&net.DNSError{IsNotFound: true}, ControlProbeDNS},
		{errors.New("unknown"), ControlProbeUnavailable},
	} {
		err := &url.Error{Op: "Get", URL: "http://timeout.invalid/connection-reset", Err: fmt.Errorf("dial: %w", tc.err)}
		if got := controlProbeResult(0, err); got != tc.want {
			t.Errorf("cause %T: got %d want %d", tc.err, got, tc.want)
		}
	}
	if controlProbeResult(0, nil) != 0 || controlProbeResult(317, nil) != 317 {
		t.Fatal("valid RTT changed")
	}
}

func TestControlProbeFastHTTPConnect503AndStableDeadline(t *testing.T) {
	seen := make(chan string, 4)
	proxy := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		seen <- r.Method
		w.WriteHeader(http.StatusServiceUnavailable)
	}))
	defer proxy.Close()
	port := proxy.Listener.Addr().(*net.TCPAddr).Port
	b, err := NewSingBoxInstance(fmt.Sprintf(`{"log":{"disabled":true},"outbounds":[{"type":"http","tag":"proxy","server":"127.0.0.1","server_port":%d}]}`, port), nil)
	if err != nil {
		t.Fatal(err)
	}
	defer b.Close()
	if err := b.Start(); err != nil {
		t.Fatal(err)
	}
	start := time.Now()
	if code := b.MeasureControlLatency("http://fixture.invalid/probe", 3508, NewLatencyCancellation()); code != ControlProbeUnavailable {
		t.Fatalf("HTTP CONNECT 503 returned %d", code)
	}
	if elapsed := time.Since(start); elapsed >= 500*time.Millisecond {
		t.Fatalf("local 503 took %v", elapsed)
	} else {
		t.Logf("CONNECT 503: unavailable in %v", elapsed)
	}
	select {
	case method := <-seen:
		if method != http.MethodConnect {
			t.Fatal(method)
		}
	default:
		t.Fatal("no proxy request")
	}

	blocked := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { <-r.Context().Done() }))
	defer blocked.Close()
	direct, err := NewSingBoxInstance(`{"log":{"disabled":true},"outbounds":[{"type":"direct","tag":"proxy"}]}`, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer direct.Close()
	if err := direct.Start(); err != nil {
		t.Fatal(err)
	}
	start = time.Now()
	if code := direct.MeasureControlLatency(blocked.URL, 3508, NewLatencyCancellation()); code != ControlProbeTimeout {
		t.Fatalf("silent peer returned %d", code)
	}
	if elapsed := time.Since(start); elapsed < 3500*time.Millisecond || elapsed > 5*time.Second {
		t.Fatalf("3508 ms budget took %v", elapsed)
	} else {
		t.Logf("silent endpoint: timeout in %v", elapsed)
	}
	reset := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		c, _, err := w.(http.Hijacker).Hijack()
		if err != nil {
			t.Error(err)
			return
		}
		defer c.Close()
		if err := c.(*net.TCPConn).SetLinger(0); err != nil {
			t.Error(err)
		}
	}))
	defer reset.Close()
	start = time.Now()
	if code := direct.MeasureControlLatency(reset.URL, 3508, NewLatencyCancellation()); code != ControlProbeReset {
		t.Fatalf("TCP RST returned %d", code)
	}
	if elapsed := time.Since(start); elapsed >= 500*time.Millisecond {
		t.Fatalf("local reset took %v", elapsed)
	} else {
		t.Logf("TCP RST: reset in %v", elapsed)
	}
}
