package fastup

import (
	"context"
	"io"
	"net"
	"strconv"
	"testing"
	"time"

	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
	M "github.com/sagernet/sing/common/metadata"
)

func TestTrojanFastupMarkerWire(t *testing.T) {
	for _, mpw := range []string{"fixture-magic", ""} {
		t.Run("mpw="+mpw, func(t *testing.T) { testTrojanWire(t, "fixture-user#FASTUP", mpw, true) })
	}
}

func TestOrdinaryTrojanIgnoresMpwWithoutMarker(t *testing.T) {
	for _, mpw := range []string{"fixture-magic", ""} {
		t.Run("mpw="+mpw, func(t *testing.T) { testTrojanWire(t, "fixture-user", mpw, false) })
	}
}

func testTrojanWire(t *testing.T, password, mpw string, modified bool) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	_, p, _ := net.SplitHostPort(ln.Addr().String())
	port, _ := strconv.Atoi(p)
	opts := option.TrojanOutboundOptions{ServerOptions: option.ServerOptions{Server: "127.0.0.1", ServerPort: uint16(port)}, Password: password, Mpw: mpw}
	ob, err := newOutbound(context.Background(), nil, log.NewNOPFactory().Logger(), "fixture", opts)
	if err != nil {
		t.Fatal(err)
	}
	scope := adapter.NewScope(context.Background(), log.NewNOPFactory().Logger())
	defer func() {
		if err := scope.Close(); err != nil {
			t.Error(err)
		}
	}()
	for _, stage := range adapter.ListStartStages {
		if err := scope.Start("fixture", ob.(adapter.Lifecycle), stage); err != nil {
			t.Fatal(err)
		}
	}
	got := make(chan []byte, 1)
	go func() {
		c, err := ln.Accept()
		if err != nil {
			got <- nil
			return
		}
		defer c.Close()
		c.SetDeadline(time.Now().Add(3 * time.Second))
		p := make([]byte, 58)
		if _, err = io.ReadFull(c, p); err != nil {
			got <- nil
			return
		}
		got <- p
	}()
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	// FastUP starts a multiplex session; inspect the enclosing Trojan handshake.
	dialDone := make(chan struct{})
	go func() {
		defer close(dialDone)
		c, err := ob.DialContext(ctx, "tcp", M.ParseSocksaddr("fixture.invalid:80"))
		if err == nil {
			if !modified {
				c.Write([]byte("fixture"))
			}
			c.Close()
		}
	}()
	// Golden wire headers for the four fixture cases, captured at the baseline.
	expected := "d8cb7dd2c1c75d5e15a2c19a062a676bd4976affbd2bb2ea49c88e85\r\n"
	if modified && mpw != "" {
		expected = "57abf5d257928cf3e450765d851cd753da51d80c25e4f8e3f23a4bfb\r\n"
	}
	if string(<-got) != expected {
		t.Fatal("FastUP marker or password derivation mismatch")
	}
	cancel()
	<-dialDone
	if opts.Multiplex != nil {
		t.Fatal("modified caller options")
	}
}
