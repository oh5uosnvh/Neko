package speedtest

import (
	"context"
	"errors"
	"fmt"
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
		var requestWritten, firstByte time.Time
		trace := &httptrace.ClientTrace{
			WroteHeaders: func() {
				mu.Lock()
				requestWritten = time.Now()
				mu.Unlock()
			},
			GotFirstResponseByte: func() {
				mu.Lock()
				firstByte = time.Now()
				mu.Unlock()
			},
		}
		sample = req.WithContext(httptrace.WithClientTrace(ctx, trace))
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
		if standard == UrlTestStandard_RTT {
			if resp.StatusCode < 200 || resp.StatusCode >= 400 {
				mu.Unlock()
				return 0, fmt.Errorf("URL test sample %d: HTTP %d", i+1, resp.StatusCode)
			}
			// The first request warms this private transport. Measure only the
			// second request/response exchange, excluding connect and TLS setup.
			if !requestWritten.IsZero() && !requestWritten.After(end) {
				start = requestWritten
			}
		}
		if standard != UrlTestStandard_RTT && !firstByte.IsZero() {
			end = firstByte
		}
		mu.Unlock()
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
