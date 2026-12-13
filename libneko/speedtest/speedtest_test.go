package speedtest

import (
	"context"
	"errors"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"net/http/httptrace"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

type fixtureTransport func(*http.Request) (*http.Response, error)

func (f fixtureTransport) RoundTrip(r *http.Request) (*http.Response, error) { return f(r) }

func TestURLTestMeasuresSecondRequestThroughFinalHeaders(t *testing.T) {
	for _, closeConn := range []bool{false, true} {
		t.Run(map[bool]string{true: "redial", false: "reuse"}[closeConn], func(t *testing.T) {
			var hits, dials atomic.Int32
			srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				if closeConn {
					w.Header().Set("Connection", "close")
				}
				if hits.Add(1) == 2 {
					w.WriteHeader(103)
					time.Sleep(40 * time.Millisecond)
				}
				w.WriteHeader(204)
			}))
			defer srv.Close()
			tr := &http.Transport{DialContext: func(ctx context.Context, network, addr string) (net.Conn, error) {
				if dials.Add(1) == 2 {
					time.Sleep(50 * time.Millisecond)
				}
				var d net.Dialer
				return d.DialContext(ctx, network, addr)
			}}
			var reuse []bool
			ctx := httptrace.WithClientTrace(context.Background(), &httptrace.ClientTrace{GotConn: func(info httptrace.GotConnInfo) { reuse = append(reuse, info.Reused) }})
			got, err := UrlTestContext(ctx, &http.Client{Transport: tr}, srv.URL, UrlTestStandard_RTT)
			if err != nil || hits.Load() != 2 || len(reuse) != 2 || reuse[0] || reuse[1] == closeConn || got < 40 || (closeConn && got < 90) {
				t.Fatalf("ms=%d err=%v hits=%d reuse=%v", got, err, hits.Load(), reuse)
			}
		})
	}
}

func TestURLTestWarmupBody(t *testing.T) {
	for _, tc := range []struct {
		name   string
		length string
		body   string
		stall  bool
		reuse  bool
	}{
		{name: "small-framed", length: "4", body: "warm", reuse: true},
		{name: "unknown", body: "warm"},
		{name: "oversize", length: "65537", body: "warm"},
		{name: "stalled", length: "4", stall: true},
	} {
		t.Run(tc.name, func(t *testing.T) {
			var hits, dials atomic.Int32
			srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				if hits.Add(1) == 2 {
					w.WriteHeader(http.StatusNoContent)
					return
				}
				if tc.length != "" {
					w.Header().Set("Content-Length", tc.length)
				}
				w.WriteHeader(http.StatusOK)
				w.(http.Flusher).Flush()
				if tc.stall {
					<-r.Context().Done()
					return
				}
				_, _ = io.WriteString(w, tc.body)
				if tc.name == "oversize" {
					<-r.Context().Done()
				}
			}))
			defer srv.Close()
			tr := &http.Transport{DialContext: func(ctx context.Context, network, addr string) (net.Conn, error) {
				dials.Add(1)
				var d net.Dialer
				return d.DialContext(ctx, network, addr)
			}}
			ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
			defer cancel()
			if _, err := UrlTestContext(ctx, &http.Client{Transport: tr}, srv.URL, UrlTestStandard_RTT); err != nil {
				t.Fatal(err)
			}
			wantDials := int32(2)
			if tc.reuse {
				wantDials = 1
			}
			if hits.Load() != 2 || dials.Load() != wantDials {
				t.Fatalf("hits=%d dials=%d; want hits=2 dials=%d", hits.Load(), dials.Load(), wantDials)
			}
		})
	}
}

func TestURLTestStatusAndCancellation(t *testing.T) {
	for _, status := range [][]int{{503}, {204, 429}, {302, 204}, {204, 204}} {
		var hits int
		ctx, cancel := context.WithCancel(context.Background())
		client := &http.Client{Transport: fixtureTransport(func(r *http.Request) (*http.Response, error) {
			code := status[hits]
			hits++
			if status[0] == 204 && code == 204 && hits == 2 {
				cancel()
			}
			return &http.Response{StatusCode: code, Body: io.NopCloser(strings.NewReader(""))}, nil
		})}
		_, err := UrlTestContext(ctx, client, "http://fixture.invalid/", UrlTestStandard_RTT)
		cancel()
		last := status[len(status)-1]
		if hits != len(status) || (last >= 400 && err == nil) || (status[0] == 302 && err != nil) || (status[0] == 204 && last == 204 && !errors.Is(err, context.Canceled)) {
			t.Fatalf("status=%v hits=%d err=%v", status, hits, err)
		}
	}
}
