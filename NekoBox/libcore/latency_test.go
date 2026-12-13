package libcore

import (
	"context"
	"errors"
	"net/http"
	"net/http/httptest"
	"sync/atomic"
	"testing"
	"time"
)

func TestLatencyCancellationOwnsOnlyItsEphemeralBox(t *testing.T) {
	const config = `{"log":{"disabled":true},"outbounds":[{"type":"direct","tag":"proxy"}]}`
	probe := NewLatencyCancellation()
	b, err := NewTestSingBoxInstanceCancellable(config, nil, probe)
	if err != nil {
		t.Fatal(err)
	}
	defer b.Close()
	if err := b.Start(); err != nil {
		t.Fatal(err)
	}
	probe.Cancel()
	if !errors.Is(b.lifetime.Err(), context.Canceled) {
		t.Fatalf("startup lifetime: %v", b.lifetime.Err())
	}
	if b, err := NewTestSingBoxInstanceCancellable(config, nil, probe); b != nil || !errors.Is(err, context.Canceled) {
		t.Fatalf("pre-cancelled construction: %p %v", b, err)
	}
}

func TestLatencyCorePreservesProbeStatusAndDoesNotFollowRedirects(t *testing.T) {
	var hits atomic.Int32
	fixture := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodGet || r.URL.Path != "/generate_204" {
			t.Errorf("unexpected request: %s %s", r.Method, r.URL.Path)
			w.WriteHeader(http.StatusNotFound)
			return
		}
		hits.Add(1)
		http.Redirect(w, r, "/not-followed", http.StatusFound)
	}))
	defer fixture.Close()
	if _, err := UrlTest(nil, fixture.URL+"/generate_204", 3500); err != nil {
		t.Fatal(err)
	}
	if hits.Load() != 2 {
		t.Fatalf("got %d requests, want both RTT samples", hits.Load())
	}
}

func TestLatencyCoreTimeoutAndCancellationReachHTTP(t *testing.T) {
	entered := make(chan struct{}, 1)
	fixture := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		select {
		case entered <- struct{}{}:
		default:
		}
		<-r.Context().Done()
	}))
	defer fixture.Close()
	start := time.Now()
	if _, err := UrlTest(nil, fixture.URL, 100); !errors.Is(err, context.DeadlineExceeded) {
		t.Fatalf("timeout did not reach HTTP: %v", err)
	}
	if time.Since(start) > 2*time.Second {
		t.Fatal("100ms timeout was not applied")
	}
	select {
	case <-entered:
	default:
		t.Fatal("deadline expired before calling the HTTP fixture")
	}
	probe := NewLatencyCancellation()
	done := make(chan error, 1)
	go func() {
		_, err := UrlTestCancellable(nil, fixture.URL, 3500, probe)
		done <- err
	}()
	select {
	case <-entered:
	case <-time.After(2 * time.Second):
		t.Fatal("probe never reached fixture")
	}
	probe.Cancel()
	select {
	case err := <-done:
		if !errors.Is(err, context.Canceled) {
			t.Fatalf("wrong result after cancellation: %v", err)
		}
	case <-time.After(time.Second):
		t.Fatal("cancellation did not unblock HTTP")
	}
	if _, err := UrlTestCancellable(nil, fixture.URL, 3500, probe); !errors.Is(err, context.Canceled) {
		t.Fatalf("pre-cancelled probe returned: %v", err)
	}
}

func TestLatencyCoreFortyFiveEphemeralBoxesOverlap(t *testing.T) {
	const count = 45
	entered := make(chan struct{}, count*2)
	release := make(chan struct{})
	fixture := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		entered <- struct{}{}
		select {
		case <-release:
			w.WriteHeader(http.StatusNoContent)
		case <-r.Context().Done():
		}
	}))
	defer fixture.Close()
	defer func() {
		select {
		case <-release:
		default:
			close(release)
		}
	}()
	const config = `{"log":{"disabled":true},"outbounds":[{"type":"direct","tag":"proxy"}]}`
	results := make(chan error, count)
	for range count {
		go func() {
			results <- func() error {
				instance, err := NewTestSingBoxInstance(config, nil)
				if err != nil {
					return err
				}
				defer instance.Close()
				if err := instance.Start(); err != nil {
					return err
				}
				_, err = UrlTestCancellable(instance, fixture.URL+"/generate_204", 8000, NewLatencyCancellation())
				return err
			}()
		}()
	}
	gate := time.NewTimer(6 * time.Second)
	defer gate.Stop()
	for n := range count {
		select {
		case <-entered:
		case err := <-results:
			t.Fatalf("probe exited before the gate opened: %v", err)
		case <-gate.C:
			t.Fatalf("only %d of %d requests overlapped", n, count)
		}
	}
	close(release)
	for range count {
		if err := <-results; err != nil {
			t.Fatal(err)
		}
	}
	if got := len(entered); got != count {
		t.Fatalf("got %d second samples, want %d", got, count)
	}
}
