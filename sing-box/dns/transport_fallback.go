package dns

import (
	"context"
	"errors"
	"slices"
	"sync/atomic"
	"time"

	"github.com/sagernet/sing-box/adapter"
	C "github.com/sagernet/sing-box/constant"
	"github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
	E "github.com/sagernet/sing/common/exceptions"
	"github.com/sagernet/sing/service"

	mDNS "github.com/miekg/dns"
)

const (
	fallbackAttemptTimeout = 1800 * time.Millisecond
	fallbackMinimumAttempt = 250 * time.Millisecond
)

type fallbackTransport struct {
	TransportAdapter
	manager adapter.DNSTransportManager
	members atomic.Pointer[[]adapter.DNSTransport]
}

func newFallbackTransport(ctx context.Context, _ log.ContextLogger, tag string, options option.FallbackDNSServerOptions) (adapter.DNSTransport, error) {
	if len(options.Servers) < 2 {
		return nil, E.New("fallback DNS requires at least two servers")
	}
	seen := map[string]bool{tag: true, "": true}
	for _, server := range options.Servers {
		if seen[server] {
			return nil, E.New("empty, duplicate or self-referencing fallback DNS server")
		}
		seen[server] = true
	}
	manager := service.FromContext[adapter.DNSTransportManager](ctx)
	if manager == nil {
		return nil, E.New("missing DNS transport manager")
	}
	t := &fallbackTransport{TransportAdapter: NewTransportAdapter(C.DNSTypeFallback, tag, slices.Clone(options.Servers)), manager: manager}
	// A running rev24 manager calls Start under its write lock on hot creation.
	// Bind here in that case; on normal startup allow forward references.
	if m, ok := manager.(*TransportManager); ok {
		m.access.RLock()
		started := m.started
		m.access.RUnlock()
		if started {
			if err := t.bind(); err != nil {
				return nil, err
			}
		}
	}
	return t, nil
}

func (t *fallbackTransport) Start(stage adapter.StartStage) error {
	if stage != adapter.StartStateStart || t.members.Load() != nil {
		return nil
	}
	return t.bind()
}

func (t *fallbackTransport) bind() error {
	members := make([]adapter.DNSTransport, 0, len(t.Dependencies()))
	for _, tag := range t.Dependencies() {
		member, found := t.manager.Transport(tag)
		if !found {
			return E.New("missing fallback DNS server: ", tag)
		}
		if member.Type() == C.DNSTypeFakeIP || member.Type() == C.DNSTypeFallback {
			return E.New("unsupported fallback DNS member: ", tag)
		}
		members = append(members, member)
	}
	t.members.Store(&members)
	return nil
}

func (t *fallbackTransport) Close() error {
	// Member connections belong to the manager.
	t.members.Store(nil)
	return nil
}

func fallbackAttemptContext(ctx context.Context, left int) (context.Context, context.CancelFunc) {
	if left == 1 {
		return context.WithCancel(ctx) // Final member inherits the entire remaining deadline, if any.
	}
	budget := fallbackAttemptTimeout
	if deadline, ok := ctx.Deadline(); ok {
		remaining := time.Until(deadline)
		share := remaining / time.Duration(left)
		if remaining >= fallbackMinimumAttempt {
			share = max(share, fallbackMinimumAttempt)
		}
		budget = min(budget, share)
	}
	return context.WithTimeout(ctx, budget)
}

func (t *fallbackTransport) Exchange(ctx context.Context, message *mDNS.Msg) (*mDNS.Msg, error) {
	members := t.members.Load()
	if members == nil {
		return nil, E.New("fallback DNS is not started")
	}
	var response *mDNS.Msg
	var err error
	for index, member := range *members {
		if ctx.Err() != nil {
			return nil, ctx.Err()
		}
		attempt, cancel := fallbackAttemptContext(adapter.OverrideContext(ctx), len(*members)-index)
		response, err = exchangeFallbackMember(attempt, member, message.Copy())
		attemptErr := attempt.Err()
		cancel()
		if ctx.Err() != nil {
			return nil, ctx.Err()
		}
		if attemptErr != nil {
			response, err = nil, attemptErr
			continue
		}
		var rcode RcodeError
		if errors.As(err, &rcode) {
			response, err = FixedResponseStatus(message, int(rcode)), nil
		}
		if err != nil || response == nil {
			// Transport errors can contain credential-bearing endpoint URLs.
			response, err = nil, E.New("fallback DNS exchange failed at server ", member.Tag())
			continue
		}
		if response.Rcode == mDNS.RcodeSuccess || response.Rcode == mDNS.RcodeNameError {
			return response, nil
		}
	}
	return response, err
}

func exchangeFallbackMember(ctx context.Context, member adapter.DNSTransport, message *mDNS.Msg) (*mDNS.Msg, error) {
	type result struct {
		response *mDNS.Msg
		err      error
	}
	// Some synchronous transports can block past cancellation. A late result
	// must neither delay the next attempt nor block its sender.
	results := make(chan result, 1)
	go func() {
		if ctx.Err() == nil {
			response, err := member.Exchange(ctx, message)
			results <- result{response, err}
		}
	}()
	select {
	case <-ctx.Done():
		return nil, ctx.Err()
	case r := <-results:
		return r.response, r.err
	}
}
