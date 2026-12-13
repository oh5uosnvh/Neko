package libcore

import (
	"context"
	"errors"
	"os"
	"testing"
	"time"

	"golang.org/x/sys/unix"
)

func TestResolverFDOwnership(t *testing.T) {
	for _, tc := range []struct {
		name    string
		n       int
		wantErr error
		abandon bool
	}{
		{"answer", 1, nil, false},
		{"result error", -int(unix.EMSGSIZE), unix.EMSGSIZE, false},
		{"empty answer", 0, os.ErrInvalid, false},
		{"canceled before result", 0, context.Canceled, true},
		{"deadline while polling", 0, context.DeadlineExceeded, true},
	} {
		t.Run(tc.name, func(t *testing.T) {
			pair, err := unix.Socketpair(unix.AF_UNIX, unix.SOCK_STREAM|unix.SOCK_CLOEXEC, 0)
			if err != nil {
				t.Fatal(err)
			}
			fd, peer := pair[0], pair[1]
			defer unix.Close(peer)
			// All calls run synchronously. Mark the sentinel live only after
			// checking it; never close a stale descriptor on a failing test.
			ctx := context.Background()
			if tc.abandon {
				if tc.wantErr == context.Canceled {
					var cancel context.CancelFunc
					ctx, cancel = context.WithCancel(ctx)
					cancel()
				} else {
					var cancel context.CancelFunc
					ctx, cancel = context.WithTimeout(ctx, 5*time.Millisecond)
					defer cancel()
				}
			} else if _, err := unix.Write(peer, []byte{42}); err != nil {
				unix.Close(fd)
				t.Fatal(err)
			}

			// Model the NDK consuming the query and another owner immediately
			// reusing the number. dup3 makes that interleaving deterministic.
			consume := func(got int) {
				if got != fd {
					t.Fatalf("consumed fd %d, want %d", got, fd)
				}
				if err := unix.Dup3(peer, fd, unix.O_CLOEXEC); err != nil {
					t.Fatal(err)
				}
			}
			results, cancels := 0, 0
			answer, err := readResolverResult(ctx, fd, func(fd int, buf []byte) int {
				results++
				consume(fd)
				buf[0] = 42
				return tc.n
			}, func(fd int) {
				cancels++
				consume(fd)
			})
			if _, fdErr := unix.FcntlInt(uintptr(fd), unix.F_GETFD, 0); fdErr != nil {
				t.Fatalf("new owner's fd was closed: %v", fdErr)
			}
			defer unix.Close(fd)
			if results+cancels != 1 || (cancels == 1) != tc.abandon {
				t.Fatalf("result calls=%d, cancel calls=%d", results, cancels)
			}
			if !errors.Is(err, tc.wantErr) || (err == nil && (len(answer) != 1 || answer[0] != 42)) {
				t.Fatalf("answer=%v, err=%v; want err=%v", answer, err, tc.wantErr)
			}
		})
	}
}
