//go:build with_conntrack

package conntrack

import (
	"net"
	"testing"
	"time"
)

// Closing one upstream can release another tracked handle synchronously.
// Exercise it with memory pipes only, including a connection admitted during drain.
type callbackConn struct {
	net.Conn
	onClose func()
}

func (c callbackConn) Close() error { c.onClose(); return c.Conn.Close() }

func TestResetAllowsCloseReentryAndNewAdmission(t *testing.T) {
	a, peer := net.Pipe()
	defer peer.Close()
	b, peer2 := net.Pipe()
	defer peer2.Close()
	next, peer3 := net.Pipe()
	defer peer3.Close()
	var second, admitted net.Conn
	first, err := NewConn(callbackConn{a, func() {
		_ = second.Close()
		admitted, _ = NewConn(next)
	}})
	if err != nil {
		t.Fatal(err)
	}
	_ = first
	second, err = NewConn(b)
	if err != nil {
		t.Fatal(err)
	}
	done := make(chan struct{})
	go func() { Close(); close(done) }()
	select {
	case <-done:
	case <-time.After(2 * time.Second):
		t.Fatal("reset blocked in upstream close")
	}
	if Count() != 1 {
		t.Fatalf("expected newly admitted socket to survive reset: count=%d", Count())
	}
	_ = admitted.Close()
}
