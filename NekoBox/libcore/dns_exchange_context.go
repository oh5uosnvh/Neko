package libcore

import (
	"context"
	mDNS "github.com/miekg/dns"
	"github.com/sagernet/sing-box/dns"
	E "github.com/sagernet/sing/common/exceptions"
	"net/netip"
	"strings"
	"sync"
	"syscall"
)

type Func interface {
	Invoke() error
}

type ExchangeContext struct {
	context context.Context
	doneCh  chan struct{}

	once      sync.Once
	message   mDNS.Msg
	addresses []netip.Addr
	err       error
}

func newExchangeContext(ctx context.Context) *ExchangeContext {
	return &ExchangeContext{context: ctx, doneCh: make(chan struct{})}
}

func (c *ExchangeContext) finish(err error, addresses []netip.Addr, message *mDNS.Msg) {
	c.once.Do(func() {
		if c.context.Err() != nil {
			err, addresses, message = c.context.Err(), nil, nil
		}
		c.err = err
		c.addresses = append([]netip.Addr(nil), addresses...)
		if message != nil {
			c.message = *message.Copy()
		}
		close(c.doneCh)
	})
}

func (c *ExchangeContext) cancel() {
	err := context.Canceled
	if c.context != nil && c.context.Err() != nil {
		err = c.context.Err()
	}
	c.finish(err, nil, nil)
}

func (c *ExchangeContext) OnCancel(callback Func) {
	if callback == nil || c.context == nil {
		return
	}
	go func() {
		select {
		case <-c.context.Done():
			c.cancel()
		case <-c.doneCh:
		}
		<-c.doneCh
		if c.err == context.Canceled || c.err == context.DeadlineExceeded {
			_ = callback.Invoke()
		}
	}()
}

func (c *ExchangeContext) Success(result string) {
	addresses := make([]netip.Addr, 0)
	for _, item := range strings.Split(result, "\n") {
		if strings.TrimSpace(item) == "" {
			continue
		}
		addr, err := netip.ParseAddr(strings.TrimSpace(item))
		if err != nil {
			c.finish(E.Cause(err, "parse DNS address"), nil, nil)
			return
		}
		addresses = append(addresses, addr)
	}
	c.finish(nil, addresses, nil)
}

func (c *ExchangeContext) RawSuccess(result []byte) {
	message := new(mDNS.Msg)
	if err := message.Unpack(append([]byte(nil), result...)); err != nil {
		c.finish(E.Cause(err, "parse response"), nil, nil)
		return
	}
	c.finish(nil, nil, message)
}

func (c *ExchangeContext) ErrorCode(code int32) {
	c.finish(dns.RcodeError(code), nil, nil)
}

func (c *ExchangeContext) ErrnoCode(code int32) {
	c.finish(syscall.Errno(code), nil, nil)
}
