package oppa

import (
	"context"
	"net"
	"sync"
	"time"
)

// Maintain a bounded pool of authenticated TLS connections, not application
// sessions: the Oppa command and destination are only sent after checkout.
// A single refill worker avoids connection bursts after a network change.
type warmPool struct {
	ctx     context.Context
	cancel  context.CancelFunc
	dial    func(context.Context) (net.Conn, error)
	slots   chan warmConn
	wake    chan struct{}
	mu      sync.Mutex
	started bool
	closed  bool
	wg      sync.WaitGroup
}
type warmConn struct {
	net.Conn
	at time.Time
}

func newWarmPool(ctx context.Context, n int, dial func(context.Context) (net.Conn, error)) *warmPool {
	life, cancel := context.WithCancel(ctx)
	return &warmPool{ctx: life, cancel: cancel, dial: dial, slots: make(chan warmConn, n), wake: make(chan struct{}, 1)}
}
func (p *warmPool) fill() {
	defer p.wg.Done()
	for {
		select {
		case <-p.ctx.Done():
			return
		case <-p.wake:
		}
		for len(p.slots) < cap(p.slots) {
			ctx, cancel := context.WithTimeout(p.ctx, 10*time.Second)
			c, e := p.dial(ctx)
			cancel()
			if e != nil {
				break
			}
			select {
			case p.slots <- warmConn{c, time.Now()}:
			case <-p.ctx.Done():
				c.Close()
				return
			}
		}
	}
}
func (p *warmPool) take(ctx context.Context) (net.Conn, error) {
	if err := ctx.Err(); err != nil {
		return nil, err
	}
	p.mu.Lock()
	if p.closed || p.ctx.Err() != nil {
		p.mu.Unlock()
		return nil, net.ErrClosed
	}
	if !p.started && cap(p.slots) > 0 {
		p.wg.Add(1)
		p.started = true
		go p.fill()
	}
	p.mu.Unlock()
	if cap(p.slots) > 0 {
		defer func() {
			select {
			case p.wake <- struct{}{}:
			default:
			}
		}()
		for {
			select {
			case c := <-p.slots:
				if time.Since(c.at) < time.Minute {
					return c.Conn, nil
				}
				c.Close()
			default:
				goto fresh
			}
		}
	}
fresh:
	dctx, cancel := context.WithCancel(ctx)
	stop := context.AfterFunc(p.ctx, cancel)
	defer stop()
	defer cancel()
	return p.dial(dctx)
}
func (p *warmPool) close() {
	p.mu.Lock()
	p.closed = true
	p.cancel()
	p.mu.Unlock()
	p.wg.Wait()
	for {
		select {
		case c := <-p.slots:
			c.Close()
		default:
			return
		}
	}
}
