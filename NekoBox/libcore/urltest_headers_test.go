package libcore

import (
	"context"
	"net/http"
	"net/http/httptest"
	"sync/atomic"
	"testing"
)

func TestProbeURLHeadersUsesSingleHeadWhenSupported(t *testing.T) {
	var requests atomic.Int32
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		requests.Add(1)
		if r.Method != http.MethodHead {
			t.Errorf("method = %q, want HEAD", r.Method)
		}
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
	if requests.Load() != 1 {
		t.Fatalf("requests = %d, want one", requests.Load())
	}
	if _, err := BatchUrlTestCancellable(nil, server.URL, 3500, cancellation); err == nil {
		t.Fatal("batch probe accepted a missing profile")
	}
}
