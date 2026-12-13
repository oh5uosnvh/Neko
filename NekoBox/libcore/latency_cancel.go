package libcore

import (
	"context"
	"time"
)

// LatencyCancellation is a one-shot cancellation handle shared with Android.
// Cancel also works if called before the native probe starts.
type LatencyCancellation struct {
	ctx    context.Context
	cancel context.CancelCauseFunc
}

func NewLatencyCancellation() *LatencyCancellation {
	ctx, cancel := context.WithCancelCause(context.Background())
	return &LatencyCancellation{ctx: ctx, cancel: cancel}
}

func (c *LatencyCancellation) Cancel() {
	if c != nil && c.cancel != nil {
		c.cancel(context.Canceled)
	}
}

// CancelForTimeout preserves the Android deadline when its timer fires first.
func (c *LatencyCancellation) CancelForTimeout() {
	if c != nil && c.cancel != nil {
		c.cancel(context.DeadlineExceeded)
	}
}

func (c *LatencyCancellation) withTimeout(timeout time.Duration) (context.Context, context.CancelFunc) {
	if c == nil || c.ctx == nil {
		return context.WithTimeout(context.Background(), timeout)
	}
	return context.WithTimeout(c.ctx, timeout)
}
