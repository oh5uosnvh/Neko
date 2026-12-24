package libcore

import (
	"context"
	"errors"
	"net"
	"net/http"
	"net/http/httptest"
	"sync/atomic"
	"testing"
	"time"
)

func TestProbeURLHeadersUsesSingleHeadWhenServerCloses(t *testing.T) {
	var requests atomic.Int32
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		requests.Add(1)
		if r.Method != http.MethodHead {
			t.Errorf("method = %q, want HEAD", r.Method)
		}
		w.Header().Set("Connection", "close")
		w.WriteHeader(http.StatusNoContent)
	}))
	defer server.Close()
	latency, err := probeURLHeaders(context.Background(), server.Client(), server.URL)
	if err != nil || latency < 1 {
		t.Fatalf("probeURLHeaders() = %d, %v", latency, err)
	}
	if got := requests.Load(); got != 1 {
		t.Fatalf("requests = %d, want one", got)
	}
}

func TestProbeURLHeadersFallsBackOnlyForUnsupportedHead(t *testing.T) {
	var heads, gets atomic.Int32
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.Method {
		case http.MethodHead:
			heads.Add(1)
			w.WriteHeader(http.StatusMethodNotAllowed)
		case http.MethodGet:
			gets.Add(1)
			w.WriteHeader(http.StatusNoContent)
		default:
			t.Errorf("unexpected method %q", r.Method)
		}
	}))
	defer server.Close()
	if _, err := probeURLHeaders(context.Background(), server.Client(), server.URL); err != nil {
		t.Fatal(err)
	}
	if heads.Load() != 1 || gets.Load() != 1 {
		t.Fatalf("HEAD=%d GET=%d, want one each", heads.Load(), gets.Load())
	}
}

func TestProbeURLHeadersRejectsServerFailureWithoutRetry(t *testing.T) {
	var requests atomic.Int32
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		requests.Add(1)
		w.WriteHeader(http.StatusServiceUnavailable)
	}))
	defer server.Close()
	if _, err := probeURLHeaders(context.Background(), server.Client(), server.URL); err == nil {
		t.Fatal("expected HTTP 503 to fail")
	}
	if requests.Load() != 1 {
		t.Fatalf("requests = %d, want one", requests.Load())
	}
}

func TestBatchURLTestUsesRunningProfile(t *testing.T) {
	const config = `{"log":{"disabled":true},"outbounds":[{"type":"direct","tag":"proxy"}]}`
	cancellation := NewLatencyCancellation()
	box, err := NewTestSingBoxInstanceCancellable(config, nil, cancellation)
	if err != nil {
		t.Fatal(err)
	}
	defer box.Close()
	if err := box.Start(); err != nil {
		t.Fatal(err)
	}

	var requests atomic.Int32
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		requests.Add(1)
		if r.Method != http.MethodHead || r.URL.Path != "/test" {
			t.Errorf("unexpected request: %s %s", r.Method, r.URL.Path)
			w.WriteHeader(http.StatusNotFound)
			return
		}
		http.Redirect(w, r, "/not-followed", http.StatusFound)
	}))
	defer server.Close()
	if _, err := BatchUrlTestCancellable(box, server.URL+"/test", 3500, cancellation); err != nil {
		t.Fatal(err)
	}
	if requests.Load() != 2 {
		t.Fatalf("requests = %d, want two on one connection", requests.Load())
	}
	if _, err := BatchUrlTestCancellable(nil, server.URL, 3500, cancellation); err == nil {
		t.Fatal("batch probe accepted a missing profile")
	}
}

func TestProbeURLHeadersReportsWarmRTT(t *testing.T) {
	var requests, connections atomic.Int32
	server := httptest.NewUnstartedServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodHead {
			t.Errorf("method = %q, want HEAD", r.Method)
		}
		if requests.Add(1) == 1 {
			time.Sleep(320 * time.Millisecond) // simulate lazy proxy-to-origin setup
		}
		w.WriteHeader(http.StatusNoContent)
	}))
	server.Config.ConnState = func(_ net.Conn, state http.ConnState) {
		if state == http.StateNew {
			connections.Add(1)
		}
	}
	server.Start()
	defer server.Close()
	ctx, cancel := context.WithTimeout(t.Context(), 3500*time.Millisecond)
	defer cancel()
	client := createProxyHttpClient(ctx, nil, 3500*time.Millisecond)
	defer client.CloseIdleConnections()
	latency, err := probeURLHeaders(ctx, client, server.URL)
	if err != nil || latency < 1 || latency >= 280 {
		t.Fatalf("latency = %d, %v; want warm RTT without the 320ms cold delay", latency, err)
	}
	if requests.Load() != 2 || connections.Load() != 1 {
		t.Fatalf("requests = %d, connections = %d; want 2 over 1", requests.Load(), connections.Load())
	}
}

func TestProbeURLHeadersKeepsFirstSuccessWhenWarmSampleFails(t *testing.T) {
	for _, mode := range []string{"HTTP error", "timeout", "silent close", "cancel"} {
		t.Run(mode, func(t *testing.T) {
			ctx, cancel := context.WithTimeout(t.Context(), 2*time.Second)
			defer cancel()
			var requests, connections atomic.Int32
			server := httptest.NewUnstartedServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				if requests.Add(1) == 1 {
					time.Sleep(80 * time.Millisecond)
					w.WriteHeader(http.StatusNoContent)
					return
				}
				switch mode {
				case "HTTP error":
					w.WriteHeader(http.StatusServiceUnavailable)
				case "silent close":
					conn, _, err := w.(http.Hijacker).Hijack()
					if err != nil {
						t.Error(err)
						return
					}
					conn.Close()
				case "cancel":
					cancel()
					<-r.Context().Done()
				case "timeout":
					<-r.Context().Done()
				}
			}))
			server.Config.ConnState = func(_ net.Conn, state http.ConnState) {
				if state == http.StateNew {
					connections.Add(1)
				}
			}
			server.Start()
			defer server.Close()
			client := createProxyHttpClient(ctx, nil, 2*time.Second)
			defer client.CloseIdleConnections()
			latency, err := probeURLHeaders(ctx, client, server.URL)
			if mode == "cancel" {
				if !errors.Is(err, context.Canceled) {
					t.Fatalf("cancellation returned %d, %v", latency, err)
				}
			} else if err != nil || latency < 65 {
				t.Fatalf("first success not retained: %d, %v", latency, err)
			}
			if requests.Load() != 2 || connections.Load() != 1 {
				t.Fatalf("requests = %d, connections = %d; want 2 over 1", requests.Load(), connections.Load())
			}
		})
	}
}

func TestProbeURLHeadersDoesNotDrainFallbackGETBody(t *testing.T) {
	var requests atomic.Int32
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		requests.Add(1)
		if r.Method == http.MethodHead {
			w.Header().Set("Connection", "close")
			w.WriteHeader(http.StatusNotImplemented)
			return
		}
		w.WriteHeader(http.StatusOK)
		w.(http.Flusher).Flush()
		<-r.Context().Done()
	}))
	defer server.Close()
	ctx, cancel := context.WithTimeout(t.Context(), time.Second)
	defer cancel()
	client := createProxyHttpClient(ctx, nil, time.Second)
	defer client.CloseIdleConnections()
	if _, err := probeURLHeaders(ctx, client, server.URL); err != nil || requests.Load() != 2 {
		t.Fatalf("GET fallback waited for body or retried: requests=%d, err=%v", requests.Load(), err)
	}
}
