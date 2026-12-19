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
	"strconv"
	"strings"
	"sync/atomic"
	"syscall"

	"github.com/matsuridayo/libneko/neko_log"
	"github.com/sagernet/sing-box/adapter"
	C "github.com/sagernet/sing-box/constant"
	sblog "github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
	tun "github.com/sagernet/sing-tun"
	"github.com/sagernet/sing/common/control"
	E "github.com/sagernet/sing/common/exceptions"
	"github.com/sagernet/sing/common/logger"
	"golang.org/x/sys/unix"
)

var _ adapter.PlatformInterface = (*boxPlatformInterfaceWrapper)(nil)

type boxPlatformInterfaceWrapper struct {
	monitor              interfaceMonitor
	myInterfaceAddresses atomic.Pointer[[]netip.Addr]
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

func (w *boxPlatformInterfaceWrapper) OpenInterface(options *tun.Options, platformOptions option.TunPlatformOptions) (tun.Tun, error) {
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
	addresses := platformTunAddresses(options)
	w.myInterfaceAddresses.Store(&addresses)
	return tunDev, nil
}

func (w *boxPlatformInterfaceWrapper) CreateDefaultInterfaceMonitor(l logger.Logger) tun.DefaultInterfaceMonitor {
	w.monitor.logger = l
	return &w.monitor
}

func (w *boxPlatformInterfaceWrapper) NetworkInterfaces() ([]adapter.NetworkInterface, error) {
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

func (w *boxPlatformInterfaceWrapper) NetworkExtensionIncludeAllNetworks() bool {
	return false
}

func (w *boxPlatformInterfaceWrapper) ClearDNSCache() {
}

// No platform-supplied replacement for the system CA pool; starifly falls back to x509.SystemCertPool.
func (w *boxPlatformInterfaceWrapper) SystemCertificates() []string { return nil }

func (w *boxPlatformInterfaceWrapper) ReadWIFIState(_ context.Context) adapter.WIFIState {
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

func (w *boxPlatformInterfaceWrapper) SendNotification(*adapter.Notification) error {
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
func platformTunAddresses(options *tun.Options) []netip.Addr {
	addresses := make([]netip.Addr, 0, len(options.Inet4Address)+len(options.Inet6Address))
	for _, prefix := range options.Inet4Address {
		addresses = append(addresses, prefix.Addr())
	}
	for _, prefix := range options.Inet6Address {
		addresses = append(addresses, prefix.Addr())
	}
	return addresses
}

func (w *boxPlatformInterfaceWrapper) UsePlatformConnectionOwnerFinder() bool {
	return true
}

func (w *boxPlatformInterfaceWrapper) FindConnectionOwner(request *adapter.FindConnectionOwnerRequest) (*adapter.ConnectionOwner, error) {
	if intfBox == nil {
		return nil, os.ErrInvalid
	}
	source, err := netip.ParseAddrPort(net.JoinHostPort(request.SourceAddress, strconv.Itoa(int(request.SourcePort))))
	if err != nil {
		return nil, err
	}
	destination, err := netip.ParseAddrPort(net.JoinHostPort(request.DestinationAddress, strconv.Itoa(int(request.DestinationPort))))
	if err != nil {
		return nil, err
	}
	var uid int32
	if useProcfs {
		uid = procfs.ResolveSocketByProcSearch(networkFromProtocol(request.IpProtocol), source, destination)
		if uid == -1 {
			return nil, E.New("procfs: not found")
		}
	} else {
		var err error
		uid, err = intfBox.FindConnectionOwner(request.IpProtocol, request.SourceAddress, request.SourcePort, request.DestinationAddress, request.DestinationPort)
		if err != nil {
			return nil, err
		}
	}
	if uid < 0 {
		return nil, E.New("Android connection owner not found")
	}
	owner := &adapter.ConnectionOwner{UserId: uid}
	if name, err := intfBox.PackageNameByUid(uid); err == nil && name != "" {
		owner.AndroidPackageNames = []string{name}
	}
	return owner, nil
}

func networkFromProtocol(protocol int32) string {
	switch protocol {
	case syscall.IPPROTO_TCP:
		return "tcp"
	case syscall.IPPROTO_UDP:
		return "udp"
	default:
		return "tcp"
	}
}

func (w *boxPlatformInterfaceWrapper) UsePlatformWIFIMonitor() bool {
	return true
}

func (w *boxPlatformInterfaceWrapper) UsePlatformNotification() bool {
	return false
}

func (w *boxPlatformInterfaceWrapper) CancelNotification(identifier string, typeID int32) error {
	return nil
}

func (w *boxPlatformInterfaceWrapper) MyInterfaceAddress() []netip.Addr {
	if addresses := w.myInterfaceAddresses.Load(); addresses != nil {
		return *addresses
	}
	return nil
}

func (w *boxPlatformInterfaceWrapper) UsePlatformNeighborResolver() bool {
	return false
}

func (w *boxPlatformInterfaceWrapper) StartNeighborMonitor(listener adapter.NeighborUpdateListener) error {
	return os.ErrInvalid
}

func (w *boxPlatformInterfaceWrapper) CloseNeighborMonitor(listener adapter.NeighborUpdateListener) error {
	return os.ErrInvalid
}

func (w *boxPlatformInterfaceWrapper) UsePlatformShell() bool {
	return false
}

func (w *boxPlatformInterfaceWrapper) CheckPlatformShell() error {
	return os.ErrInvalid
}

func (w *boxPlatformInterfaceWrapper) OpenShellSession(user *adapter.PlatformUser, command string, env []string, term string, rows int32, cols int32) (adapter.ShellSession, error) {
	return nil, os.ErrInvalid
}

func (w *boxPlatformInterfaceWrapper) LookupUser(username string) (*adapter.PlatformUser, error) {
	return nil, os.ErrInvalid
}

func (w *boxPlatformInterfaceWrapper) LookupSFTPServer() (string, error) {
	return "", os.ErrInvalid
}

func (w *boxPlatformInterfaceWrapper) ReadSystemSSHHostKey() ([]byte, error) {
	return nil, os.ErrInvalid
}

func (w *boxPlatformInterfaceWrapper) TailscaleHostname() string {
	return ""
}

func (w *boxPlatformInterfaceWrapper) UsePlatformBridge() bool {
	return false
}

func (w *boxPlatformInterfaceWrapper) CreateBridge(options adapter.BridgeOptions) (adapter.BridgeSession, error) {
	return nil, os.ErrInvalid
}

func (*boxPlatformInterfaceWrapper) UsePlatformInterface() bool { return true }
func (*boxPlatformInterfaceWrapper) ProcessPlatformOptions(option.TunPlatformOptions) error {
	return nil
}
func (*boxPlatformInterfaceWrapper) UsePlatformDefaultInterfaceMonitor() bool { return true }
func (*boxPlatformInterfaceWrapper) UsePlatformNetworkInterfaces() bool       { return true }
func (*boxPlatformInterfaceWrapper) UnderAppStore() bool                      { return false }
func (*boxPlatformInterfaceWrapper) RequestPermissionForWIFIState() error     { return nil }
