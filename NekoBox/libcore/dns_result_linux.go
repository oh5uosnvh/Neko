package libcore

import (
	"context"
	"errors"
	"os"
	"time"

	"golang.org/x/sys/unix"
)

// readResolverResult owns a successful android_res_nsend FD. Poll only borrows
// it; exactly one of android_res_cancel and android_res_nresult consumes it.
func readResolverResult(ctx context.Context, fd int, result func(int, []byte) int, cancel func(int)) ([]byte, error) {
	if err := waitResolverReady(ctx, fd); err != nil {
		cancel(fd)
		return nil, err
	}
	response := make([]byte, 8192)
	n := result(fd, response) // NDK closes fd even on error; its number can already be reused.
	if n < 0 {
		return nil, unix.Errno(-n)
	}
	if n == 0 {
		return nil, os.ErrInvalid
	}
	return response[:n], nil
}

func waitResolverReady(ctx context.Context, fd int) error {
	deadline := time.Now().Add(5 * time.Second)
	if ctxDeadline, ok := ctx.Deadline(); ok && ctxDeadline.Before(deadline) {
		deadline = ctxDeadline
	}
	pfds := []unix.PollFd{{Fd: int32(fd), Events: unix.POLLIN | unix.POLLERR}}
	for {
		if err := ctx.Err(); err != nil {
			return err
		}
		remaining := time.Until(deadline)
		if remaining <= 0 {
			return context.DeadlineExceeded
		}
		sliceMs := int(remaining.Milliseconds())
		if sliceMs > 200 {
			sliceMs = 200
		}
		if sliceMs < 1 {
			sliceMs = 1
		}
		pfds[0].Revents = 0
		nReady, err := unix.Poll(pfds, sliceMs)
		if err != nil {
			if errors.Is(err, unix.EINTR) {
				continue
			}
			return err
		}
		if nReady > 0 {
			return nil
		}
	}
}
