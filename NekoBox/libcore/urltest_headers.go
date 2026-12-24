package libcore

import (
	"context"
	"fmt"
	"net/http"
	"net/http/httptrace"
	"sync"
	"time"
)

// Only the optional sample uses this marker. A replacement connection would
// reintroduce cold proxy setup and must not be reported as a warm sample.
type warmProbeKey struct{}

type probeHeaderSample struct {
	status int
	ms     int32
	reused bool
	warmOK bool
}

func readProbeHeaders(ctx context.Context, client *http.Client, method, link string) (probeHeaderSample, error) {
	if err := ctx.Err(); err != nil {
		return probeHeaderSample{}, err
	}
	var mu sync.Mutex
	var written time.Time
	var reused bool
	trace := &httptrace.ClientTrace{
		GotConn: func(info httptrace.GotConnInfo) {
			mu.Lock()
			reused = info.Reused
			mu.Unlock()
		},
		WroteHeaders: func() {
			mu.Lock()
			written = time.Now()
			mu.Unlock()
		},
	}
	req, err := http.NewRequestWithContext(httptrace.WithClientTrace(ctx, trace), method, link, nil)
	if err != nil {
		return probeHeaderSample{}, err
	}
	start := time.Now()
	resp, err := client.Do(req)
	if err != nil {
		return probeHeaderSample{}, err
	}
	end := time.Now()
	// HEAD and 204 have no body. For a GET with a body, do not drain
	// untrusted data just to get a second sample.
	warmOK := !resp.Close && resp.Body == http.NoBody
	resp.Body.Close()
	if err := ctx.Err(); err != nil {
		return probeHeaderSample{}, err
	}
	mu.Lock()
	if !written.IsZero() && !written.After(end) {
		start = written
	}
	sample := probeHeaderSample{resp.StatusCode, int32(max(1, end.Sub(start).Milliseconds())), reused, warmOK}
	mu.Unlock()
	return sample, nil
}

// probeURLHeaders keeps HEAD reachability (GET only on explicit rejection),
// then prefers the measured response from the same already-open connection.
func probeURLHeaders(ctx context.Context, client *http.Client, link string) (int32, error) {
	client.CheckRedirect = func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }
	ctx = context.WithValue(ctx, "nb4a_no_concurrent_dial", true)
	method := http.MethodHead
	first, err := readProbeHeaders(ctx, client, method, link)
	if err != nil {
		return 0, err
	}
	if first.status == http.StatusMethodNotAllowed || first.status == http.StatusNotImplemented {
		method = http.MethodGet
		first, err = readProbeHeaders(ctx, client, method, link)
		if err != nil {
			return 0, err
		}
	}
	if first.status < 200 || first.status >= 400 {
		return 0, fmt.Errorf("URL test %s: HTTP %d", method, first.status)
	}
	if !first.warmOK || first.reused {
		return first.ms, nil
	}
	// Leave time to publish a proven reachable result before the shared
	// deadline. Never extend the node budget or turn a good first reply red
	// just because the optional sample stalls, closes, or returns an error.
	budget := 500 * time.Millisecond
	if deadline, ok := ctx.Deadline(); ok {
		budget = min(budget, time.Until(deadline)/2)
	}
	if budget > 0 {
		warmCtx, cancel := context.WithTimeout(context.WithValue(ctx, warmProbeKey{}, true), budget)
		warm, warmErr := readProbeHeaders(warmCtx, client, method, link)
		cancel()
		if err := ctx.Err(); err != nil {
			return 0, err
		}
		if warmErr == nil && warm.reused && warm.status >= 200 && warm.status < 400 {
			return warm.ms, nil
		}
	}
	return first.ms, ctx.Err()
}
