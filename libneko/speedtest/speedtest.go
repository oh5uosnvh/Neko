package speedtest

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptrace"
	"sync"
	"time"
)

const UrlTestStandard_RTT = 0
const UrlTestStandard_Handshake = 1
const UrlTestStandard_FisrtHandshake = 2

func UrlTest(client *http.Client, link string, timeout int32, standard int) (int32, error) {
	ctx, cancel := context.WithTimeout(context.Background(), time.Duration(timeout)*time.Millisecond)
	defer cancel()
	return UrlTestContext(ctx, client, link, standard)
}

// UrlTestContext measures response headers without following redirects. The
// caller's context limits both requests together, including dial, DNS, and TLS.
func UrlTestContext(ctx context.Context, client *http.Client, link string, standard int) (int32, error) {
	if client == nil {
		return 0, fmt.Errorf("no client")
	}
	defer client.CloseIdleConnections()

	client.CheckRedirect = func(req *http.Request, via []*http.Request) error {
		return http.ErrUseLastResponse
	}

	var times int

	switch standard {
	case UrlTestStandard_FisrtHandshake:
		times = 1
	case UrlTestStandard_Handshake:
		times = 2
		rt := client.Transport.(*http.Transport)
		rt.DisableKeepAlives = true
	case UrlTestStandard_RTT:
		// RTT uses its own warm-up and measurement below.
	default:
		return 0, errors.New("unknown urltest standard")
	}

	// The release dialer reads this key. Derive from the caller's budget.
	ctx = context.WithValue(ctx, "nb4a_no_concurrent_dial", true)
	req, err := http.NewRequestWithContext(ctx, "GET", link, nil)
	if err != nil {
		return 0, err
	}

	if standard == UrlTestStandard_RTT {
		return measureRTT(client, req)
	}

	var elapsed time.Duration
	for i := 0; i < times; i++ {
		start := time.Now()
		var mu sync.Mutex
		var firstByte time.Time
		// Handshake modes retain their original first-byte endpoint.
		trace := &httptrace.ClientTrace{GotFirstResponseByte: func() {
			mu.Lock()
			firstByte = time.Now()
			mu.Unlock()
		}}
		sample := req.WithContext(httptrace.WithClientTrace(ctx, trace))
		resp, err := client.Do(sample)
		if err != nil {
			return 0, err
		}
		end := time.Now() // Do has parsed a complete final response header.
		resp.Body.Close()
		if err := ctx.Err(); err != nil {
			return 0, err
		}
		mu.Lock()
		if !firstByte.IsZero() {
			end = firstByte
		}
		mu.Unlock()
		elapsed = end.Sub(start)
	}
	return int32(elapsed.Milliseconds()), nil
}

func measureRTT(client *http.Client, req *http.Request) (int32, error) {
	ctx := req.Context()
	warmCtx, cancelWarmup := context.WithCancel(ctx)
	defer cancelWarmup()
	warm, err := client.Do(req.WithContext(warmCtx))
	if err != nil {
		return 0, err
	}
	if ctx.Err() == nil && validStatus(warm) && !warm.Close && warm.ContentLength > 0 && warm.ContentLength <= 64<<10 {
		// HTTP/1.x needs EOF before it can reuse the connection. Only drain
		// small, framed bodies, and abandon reuse if the body stalls. This
		// does not extend the caller's deadline or time the warm-up body.
		timer := time.AfterFunc(100*time.Millisecond, cancelWarmup)
		_, _ = io.CopyN(io.Discard, warm.Body, warm.ContentLength+1)
		timer.Stop()
	}
	warm.Body.Close()
	cancelWarmup()
	if err := ctx.Err(); err != nil {
		return 0, err
	}
	if !validStatus(warm) {
		return 0, fmt.Errorf("URL test sample 1: HTTP %d", warm.StatusCode)
	}

	start := time.Now()
	resp, err := client.Do(req)
	elapsed := time.Since(start) // Complete final headers, including a redial if needed.
	if err != nil {
		return 0, err
	}
	resp.Body.Close()
	if err := ctx.Err(); err != nil {
		return 0, err
	}
	if !validStatus(resp) {
		return 0, fmt.Errorf("URL test sample 2: HTTP %d", resp.StatusCode)
	}
	return int32(elapsed.Milliseconds()), nil
}

func validStatus(resp *http.Response) bool {
	return resp.StatusCode >= 200 && resp.StatusCode < 400
}

func TcpPing(address string, timeout int32) (ms int32, err error) {
	startTime := time.Now()
	c, err := net.DialTimeout("tcp", address, time.Duration(timeout)*time.Millisecond)
	endTime := time.Now()
	if err == nil {
		ms = int32(endTime.Sub(startTime).Milliseconds())
		c.Close()
	}
	return
}
