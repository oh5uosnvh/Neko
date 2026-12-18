// libbox/dns.go

package libcore

import (
	"context"
	"syscall"

	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/constant"
	"github.com/sagernet/sing-box/dns"
	"github.com/sagernet/sing-box/option"
	E "github.com/sagernet/sing/common/exceptions"

	mDNS "github.com/miekg/dns"
)

var rawQueryFunc func(ctx context.Context, networkHandle int64, request []byte) ([]byte, error)

type LocalDNSTransport interface {
	Raw() bool
	NetworkHandle() int64
	Lookup(ctx *ExchangeContext, network string, domain string) error
	Exchange(ctx *ExchangeContext, message []byte) error
}

var gLocalDNSTransport *platformLocalDNSTransport = nil

type platformLocalDNSTransport struct {
	dns.TransportAdapter
	iif LocalDNSTransport
	raw bool
}

func newPlatformTransport(iif LocalDNSTransport, tag string, options option.LocalDNSServerOptions) *platformLocalDNSTransport {
	return &platformLocalDNSTransport{
		TransportAdapter: dns.NewTransportAdapterWithLocalOptions(constant.DNSTypeLocal, tag, options),
		iif:              iif,
		raw:              iif.Raw(),
	}
}

var _ adapter.DNSTransport = (*platformLocalDNSTransport)(nil)

func (p *platformLocalDNSTransport) Start(stage adapter.StartStage, scope *adapter.Scope) error {
	return nil
}

func (p *platformLocalDNSTransport) Close() error {
	return nil
}

func (p *platformLocalDNSTransport) Exchange(ctx context.Context, message *mDNS.Msg) (*mDNS.Msg, error) {
	if err := ctx.Err(); err != nil {
		return nil, err
	}
	if message == nil || len(message.Question) == 0 {
		return nil, E.New("empty DNS question")
	}
	if p.raw {
		// Raw - Android 10 及以上才有
		networkHandle := p.iif.NetworkHandle()
		if isBgProcess && networkHandle == 0 && hasActiveMainInstance() {
			// WHY: Passing 0 (NETWORK_UNSPECIFIED) to android_res_nsend while VPN/core
			// is active binds the query to Android's default network (tun0), causing
			// recursive DNS loops or leaks when physical network tracking is momentarily 0.
			return nil, syscall.ENETUNREACH
		}
		messageBytes, err := message.Pack()
		if err != nil {
			return nil, err
		}
		if rawQueryFunc == nil {
			// Android API 29+ also exposes DnsResolver.rawQuery through gomobile.
			c := newExchangeContext(ctx)
			go func() {
				if err := p.iif.Exchange(c, messageBytes); err != nil {
					c.finish(err, nil, nil)
				}
			}()
			select {
			case <-c.doneCh:
			case <-ctx.Done():
				c.cancel()
				<-c.doneCh
			}
			if c.err != nil {
				return nil, c.err
			}
			return c.message.Copy(), nil
		}
		msg, err := rawQueryFunc(ctx, networkHandle, messageBytes)
		if err != nil {
			return nil, err
		}
		responseMessage := new(mDNS.Msg)
		err = responseMessage.Unpack(msg)
		if err != nil {
			return nil, err
		}
		return responseMessage, nil
	} else {
		// Lookup - Android 10 以下
		question := message.Question[0]
		var network string
		switch question.Qtype {
		case mDNS.TypeA:
			network = "ip4"
		case mDNS.TypeAAAA:
			network = "ip6"
		default:
			return nil, E.New("only IP queries are supported by current version of Android")
		}

		response := newExchangeContext(ctx)
		go func() {
			if err := p.iif.Lookup(response, network, question.Name); err != nil {
				response.finish(err, nil, nil)
			}
		}()
		select {
		case <-response.doneCh:
		case <-ctx.Done():
			response.cancel()
			<-response.doneCh
		}
		if response.err != nil {
			return nil, response.err
		}
		return dns.FixedResponse(message.Id, question, response.addresses, constant.DefaultDNSTTL), nil
	}
}

func (p *platformLocalDNSTransport) Reset() {}

func (p *platformLocalDNSTransport) ExchangeAsync(ctx context.Context, message *mDNS.Msg, callback func(*mDNS.Msg, error)) {
	if message != nil {
		message = message.Copy()
	}
	go func() {
		response, err := p.Exchange(ctx, message)
		callback(response, err)
	}()
}
