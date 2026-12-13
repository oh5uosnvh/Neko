package urltest

import (
	"context"
	"net"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	M "github.com/sagernet/sing/common/metadata"
)

type delayedDialer struct {
	address string
	delay   time.Duration
}

func (d delayedDialer) DialContext(ctx context.Context, _ string, _ M.Socksaddr) (net.Conn, error) {
	select {
	case <-time.After(d.delay):
	case <-ctx.Done():
		return nil, ctx.Err()
	}
	return (&net.Dialer{}).DialContext(ctx, "tcp", d.address)
}

func (delayedDialer) ListenPacket(context.Context, M.Socksaddr) (net.PacketConn, error) {
	return nil, net.ErrClosed
}

func TestURLTestExcludesConnectionSetupFromRTT(t *testing.T) {
	const responseDelay = 35 * time.Millisecond
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		time.Sleep(responseDelay)
		w.WriteHeader(http.StatusNoContent)
	}))
	defer server.Close()

	started := time.Now()
	got, err := URLTest(context.Background(), server.URL, delayedDialer{
		address: server.Listener.Addr().String(),
		delay:   100 * time.Millisecond,
	})
	if err != nil {
		t.Fatal(err)
	}
	if got < 25 || got >= 75 {
		t.Fatalf("RTT = %d ms, expected response time near %d ms and below dial-inclusive %d ms (total %s)",
			got, responseDelay.Milliseconds(), (100*time.Millisecond + responseDelay).Milliseconds(), time.Since(started))
	}
}
