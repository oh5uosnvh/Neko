package libcore

import (
	"context"
	"fmt"
	"net/http"
	"net/http/httptrace"
	"sync"
	"time"
)

// probeURLHeaders checks reachability without waiting for a response body or
// requiring a second successful request. Both methods share the caller's deadline.
func probeURLHeaders(ctx context.Context, client *http.Client, link string) (int32, error) {
	client.CheckRedirect = func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }
	ctx = context.WithValue(ctx, "nb4a_no_concurrent_dial", true)
	method := http.MethodHead
	for {
		if err := ctx.Err(); err != nil {
			return 0, err
		}
		var mu sync.Mutex
		var written time.Time
		trace := &httptrace.ClientTrace{WroteHeaders: func() {
			mu.Lock()
			written = time.Now()
			mu.Unlock()
		}}
		req, err := http.NewRequestWithContext(httptrace.WithClientTrace(ctx, trace), method, link, nil)
		if err != nil {
			return 0, err
		}
		start := time.Now()
		resp, err := client.Do(req)
		if err != nil {
			return 0, err
		}
		end := time.Now()
		resp.Body.Close()
		if err := ctx.Err(); err != nil {
			return 0, err
		}
		status := resp.StatusCode
		if method == http.MethodHead && (status == http.StatusMethodNotAllowed || status == http.StatusNotImplemented) {
			method = http.MethodGet
			continue
		}
		if status < 200 || status >= 400 {
			return 0, fmt.Errorf("URL test %s: HTTP %d", method, status)
		}
		mu.Lock()
		if !written.IsZero() && !written.After(end) {
			start = written
		}
		mu.Unlock()
		return int32(max(1, end.Sub(start).Milliseconds())), nil
	}
}
