package dnspolicy

import (
	"context"
	"testing"
	"time"

	"github.com/miekg/dns"
)

func TestAsyncHostsAndCancellationCompleteExactlyOnce(t *testing.T) {
	f := newTransportFixture(t, Options{Fallback: []string{"fallback"}, Hosts: map[string][]string{"node.test": {"192.0.2.1", "192.0.2.2"}}}, nil)
	for _, canceled := range []bool{false, true} {
		ctx, cancel := context.WithCancel(context.Background())
		if canceled {
			cancel()
		}
		replies := make(chan error, 2)
		f.ExchangeAsync(ctx, testQuery("node.test", dns.TypeA), func(reply *dns.Msg, err error) {
			if !canceled && err == nil && len(reply.Answer) != 2 {
				t.Error("lost multi-address hosts RRset")
			}
			replies <- err
		})
		select {
		case err := <-replies:
			if canceled && err != context.Canceled {
				t.Errorf("canceled query returned %v", err)
			}
			if !canceled && err != nil {
				t.Fatal(err)
			}
		case <-time.After(time.Second):
			t.Fatal("missing completion")
		}
		select {
		case <-replies:
			t.Fatal("duplicate completion")
		default:
		}
		cancel()
	}
}

func TestAsyncNilQuestionReturnsError(t *testing.T) {
	f := newTransportFixture(t, Options{Fallback: []string{"fallback"}}, nil)
	completed := make(chan error, 1)
	f.ExchangeAsync(context.Background(), nil, func(_ *dns.Msg, err error) { completed <- err })
	select {
	case err := <-completed:
		if err == nil {
			t.Fatal("accepted nil query")
		}
	case <-time.After(time.Second):
		t.Fatal("missing completion")
	}
}
