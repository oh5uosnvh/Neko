package libcore

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"libcore/procfs"
	"log"
	"net"
	"net/netip"
	"os"
	"strings"
	"sync"
	"syscall"

	"github.com/matsuridayo/libneko/neko_log"
	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/common/process"
	C "github.com/sagernet/sing-box/constant"
	"github.com/sagernet/sing-box/experimental/libbox/platform"
	sblog "github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
	tun "github.com/sagernet/sing-tun"
	"github.com/sagernet/sing/common/control"
	E "github.com/sagernet/sing/common/exceptions"
	"github.com/sagernet/sing/common/logger"
	N "github.com/sagernet/sing/common/network"
	"golang.org/x/sys/unix"
)

var _ platform.Interface = (*boxPlatformInterfaceWrapper)(nil)

type onceTun struct {
	tun.Tun
	once sync.Once
	err  error
}

func (t *onceTun) Close() error {
	t.once.Do(func() { t.err = t.Tun.Close() })
	return t.err
}

// Preserve Linux batch/headroom/offload interfaces used by system/mixed stacks.
// Embedding only tun.Tun would silently disable those capabilities.
type onceLinuxTun struct {
	tun.LinuxTUN
	owner *onceTun
}

func (t *onceLinuxTun) Close() error { return t.owner.Close() }

func ownTun(device tun.Tun) tun.Tun {
	owner := &onceTun{Tun: device}
	if linux, ok := device.(tun.LinuxTUN); ok {
		return &onceLinuxTun{LinuxTUN: linux, owner: owner}
	}
	return owner
}

type boxPlatformInterfaceWrapper struct {
	monitor  interfaceMonitor
	tunMu    sync.Mutex
	tun      tun.Tun
	stopping bool
}

// CloseTun tears down the Android tunnel immediately without waiting for the
// rest of sing-box cleanup. Box.Close subsequently performs the full lifecycle
// shutdown; the cached handle makes this safe to call concurrently or twice.
func (w *boxPlatformInterfaceWrapper) CloseTun() error {
	w.tunMu.Lock()
	w.stopping = true
	tunDevice := w.tun
	w.tun = nil
	w.tunMu.Unlock()
	if tunDevice == nil {
		return nil
	}
	return tunDevice.Close()
}

func (w *boxPlatformInterfaceWrapper) Initialize(manager adapter.NetworkManager) error {
	w.monitor.refresh = manager.UpdateInterfaces
	return nil
}

func (w *boxPlatformInterfaceWrapper) UsePlatformAutoDetectInterfaceControl() bool {
	return true
}

func (w *boxPlatformInterfaceWrapper) AutoDetectInterfaceControl(fd int) error {
	// call protect_path
	if !isBgProcess {
		err := sendFdToProtect(fd, protectSocketPath)
		if err != nil && !isAbsentProtectSocketError(err) {
			// WHY: Only ignore ENOENT / ECONNREFUSED (no active VPN protect listener).
			// Propagate timeouts, unexpected EOFs, and explicit rejections so UI test
			// sockets fail closed instead of routing unprotected traffic into tun0.
			return err
		}
		return nil
	}
	// bg process call VPNService
	return intfBox.AutoDetectInterfaceControl(int32(fd))
}

func isAbsentProtectSocketError(err error) bool {
	return errors.Is(err, unix.ENOENT) || errors.Is(err, unix.ECONNREFUSED)
}

func (w *boxPlatformInterfaceWrapper) OpenTun(options *tun.Options, platformOptions option.TunPlatformOptions) (tun.Tun, error) {
	w.tunMu.Lock()
	stopping := w.stopping
	w.tunMu.Unlock()
	if stopping {
		return nil, errors.New("VPN tunnel is stopping")
	}
	if len(options.IncludeUID) > 0 || len(options.ExcludeUID) > 0 {
		return nil, E.New("android: unsupported uid options")
	}
	if len(options.IncludeAndroidUser) > 0 {
		return nil, E.New("android: unsupported android_user option")
	}
	// InterfaceFinder, InterfaceMonitor and Logger are runtime handles, not Android options.
	wire := *options
	wire.InterfaceMonitor, wire.InterfaceFinder, wire.Logger = nil, nil, nil
	a, err := json.Marshal(wire)
	if err != nil {
		return nil, fmt.Errorf("encode tun options: %w", err)
	}
	b, err := json.Marshal(platformOptions)
	if err != nil {
		return nil, fmt.Errorf("encode tun platform options: %w", err)
	}
	tunFd, err := intfBox.OpenTun(string(a), string(b))
	if err != nil {
		return nil, fmt.Errorf("intfBox.OpenTun: %v", err)
	}
	dupFd, err := unix.FcntlInt(uintptr(tunFd), unix.F_DUPFD_CLOEXEC, 3)
	syscall.Close(int(tunFd))
	if err != nil {
		return nil, fmt.Errorf("syscall.Dup: %v", err)
	}
	options.FileDescriptor = int(dupFd)
	tunDev, err := tun.New(*options)
	if err != nil {
		syscall.Close(dupFd)
		return nil, err
	}
	name, err := tunDev.Name()
	if err != nil {
		_ = tunDev.Close()
		return nil, fmt.Errorf("query tun interface name: %w", err)
	}
	options.Name = name
	w.monitor.RegisterMyInterface(name)
	owned := ownTun(tunDev)
	w.tunMu.Lock()
	if w.stopping {
		w.tunMu.Unlock()
		_ = owned.Close()
		return nil, errors.New("VPN tunnel is stopping")
	}
	w.tun = owned
	w.tunMu.Unlock()
	return owned, nil
}

func (w *boxPlatformInterfaceWrapper) CreateDefaultInterfaceMonitor(l logger.Logger) tun.DefaultInterfaceMonitor {
	w.monitor.logger = l
	return &w.monitor
}

func (w *boxPlatformInterfaceWrapper) Interfaces() ([]adapter.NetworkInterface, error) {
	// Android's connectivity callback supplies the underlying interface even on
	// systems that restrict NETLINK_ROUTE and thus net.Interfaces().
	known := w.monitor.DefaultInterface()
	interfaces, err := net.Interfaces()
	if err != nil && known == nil {
		return nil, err
	}
	var result []adapter.NetworkInterface
	for _, iif := range interfaces {
		entry, err := control.InterfaceFromNet(iif)
		if err != nil {
			if known != nil && known.Index == iif.Index {
				continue
			}
			return nil, err
		}
		if known != nil && known.Index == entry.Index {
			known = nil
		}
		result = append(result, adapter.NetworkInterface{Interface: entry, Type: C.InterfaceTypeOther})
	}
	if known != nil {
		result = append(result, adapter.NetworkInterface{Interface: *known, Type: C.InterfaceTypeOther})
	}
	return result, nil
}

func (w *boxPlatformInterfaceWrapper) UnderNetworkExtension() bool {
	return false
}

func (w *boxPlatformInterfaceWrapper) IncludeAllNetworks() bool {
	return false
}

func (w *boxPlatformInterfaceWrapper) ClearDNSCache() {
}

// No platform-supplied replacement for the system CA pool; starifly falls back to x509.SystemCertPool.
func (w *boxPlatformInterfaceWrapper) SystemCertificates() []string { return nil }

func (w *boxPlatformInterfaceWrapper) ReadWIFIState() adapter.WIFIState {
	if intfBox == nil {
		return adapter.WIFIState{}
	}
	state := strings.SplitN(intfBox.WIFIState(), ",", 2)
	if len(state) < 2 {
		return adapter.WIFIState{}
	}
	return adapter.WIFIState{
		SSID:  state[0],
		BSSID: state[1],
	}
}

func (w *boxPlatformInterfaceWrapper) FindProcessInfo(_ context.Context, network string, source, destination netip.AddrPort) (*process.Info, error) {
	network = N.NetworkName(network)
	var uid int32
	if useProcfs {
		uid = procfs.ResolveSocketByProcSearch(network, source, destination)
		if uid < 0 {
			return nil, E.New("procfs: not found")
		}
	} else {
		protocol := int32(syscall.IPPROTO_TCP)
		if network == "udp" {
			protocol = int32(syscall.IPPROTO_UDP)
		} else if network != "tcp" {
			return nil, E.New("unknown network: ", network)
		}
		var err error
		uid, err = intfBox.FindConnectionOwner(protocol, source.Addr().String(), int32(source.Port()), destination.Addr().String(), int32(destination.Port()))
		if err != nil {
			return nil, err
		}
	}
	if uid < 0 {
		return nil, E.New("Android connection owner not found")
	}
	packageName, _ := intfBox.PackageNameByUid(uid)
	return &process.Info{UserId: uid, PackageName: packageName}, nil
}

func (w *boxPlatformInterfaceWrapper) SendNotification(*platform.Notification) error {
	return os.ErrInvalid
}

// io.Writer

var disableSingBoxLog = false

func (w *boxPlatformInterfaceWrapper) Write(p []byte) (n int, err error) {
	// use neko_log
	if !disableSingBoxLog {
		log.Print(stripAnsiEscapeCodes(string(p)))
	}
	return len(p), nil
}

// 日志

type boxPlatformLogWriterWrapper struct {
}

var boxPlatformLogWriter sblog.PlatformWriter = &boxPlatformLogWriterWrapper{}

func (w *boxPlatformLogWriterWrapper) DisableColors() bool { return true }

func (w *boxPlatformLogWriterWrapper) WriteMessage(level sblog.Level, message string) {
	cleaned := stripAnsiEscapeCodes(message)
	if !strings.HasSuffix(cleaned, "\n") {
		cleaned += "\n"
	}
	_, _ = neko_log.LogWriter.Write([]byte(cleaned))
}

// stripAnsiEscapeCodes removes VT100/ANSI CSI escape sequences (e.g. "\x1b[38;5;193m", "\x1b[0m")
// without regex allocation overhead when no ESC byte is present.
func stripAnsiEscapeCodes(input string) string {
	if !strings.ContainsRune(input, '\x1b') {
		return input
	}
	var out strings.Builder
	out.Grow(len(input))
	i := 0
	for i < len(input) {
		if input[i] == '\x1b' && i+1 < len(input) && input[i+1] == '[' {
			j := i + 2
			for j < len(input) && ((input[j] >= '0' && input[j] <= '9') || input[j] == ';' || input[j] == '?') {
				j++
			}
			if j < len(input) && ((input[j] >= 'A' && input[j] <= 'Z') || (input[j] >= 'a' && input[j] <= 'z')) {
				i = j + 1
				continue
			}
		}
		out.WriteByte(input[i])
		i++
	}
	return out.String()
}
