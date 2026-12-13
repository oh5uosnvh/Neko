package libcore

import (
	"context"
	"errors"
	"net/netip"
	"testing"
	"time"

	mDNS "github.com/miekg/dns"
)

type cancelFunc struct{ called chan struct{} }

func (f cancelFunc) Invoke() error { f.called <- struct{}{}; return nil }

func TestExchangeContextCallbacksPublishOneTerminalResult(t *testing.T) {
	ctx := newExchangeContext(context.Background())
	ctx.Success("192.0.2.1\n2001:db8::1")
	ctx.ErrorCode(mDNS.RcodeNameError)
	<-ctx.doneCh
	if err := ctx.err; err != nil {
		t.Fatalf("late error overwrote success: %v", err)
	}
	want := []netip.Addr{netip.MustParseAddr("192.0.2.1"), netip.MustParseAddr("2001:db8::1")}
	got := ctx.addresses
	if len(got) != len(want) || got[0] != want[0] || got[1] != want[1] {
		t.Fatalf("addresses = %v, want %v", got, want)
	}
}

func TestExchangeContextCancelWinsWhenCompletionAndCancellationAreReady(t *testing.T) {
	parent, cancel := context.WithCancel(context.Background())
	ctx := newExchangeContext(parent)
	cancel()
	ctx.Success("192.0.2.1")
	if !errors.Is(ctx.err, context.Canceled) {
		t.Fatalf("result error = %v, want context.Canceled", ctx.err)
	}
	if len(ctx.addresses) != 0 {
		t.Fatal("canceled query published addresses")
	}
}

func TestExchangeContextRawMessageIsCopiedAndMalformedResultFails(t *testing.T) {
	query := new(mDNS.Msg).SetQuestion("example.test.", mDNS.TypeA)
	response := new(mDNS.Msg)
	response.SetReply(query)
	wire, err := response.Pack()
	if err != nil {
		t.Fatal(err)
	}
	ctx := newExchangeContext(context.Background())
	ctx.RawSuccess(wire)
	if err := ctx.err; err != nil {
		t.Fatalf("RawSuccess: %v", err)
	}
	clear(wire)
	if !ctx.message.Response || ctx.message.Question[0].Name != "example.test." {
		t.Fatal("raw result was not retained")
	}
	malformed := newExchangeContext(context.Background())
	malformed.RawSuccess([]byte{0x01})
	if malformed.err == nil {
		t.Fatal("malformed DNS wire response accepted")
	}
}

func TestExchangeContextCancellationNotifiesOnce(t *testing.T) {
	parent, cancel := context.WithCancel(context.Background())
	ctx := newExchangeContext(parent)
	called := make(chan struct{}, 1)
	ctx.OnCancel(cancelFunc{called: called})
	cancel()
	select {
	case <-called:
	case <-time.After(time.Second):
		t.Fatal("cancellation callback was not invoked")
	}
}
