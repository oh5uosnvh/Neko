package procfs

import (
	"bufio"
	"encoding/binary"
	"encoding/hex"
	"net"
	"net/netip"
	"os"
	"slices"
	"strconv"
	"strings"
	"unsafe"

	N "github.com/sagernet/sing/common/network"
)

var (
	netIndexOfLocal  = -1
	netIndexOfRemote = -1
	netIndexOfUid    = -1
	netIndexOfInode  = -1
	nativeEndian     binary.ByteOrder
)

func init() {
	var x uint32 = 0x01020304
	if *(*byte)(unsafe.Pointer(&x)) == 0x01 {
		nativeEndian = binary.BigEndian
	} else {
		nativeEndian = binary.LittleEndian
	}
}

// ResolveSocketByProcSearch resolves the owner of a TUN connection. Android
// Java sockets are commonly represented in the IPv6 proc table even for IPv4,
// so both tables are tried. UDP also needs wildcard-local matching.
func ResolveSocketByProcSearch(network string, source, destination netip.AddrPort) int32 {
	if netIndexOfLocal < 0 || netIndexOfRemote < 0 || netIndexOfUid < 0 || netIndexOfInode < 0 {
		return -1
	}
	path := "/proc/net/" + network
	if source.Addr().Is4() {
		if uid := searchSocketTable(path, network, source, destination); uid != -1 {
			return uid
		}
		// Java sockets on Android are often dual-stack AF_INET6 sockets.
		source = netip.AddrPortFrom(netip.AddrFrom16(source.Addr().As16()), source.Port())
		if destination.Addr().Is4() {
			destination = netip.AddrPortFrom(netip.AddrFrom16(destination.Addr().As16()), destination.Port())
		}
	}
	return searchSocketTable(path+"6", network, source, destination)
}

func searchSocketTable(path string, network string, source, destination netip.AddrPort) int32 {
	file, err := os.Open(path)
	if err != nil {
		return -1
	}
	defer file.Close()

	local := formatSocketAddress(source)
	remote := ""
	if destination.IsValid() {
		remote = formatSocketAddress(destination)
	}
	var unspecified []string
	if network == N.NetworkUDP {
		if source.Addr().Is4() {
			unspecified = append(unspecified, formatSocketAddress(netip.AddrPortFrom(netip.IPv4Unspecified(), source.Port())))
		} else {
			unspecified = append(unspecified, formatSocketAddress(netip.AddrPortFrom(netip.IPv6Unspecified(), source.Port())))
			if source.Addr().Is4In6() {
				unspecified = append(unspecified, formatSocketAddress(netip.AddrPortFrom(netip.AddrFrom16(netip.IPv4Unspecified().As16()), source.Port())))
			}
		}
	}
	minFields := max(netIndexOfLocal, netIndexOfRemote, netIndexOfUid, netIndexOfInode) + 1
	reader := bufio.NewReader(file)
	bestRank, bestUID := 0, int32(-1)
	for {
		row, _, err := reader.ReadLine()
		if err != nil {
			return bestUID
		}
		fields := strings.Fields(string(row))
		if len(fields) < minFields || (fields[netIndexOfInode] == "0" && fields[netIndexOfUid] == "0") {
			continue
		}
		localAddress := fields[netIndexOfLocal]
		rank := 0
		switch {
		case strings.EqualFold(localAddress, local) && (remote == "" || strings.EqualFold(fields[netIndexOfRemote], remote)):
			rank = 3
		case network != N.NetworkUDP:
			continue
		case strings.EqualFold(localAddress, local):
			rank = 2
		case slices.ContainsFunc(unspecified, func(address string) bool { return strings.EqualFold(localAddress, address) }):
			rank = 1
		default:
			continue
		}
		if rank <= bestRank {
			continue
		}
		uid, err := strconv.Atoi(fields[netIndexOfUid])
		if err != nil {
			continue
		}
		if rank == 3 {
			return int32(uid)
		}
		bestRank, bestUID = rank, int32(uid)
	}
}

func formatSocketAddress(address netip.AddrPort) string {
	var portBytes [2]byte
	binary.BigEndian.PutUint16(portBytes[:], address.Port())
	return hex.EncodeToString(nativeEndianIP(address.Addr().AsSlice())) + ":" + hex.EncodeToString(portBytes[:])
}

func nativeEndianIP(ip net.IP) []byte {
	result := make([]byte, len(ip))
	for i := 0; i < len(ip); i += 4 {
		value := binary.BigEndian.Uint32(ip[i:])
		nativeEndian.PutUint32(result[i:], value)
	}
	return result
}

func init() {
	file, err := os.Open("/proc/net/tcp")
	if err != nil {
		return
	}
	defer file.Close()
	reader := bufio.NewReader(file)
	header, _, err := reader.ReadLine()
	if err != nil {
		return
	}
	columns := strings.Fields(string(header))
	var txQueue, rxQueue, tr, tmWhen bool
	for idx, col := range columns {
		offset := 0
		if txQueue && rxQueue {
			offset--
		}
		if tr && tmWhen {
			offset--
		}
		switch col {
		case "tx_queue":
			txQueue = true
		case "rx_queue":
			rxQueue = true
		case "tr":
			tr = true
		case "tm->when":
			tmWhen = true
		case "local_address":
			netIndexOfLocal = idx + offset
		case "rem_address":
			netIndexOfRemote = idx + offset
		case "uid":
			netIndexOfUid = idx + offset
		case "inode":
			netIndexOfInode = idx + offset
		}
	}
}
