package libcore

import (
	"errors"
	"sync"
	"sync/atomic"
	"testing"

	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing-tun"
)

type countedTun struct {
	tun.Tun
	closes atomic.Int32
	err    error
}

func (t *countedTun) Close() error { t.closes.Add(1); return t.err }

type countedLinuxTun struct {
	tun.LinuxTUN
	closes atomic.Int32
}

func (t *countedLinuxTun) Close() error { t.closes.Add(1); return nil }

func TestOwnedTunClosesOnceConcurrently(t *testing.T) {
	want := errors.New("close sentinel")
	underlying := &countedTun{err: want}
	device := ownTun(underlying)
	var wg sync.WaitGroup
	for i := 0; i < 20; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			if err := device.Close(); err != want {
				t.Errorf("close = %v", err)
			}
		}()
	}
	wg.Wait()
	if n := underlying.closes.Load(); n != 1 {
		t.Fatalf("closed %d times", n)
	}
}

func TestOwnedTunPreservesLinuxCapabilities(t *testing.T) {
	underlying := &countedLinuxTun{}
	device := ownTun(underlying)
	if _, ok := device.(tun.LinuxTUN); !ok {
		t.Fatal("lost LinuxTUN interface")
	}
	wrapper := &boxPlatformInterfaceWrapper{tun: device}
	if err := wrapper.CloseTun(); err != nil {
		t.Fatal(err)
	}
	if err := device.Close(); err != nil {
		t.Fatal(err)
	}
	if n := underlying.closes.Load(); n != 1 {
		t.Fatalf("closed %d times", n)
	}
	if wrapper.tun != nil || !wrapper.stopping {
		t.Fatal("tunnel ownership not detached")
	}
	if _, err := wrapper.OpenTun(nil, option.TunPlatformOptions{}); err == nil {
		t.Fatal("stopped wrapper reopened TUN")
	}
}
