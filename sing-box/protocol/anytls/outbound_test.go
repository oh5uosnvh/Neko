package anytls

import (
	"context"
	"errors"
	"io"
	"net"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
	M "github.com/sagernet/sing/common/metadata"
)

func newResetTestOutbound(t *testing.T) *Outbound {
	t.Helper()
	ob, err := NewOutbound(context.Background(), nil, log.NewNOPFactory().Logger(), "fixture", option.AnyTLSOutboundOptions{
		ServerOptions: option.ServerOptions{Server: "127.0.0.1", ServerPort: 443},
		Password:      "fixture", MinIdleSession: 2,
		OutboundTLSOptionsContainer: option.OutboundTLSOptionsContainer{TLS: &option.OutboundTLSOptions{Enabled: true, Insecure: true}},
	})
	if err != nil {
		t.Fatal(err)
	}
	h := ob.(*Outbound)
	t.Cleanup(func() { h.Close() })
	return h
}

func awaitResetTest(t *testing.T, done <-chan struct{}) {
	t.Helper()
	select {
	case <-done:
	case <-time.After(3 * time.Second):
		t.Fatal("operation blocked behind an in-flight dial")
	}
}

func resetTestCall(h *Outbound, method int) error {
	dst := M.ParseSocksaddr("fixture.invalid:80")
	if method == 2 {
		conn, err := h.ListenPacket(context.Background(), dst)
		if conn != nil {
			conn.Close()
		}
		return err
	}
	network := "tcp"
	if method == 1 {
		network = "udp"
	}
	conn, err := h.DialContext(context.Background(), network, dst)
	if conn != nil {
		conn.Close()
	}
	return err
}

// Exercise every public dialing path. Neither reset nor Close may acquire a
// lock held over DialOut, even when a dialer ignores cancellation until released.
func TestInterfaceUpdatedAndCloseDoNotWaitForDial(t *testing.T) {
	for _, closeOutbound := range []bool{false, true} {
		name := "reset"
		if closeOutbound {
			name = "close"
		}
		t.Run(name, func(t *testing.T) {
			h := newResetTestOutbound(t)
			entered := make(chan context.Context, 3)
			release := make(chan struct{})
			var releaseOnce sync.Once
			defer releaseOnce.Do(func() { close(release) })
			var calls atomic.Int32
			dialErr := errors.New("fresh dial reached")
			h.clientConfig.DialOut = func(ctx context.Context) (net.Conn, error) {
				if calls.Add(1) <= 3 {
					entered <- ctx
					<-release
				}
				return nil, dialErr
			}
			h.InterfaceUpdated()
			old := h.client
			results := make(chan error, 3)
			for method := 0; method < 3; method++ {
				go func(method int) { results <- resetTestCall(h, method) }(method)
			}
			contexts := make([]context.Context, 0, 3)
			for i := 0; i < 3; i++ {
				select {
				case ctx := <-entered:
					contexts = append(contexts, ctx)
				case <-time.After(3 * time.Second):
					t.Fatal("dial did not enter transport")
				}
			}
			done := make(chan struct{})
			go func() {
				if closeOutbound {
					h.Close()
				} else {
					h.InterfaceUpdated()
				}
				close(done)
			}()
			awaitResetTest(t, done)
			for _, ctx := range contexts {
				awaitResetTest(t, ctx.Done())
			}
			if !closeOutbound && h.client == old {
				t.Fatal("reset retained the old session client")
			}
			for method := 0; method < 3; method++ {
				err := resetTestCall(h, method)
				want := dialErr
				if closeOutbound {
					want = net.ErrClosed
				}
				if !errors.Is(err, want) {
					t.Fatalf("fresh method %d: %v, want %v", method, err, want)
				}
			}
			releaseOnce.Do(func() { close(release) })
			for i := 0; i < 3; i++ {
				select {
				case err := <-results:
					if !errors.Is(err, net.ErrClosed) {
						t.Fatalf("retired dial returned %v", err)
					}
				case <-time.After(3 * time.Second):
					t.Fatal("retired dial did not finish")
				}
			}
		})
	}
}

// A transport can finish successfully after cancellation and after Client.Close
// has taken its session snapshot. Such late sessions must not escape or leak.
func TestRetiredClientClosesLateSession(t *testing.T) {
	for _, closeOutbound := range []bool{false, true} {
		t.Run(map[bool]string{false: "reset", true: "close"}[closeOutbound], func(t *testing.T) {
			h := newResetTestOutbound(t)
			entered, release := make(chan struct{}), make(chan struct{})
			var once sync.Once
			defer once.Do(func() { close(release) })
			conn := &lateTestConn{closed: make(chan struct{})}
			h.clientConfig.DialOut = func(context.Context) (net.Conn, error) {
				close(entered)
				<-release
				return conn, nil
			}
			h.InterfaceUpdated()
			done := make(chan struct{})
			var result error
			go func() { result = resetTestCall(h, 0); close(done) }()
			awaitResetTest(t, entered)
			if closeOutbound {
				h.Close()
			} else {
				h.InterfaceUpdated()
			}
			once.Do(func() { close(release) })
			awaitResetTest(t, done)
			if !errors.Is(result, net.ErrClosed) {
				t.Fatalf("late dial returned %v", result)
			}
			awaitResetTest(t, conn.closed)
		})
	}
}

func TestConcurrentInterfaceUpdatedDialAndClose(t *testing.T) {
	h := newResetTestOutbound(t)
	h.clientConfig.DialOut = func(context.Context) (net.Conn, error) { return nil, io.EOF }
	h.InterfaceUpdated()
	var workers sync.WaitGroup
	start := make(chan struct{})
	firstRound := make(chan struct{}, 8)
	continueRound := make(chan struct{})
	for worker := 0; worker < 8; worker++ {
		workers.Add(1)
		go func(worker int) {
			defer workers.Done()
			<-start
			for i := 0; i < 30; i++ {
				if worker%2 == 0 {
					h.InterfaceUpdated()
				} else {
					resetTestCall(h, i%3)
				}
				if i == 0 {
					firstRound <- struct{}{}
					<-continueRound
				}
			}
		}(worker)
	}
	close(start)
	for worker := 0; worker < 8; worker++ {
		<-firstRound
	}
	close(continueRound)
	if err := h.Close(); err != nil {
		t.Fatal(err)
	}
	done := make(chan struct{})
	go func() { workers.Wait(); close(done) }()
	awaitResetTest(t, done)
	for i := 0; i < 3; i++ {
		h.InterfaceUpdated()
		if err := resetTestCall(h, i); !errors.Is(err, net.ErrClosed) {
			t.Fatalf("closed outbound resurrected: %v", err)
		}
	}
	if h.client != nil {
		t.Fatal("closed outbound still owns a client")
	}
}

type lateTestConn struct {
	closed chan struct{}
	once   sync.Once
}

func (c *lateTestConn) Read([]byte) (int, error)         { <-c.closed; return 0, io.EOF }
func (c *lateTestConn) Write(p []byte) (int, error)      { return len(p), nil }
func (c *lateTestConn) Close() error                     { c.once.Do(func() { close(c.closed) }); return nil }
func (c *lateTestConn) LocalAddr() net.Addr              { return &net.TCPAddr{} }
func (c *lateTestConn) RemoteAddr() net.Addr             { return &net.TCPAddr{} }
func (c *lateTestConn) SetDeadline(time.Time) error      { return nil }
func (c *lateTestConn) SetReadDeadline(time.Time) error  { return nil }
func (c *lateTestConn) SetWriteDeadline(time.Time) error { return nil }
