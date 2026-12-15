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
		times = 2
	default:
		return 0, errors.New("unknown urltest standard")
	}

	// The release dialer reads this key. Derive from the caller's budget.
	ctx = context.WithValue(ctx, "nb4a_no_concurrent_dial", true)
	req, err := http.NewRequestWithContext(ctx, "GET", link, nil)
	if err != nil {
		return 0, err
	}

	var elapsed time.Duration
	for i := 0; i < times; i++ {
		start := time.Now()
		sample := req
		var mu sync.Mutex
		var sampleTime time.Time
		mark := func() {
			mu.Lock()
			sampleTime = time.Now()
			mu.Unlock()
		}
		if standard != UrlTestStandard_RTT {
			// Handshake modes retain their original first-byte endpoint.
			sample = req.WithContext(httptrace.WithClientTrace(ctx, &httptrace.ClientTrace{GotFirstResponseByte: mark}))
		} else if i == 1 {
			// Timestamp the measured request, not GetConn (before dialing/TLS)
			// or GotFirstResponseByte (which can refer to an interim response).
			sample = req.WithContext(httptrace.WithClientTrace(ctx, &httptrace.ClientTrace{WroteHeaders: mark}))
		}
		resp, err := client.Do(sample)
		if err != nil {
			return 0, err
		}
		end := time.Now() // Do has parsed a complete final response header.
		if standard == UrlTestStandard_RTT && (resp.StatusCode < 200 || resp.StatusCode >= 400) {
			resp.Body.Close()
			return 0, fmt.Errorf("URL test sample %d: HTTP %d", i+1, resp.StatusCode)
		}
		// A small warm-up body must reach EOF before Close to preserve the
		// connection. Bound the drain by bytes and the shared probe deadline;
		// large bodies may deliberately cause a fresh dial for the sample.
		if standard == UrlTestStandard_RTT && i == 0 {
			_, _ = io.CopyN(io.Discard, resp.Body, 64*1024+1)
		}
		resp.Body.Close()
		if err := ctx.Err(); err != nil {
			return 0, err
		}
		if standard != UrlTestStandard_RTT {
			mu.Lock()
			if !sampleTime.IsZero() {
				end = sampleTime
			}
			mu.Unlock()
		} else if i == 1 {
			mu.Lock()
			// A custom RoundTripper need not implement httptrace. For it,
			// keep the elapsed request time instead of inventing a zero RTT.
			if !sampleTime.IsZero() && !sampleTime.After(end) {
				start = sampleTime
			}
			mu.Unlock()
		}
		elapsed = end.Sub(start)
	}
	return int32(elapsed.Milliseconds()), nil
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
