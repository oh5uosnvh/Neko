package libcore

import (
	"encoding/json"
	"errors"
	"github.com/sagernet/sing-box/adapter"
	"net/netip"
	"syscall"
	"testing"

	"github.com/sagernet/sing-box/option"
	tun "github.com/sagernet/sing-tun"
	"github.com/sagernet/sing/common/control"
	"golang.org/x/sys/unix"
)

type testPlatform struct {
	BoxPlatformInterface
	fd                 int
	wire               tun.Options
	ownerProtocol, uid int32
}

func (p *testPlatform) OpenTun(a, b string) (int, error) {
	if err := json.Unmarshal([]byte(a), &p.wire); err != nil {
		return -1, err
	}
	var opts option.TunPlatformOptions
	if err := json.Unmarshal([]byte(b), &opts); err != nil {
		return -1, err
	}
	return p.fd, nil
}
func (p *testPlatform) FindConnectionOwner(proto int32, src string, sp int32, dst string, dp int32) (int32, error) {
	p.ownerProtocol = proto
	return p.uid, nil
}
func (p *testPlatform) PackageNameByUid(uid int32) (string, error) { return "fixture.app", nil }

func TestPlatformTunConsumesDetachedFDAndRetainsOptions(t *testing.T) {
	orig := intfBox
	defer func() { intfBox = orig }()
	pair, err := unix.Socketpair(unix.AF_UNIX, unix.SOCK_STREAM, 0)
	if err != nil {
		t.Fatal(err)
	}
	defer unix.Close(pair[1])
	platform := &testPlatform{fd: pair[0]}
	intfBox = platform
	prefix := netip.MustParsePrefix("198.18.0.1/30")
	opts := tun.Options{MTU: 1400, Inet4Address: []netip.Prefix{prefix}}
	w := new(boxPlatformInterfaceWrapper)
	// A socket is deliberately not a TUN: querying its kernel interface name must fail and close both descriptors.
	if dev, err := w.OpenInterface(&opts, option.TunPlatformOptions{}); dev != nil || err == nil {
		t.Fatalf("invalid fd accepted: %v, %v", dev, err)
	}
	if platform.wire.MTU != 1400 || len(platform.wire.Inet4Address) != 1 || platform.wire.Inet4Address[0] != prefix {
		t.Fatal("TUN options lost during transfer:", platform.wire)
	}
	if opts.FileDescriptor < 3 || opts.FileDescriptor == pair[0] {
		t.Fatal("not a distinct dup", opts.FileDescriptor)
	}
	for _, fd := range []int{pair[0], opts.FileDescriptor} {
		if _, e := unix.FcntlInt(uintptr(fd), unix.F_GETFD, 0); !errors.Is(e, unix.EBADF) {
			t.Fatalf("fd %d still open: %v", fd, e)
		}
	}
}

func TestPlatformProcessInfoForPackageRouting(t *testing.T) {
	orig, old := intfBox, useProcfs
	defer func() { intfBox, useProcfs = orig, old }()
	p := &testPlatform{uid: 1234}
	intfBox, useProcfs = p, false
	src, dst := netip.MustParseAddrPort("[2001:db8::1]:42"), netip.MustParseAddrPort("[2001:db8::2]:53")
	w := new(boxPlatformInterfaceWrapper)
	info, err := w.FindConnectionOwner(&adapter.FindConnectionOwnerRequest{IpProtocol: syscall.IPPROTO_UDP, SourceAddress: src.Addr().String(), SourcePort: int32(src.Port()), DestinationAddress: dst.Addr().String(), DestinationPort: int32(dst.Port())})
	if err != nil || info.UserId != 1234 || len(info.AndroidPackageNames) != 1 || info.AndroidPackageNames[0] != "fixture.app" || p.ownerProtocol != syscall.IPPROTO_UDP {
		t.Fatalf("owner: %+v %v protocol=%d", info, err, p.ownerProtocol)
	}
	p.uid = -1
	if _, err := w.FindConnectionOwner(&adapter.FindConnectionOwnerRequest{IpProtocol: syscall.IPPROTO_TCP, SourceAddress: src.Addr().String(), SourcePort: int32(src.Port()), DestinationAddress: dst.Addr().String(), DestinationPort: int32(dst.Port())}); err == nil {
		t.Fatal("invalid UID accepted")
	}
}

func TestMonitorAcceptsUnderlayAndForgetsClosedInstance(t *testing.T) {
	underlay.Lock()
	v, name, index := underlay.version, underlay.name, underlay.index
	underlay.Unlock()
	defer func() {
		underlay.Lock()
		underlay.version, underlay.name, underlay.index = v, name, index
		underlay.Unlock()
	}()
	UpdateDefaultInterface("fixture-wlan", 9)
	m := new(interfaceMonitor)
	changes := []string{}
	m.RegisterCallback(func(i *control.Interface, _ int) {
		if i == nil {
			changes = append(changes, "")
			return
		}
		changes = append(changes, i.Name)
	})
	if err := m.Start(); err != nil {
		t.Fatal(err)
	}
	UpdateDefaultInterface("fixture-wlan", 9)
	UpdateDefaultInterface("", 0)
	_ = m.Close()
	UpdateDefaultInterface("fixture-cell", 10)
	if len(changes) != 2 || changes[0] != "fixture-wlan" || changes[1] != "" {
		t.Fatal(changes)
	}
}
