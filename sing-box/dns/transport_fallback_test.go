package dns

import (
	"context"
	"errors"
	"fmt"
	"net/netip"
	"slices"
	"strings"
	"testing"
	"time"

	"github.com/sagernet/sing-box/adapter"
	C "github.com/sagernet/sing-box/constant"
	"github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing/service"

	mDNS "github.com/miekg/dns"
)

type fallbackFixture struct {
	TransportAdapter
	run func(context.Context, *mDNS.Msg) (*mDNS.Msg, error)
}

func (*fallbackFixture) Start(adapter.StartStage) error { return nil }
func (*fallbackFixture) Close() error                   { return nil }
func (f *fallbackFixture) Exchange(ctx context.Context, m *mDNS.Msg) (*mDNS.Msg, error) {
	return f.run(ctx, m)
}

func fallbackGroup(t *testing.T, members ...*fallbackFixture) (adapter.DNSTransport, *TransportManager, context.Context) {
	t.Helper()
	r := NewTransportRegistry()
	logger := log.NewNOPFactory().Logger()
	manager := NewTransportManager(logger, r, nil, "default")
	ctx := service.ContextWith[adapter.DNSTransportManager](t.Context(), manager)
	ctx = service.ContextWith[option.DNSTransportOptionsRegistry](ctx, r)
	var opts option.DNSServerOptions
	if err := opts.UnmarshalJSONContext(ctx, []byte(`{"type":"fallback","tag":"group","servers":["first","second"]}`)); err != nil {
		t.Fatal(err)
	}
	if err := manager.Create(ctx, logger, opts.Tag, opts.Type, opts.Options); err != nil {
		t.Fatal(err)
	}
	// Forward references and reverse insertion order must not change query order.
	for _, tag := range []string{"default", "other-group"} {
		members = append(members, &fallbackFixture{TransportAdapter: NewTransportAdapter("fixture", tag, nil), run: func(context.Context, *mDNS.Msg) (*mDNS.Msg, error) {
			t.Errorf("unexpected query to %s", tag)
			return nil, errors.New("unrelated server")
		}})
	}
	for _, m := range slices.Backward(members) {
		RegisterTransport(r, "fixture", func(context.Context, log.ContextLogger, string, struct{}) (adapter.DNSTransport, error) {
			return m, nil
		})
		if err := manager.Create(ctx, logger, m.Tag(), "fixture", nil); err != nil {
			t.Fatal(err)
		}
	}
	for _, stage := range adapter.ListStartStages {
		if err := manager.Start(stage); err != nil {
			t.Fatal(err)
		}
	}
	t.Cleanup(func() {
		if err := manager.Close(); err != nil {
			t.Error(err)
		}
	})
	agg, _ := manager.Transport("group")
	return agg, manager, ctx
}

func TestFallbackAnswersAndOrder(t *testing.T) {
	q := new(mDNS.Msg).SetQuestion("entry.example.", mDNS.TypeA)
	address := netip.MustParseAddr("192.0.2.123")
	for _, tc := range []struct {
		name  string
		code  int
		err   error
		retry bool
	}{
		{"positive", 0, nil, false}, {"NODATA", 0, nil, false}, {"NXDOMAIN", 3, nil, false}, {"wrapped NXDOMAIN", 3, fmt.Errorf("platform: %w", RcodeNameError), false},
		{"SERVFAIL", 2, nil, true}, {"REFUSED", 5, nil, true}, {"platform SERVFAIL", 2, RcodeError(2), true}, {"network error", 0, errors.New("private URI"), true}, {"nil reply", 0, nil, true},
	} {
		t.Run(tc.name, func(t *testing.T) {
			meta := &adapter.InboundContext{Domain: "caller"}
			ctx := adapter.WithContext(t.Context(), meta)
			var calls []string
			first := &fallbackFixture{NewTransportAdapter("fixture", "first", nil), func(ctx context.Context, m *mDNS.Msg) (*mDNS.Msg, error) {
				calls = append(calls, "first")
				adapter.ContextFrom(ctx).Domain = "first"
				if tc.retry {
					m.Question[0].Name = "changed."
				}
				if tc.err != nil || tc.name == "nil reply" {
					return nil, tc.err
				}
				if tc.name == "positive" {
					return FixedResponse(m.Id, m.Question[0], []netip.Addr{address}, 60), nil
				}
				return FixedResponseStatus(m, tc.code), nil
			}}
			second := &fallbackFixture{NewTransportAdapter("fixture", "second", nil), func(ctx context.Context, m *mDNS.Msg) (*mDNS.Msg, error) {
				calls = append(calls, "second")
				if m.Question[0].Name != "entry.example." || adapter.ContextFrom(ctx).Domain != "caller" {
					t.Error("cross-member state leak")
				}
				return FixedResponse(m.Id, m.Question[0], []netip.Addr{address}, 60), nil
			}}
			agg, _, _ := fallbackGroup(t, first, second)
			got, err := agg.Exchange(ctx, q)
			if err != nil || got == nil {
				t.Fatalf("response %v, error %v", got, err)
			}
			wantCalls := []string{"first"}
			wantCode := tc.code
			if tc.retry {
				wantCalls = append(wantCalls, "second")
				wantCode = 0
			}
			if !slices.Equal(calls, wantCalls) || got.Rcode != wantCode || q.Question[0].Name != "entry.example." || meta.Domain != "caller" {
				t.Fatalf("order=%v code=%v metadata=%v", calls, got.Rcode, meta.Domain)
			}
			var want []netip.Addr
			if tc.name == "positive" || tc.retry {
				want = []netip.Addr{address}
			}
			if !slices.Equal(MessageToAddresses(got), want) {
				t.Fatalf("wrong answers: %v", got.Answer)
			}
		})
	}
}

func TestFallbackBudget(t *testing.T) {
	for _, tc := range []struct {
		parent time.Duration
		left   int
		want   time.Duration
	}{
		{0, 2, 1800 * time.Millisecond}, {0, 1, 0}, {8 * time.Second, 2, 1800 * time.Millisecond}, {8 * time.Second, 1, 8 * time.Second},
		{900 * time.Millisecond, 3, 300 * time.Millisecond}, {600 * time.Millisecond, 4, 250 * time.Millisecond}, {160 * time.Millisecond, 2, 80 * time.Millisecond},
	} {
		t.Run(fmt.Sprintf("%s/%d", tc.parent, tc.left), func(t *testing.T) {
			ctx := t.Context()
			if tc.parent != 0 {
				var cancel context.CancelFunc
				ctx, cancel = context.WithTimeout(ctx, tc.parent)
				defer cancel()
			}
			start := time.Now()
			attempt, cancel := fallbackAttemptContext(ctx, tc.left)
			defer cancel()
			end, ok := attempt.Deadline()
			if ok != (tc.want != 0) {
				t.Fatal("unexpected deadline presence")
			}
			if ok {
				d := end.Sub(start)
				if d > tc.want+time.Millisecond || d < tc.want-30*time.Millisecond {
					t.Fatalf("got %s want %s", d, tc.want)
				}
				if parent, ok := ctx.Deadline(); ok && end.After(parent) {
					t.Fatal("extended caller deadline")
				}
			}
		})
	}
}

func TestFallbackStalledMemberAndCancel(t *testing.T) {
	for _, mode := range []string{"timeout", "cancel during query", "cancel before query"} {
		t.Run(mode, func(t *testing.T) {
			entered, release := make(chan struct{}), make(chan struct{})
			defer close(release)
			backup := make(chan struct{}, 1)
			first := &fallbackFixture{NewTransportAdapter("fixture", "first", nil), func(ctx context.Context, m *mDNS.Msg) (*mDNS.Msg, error) {
				close(entered)
				<-release
				return FixedResponseStatus(m, mDNS.RcodeNameError), nil
			}}
			second := &fallbackFixture{NewTransportAdapter("fixture", "second", nil), func(ctx context.Context, m *mDNS.Msg) (*mDNS.Msg, error) {
				backup <- struct{}{}
				return FixedResponseStatus(m, 0), nil
			}}
			agg, _, _ := fallbackGroup(t, first, second)
			ctx, cancel := context.WithTimeout(t.Context(), time.Second)
			defer cancel()
			if mode == "cancel before query" {
				cancel()
			}
			type result struct {
				r   *mDNS.Msg
				err error
			}
			done := make(chan result, 1)
			go func() {
				r, err := agg.Exchange(ctx, new(mDNS.Msg).SetQuestion("entry.example.", mDNS.TypeA))
				done <- result{r, err}
			}()
			if mode == "cancel during query" {
				select {
				case <-entered:
					cancel()
				case <-time.After(2 * time.Second):
					t.Fatal("first not entered")
				}
			}
			select {
			case v := <-done:
				if mode == "timeout" {
					if v.err != nil || v.r == nil || v.r.Rcode != 0 || len(backup) != 1 {
						t.Fatalf("failed to use backup: %+v", v)
					}
				} else if !errors.Is(v.err, context.Canceled) || v.r != nil || len(backup) != 0 {
					t.Fatalf("cancellation lost: %+v", v)
				}
			case <-time.After(2 * time.Second):
				t.Fatal("blocked on canceled member")
			}
			if mode == "cancel before query" {
				select {
				case <-entered:
					t.Fatal("first ran after cancellation")
				default:
				}
			}
		})
	}
}

func TestFallbackExhaustionAndLifecycle(t *testing.T) {
	for _, last := range []string{"rcode", "error"} {
		t.Run(last, func(t *testing.T) {
			calls := 0
			first := &fallbackFixture{NewTransportAdapter("fixture", "first", nil), func(ctx context.Context, m *mDNS.Msg) (*mDNS.Msg, error) {
				calls++
				return nil, errors.New("private URI")
			}}
			second := &fallbackFixture{NewTransportAdapter("fixture", "second", nil), func(ctx context.Context, m *mDNS.Msg) (*mDNS.Msg, error) {
				calls++
				if last == "rcode" {
					return nil, RcodeRefused
				}
				return nil, errors.New("private URI")
			}}
			agg, manager, ctx := fallbackGroup(t, first, second)
			q := new(mDNS.Msg).SetQuestion("entry.example.", mDNS.TypeA)
			r, err := agg.Exchange(ctx, q)
			if calls != 2 {
				t.Fatalf("%d calls", calls)
			}
			if last == "rcode" {
				if err != nil || r == nil || r.Rcode != mDNS.RcodeRefused {
					t.Fatal("lost final RCODE")
				}
			} else if err == nil || r != nil || strings.Contains(err.Error(), "private URI") {
				t.Fatal("lost or unsanitized final error")
			}
			// Also exercise the running manager's lock-sensitive dynamic creation path.
			logger := log.NewNOPFactory().Logger()
			for _, tags := range [][]string{{"first"}, {"first", ""}, {"first", "first"}, {"dynamic", "first"}, {"first", "absent"}, {"first", "group"}} {
				if e := manager.Create(ctx, logger, "dynamic", C.DNSTypeFallback, &option.FallbackDNSServerOptions{Servers: tags}); e == nil {
					t.Fatalf("accepted invalid members %v", tags)
				}
			}
			if err = manager.Create(ctx, logger, "dynamic", C.DNSTypeFallback, &option.FallbackDNSServerOptions{Servers: []string{"second", "first"}}); err != nil {
				t.Fatal(err)
			}
			if err = agg.Close(); err != nil {
				t.Fatal(err)
			}
			if _, err = agg.Exchange(ctx, q); err == nil {
				t.Fatal("exchange after close")
			}
		})
	}
}
