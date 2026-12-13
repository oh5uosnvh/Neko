package speedtest

import (
	"context"
	"errors"
	"io"
	"net"
	"net/http"
	"strings"
	"testing"
	"time"
)

func TestURLTestSharesCallerBudget(t *testing.T) {
	ctx, cancel := context.WithTimeout(context.Background(), time.Second)
	defer cancel()
	deadline, _ := ctx.Deadline()
	samples := 0
	client := &http.Client{Transport: fixtureTransport(func(req *http.Request) (*http.Response, error) {
		samples++
		got, ok := req.Context().Deadline()
		if !ok || !got.Equal(deadline) || req.Context().Value("nb4a_no_concurrent_dial") != true {
			t.Fatal("sample lost probe deadline or dial policy")
		}
		if samples == 2 {
			cancel()
			return nil, req.Context().Err()
		}
		return &http.Response{StatusCode: 204, Body: io.NopCloser(strings.NewReader(""))}, nil
	})}
	_, err := UrlTestContext(ctx, client, "http://probe.invalid/", UrlTestStandard_RTT)
	if samples != 2 || !errors.Is(err, context.Canceled) {
		t.Fatalf("samples=%d err=%v", samples, err)
	}
}

func TestTcpPingLoopback(t *testing.T) {
	ln, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	if ms, err := TcpPing(ln.Addr().String(), 1000); err != nil || ms < 0 {
		t.Fatalf("ms=%d err=%v", ms, err)
	}
}
