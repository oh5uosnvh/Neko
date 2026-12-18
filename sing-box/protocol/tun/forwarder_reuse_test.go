//go:build with_gvisor

package tun_test

import (
	"context"
	"io"
	"net"
	"net/netip"
	"sync/atomic"
	"testing"
	"time"

	"github.com/sagernet/gvisor/pkg/tcpip"
	"github.com/sagernet/gvisor/pkg/tcpip/adapters/gonet"
	"github.com/sagernet/gvisor/pkg/tcpip/header"
	"github.com/sagernet/gvisor/pkg/tcpip/link/pipe"
	"github.com/sagernet/gvisor/pkg/tcpip/stack"
	"github.com/sagernet/gvisor/pkg/tcpip/transport/tcp"
	tun "github.com/sagernet/sing-tun"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
)

type reuseHandler struct {
	tun.Handler // Only TCP is registered.
	opens       atomic.Uint32
}

func (*reuseHandler) JudgeFlow(uint8, netip.AddrPort, netip.AddrPort, []byte) tun.FlowVerdict {
	return tun.FlowVerdict{Action: tun.ActionAccept}
}

func (h *reuseHandler) NewConnectionEx(_ context.Context, c net.Conn, _, _ M.Socksaddr, _ N.CloseHandlerFunc) {
	defer c.Close() // Server sends the first FIN, as when the proxy closes after its reply.
	_, _ = c.Write([]byte{byte(h.opens.Add(1))})
}

// On reconnect, queue a retransmitted copy of the client's real SYN on the
// TIME_WAIT endpoint before the TCP worker runs. Neither copy may cause an RST.
// Only touches the in-process link; no packet is sent to the host network.
type duplicateOpeningSYN struct {
	stack.LinkEndpoint
	old atomic.Pointer[tcp.Endpoint]
}

func (link *duplicateOpeningSYN) WritePackets(pkts stack.PacketBufferList) (int, tcpip.Error) {
	if pkts.Len() == 1 {
		p := pkts.AsSlice()[0]
		if p.TransportProtocolNumber == tcp.ProtocolNumber && header.TCP(p.TransportHeader().Slice()).Flags() == header.TCPFlagSyn {
			if old := link.old.Swap(nil); old != nil {
				old.LockUser()
				defer old.UnlockUser()
				if _, err := link.LinkEndpoint.WritePackets(pkts); err != nil {
					return 0, err
				}
				return link.LinkEndpoint.WritePackets(pkts)
			}
		}
	}
	return link.LinkEndpoint.WritePackets(pkts)
}

func TestForwarderTimeWaitTupleReuse(t *testing.T) {
	left, right := pipe.New("", "", 1500)
	newStack := func(link stack.LinkEndpoint, addr tcpip.Address) *stack.Stack {
		s, err := tun.NewGVisorStack(link)
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(func() { s.Close(); s.Wait() })
		if err := s.AddProtocolAddress(tun.DefaultNIC, tcpip.ProtocolAddress{Protocol: header.IPv4ProtocolNumber, AddressWithPrefix: addr.WithPrefix()}, stack.AddressProperties{}); err != nil {
			t.Fatal(err)
		}
		return s
	}
	src := tcpip.FullAddress{NIC: tun.DefaultNIC, Addr: tcpip.AddrFrom4([4]byte{172, 19, 0, 1}), Port: 35544}
	dst := tcpip.FullAddress{NIC: tun.DefaultNIC, Addr: tcpip.AddrFrom4([4]byte{203, 0, 113, 7}), Port: 18080}
	link := &duplicateOpeningSYN{LinkEndpoint: left}
	client, server := newStack(link, src.Addr), newStack(right, dst.Addr)
	h := new(reuseHandler)
	server.SetTransportProtocolHandler(tcp.ProtocolNumber, tun.NewTCPForwarder(context.Background(), server, h).HandlePacket)
	for generation := byte(1); generation <= 3; generation++ {
		ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
		c, err := gonet.DialTCPWithBind(ctx, client, src, dst, header.IPv4ProtocolNumber)
		cancel()
		if err != nil {
			t.Fatalf("dial #%d, forwarder calls=%d: %v", generation, h.opens.Load(), err)
		}
		c.SetReadDeadline(time.Now().Add(2 * time.Second))
		data, err := io.ReadAll(c) // EOF before Close makes the client the passive closer.
		c.Close()
		if err != nil || len(data) != 1 || data[0] != generation {
			t.Fatalf("reply #%d: %x, %v", generation, data, err)
		}
		id := stack.TransportEndpointID{LocalAddress: dst.Addr, LocalPort: dst.Port, RemoteAddress: src.Addr, RemotePort: src.Port}
		peerID := stack.TransportEndpointID{LocalAddress: src.Addr, LocalPort: src.Port, RemoteAddress: dst.Addr, RemotePort: dst.Port}
		deadline := time.Now().Add(2 * time.Second)
		for {
			ep := server.FindTransportEndpoint(header.IPv4ProtocolNumber, tcp.ProtocolNumber, id, tun.DefaultNIC)
			peer := client.FindTransportEndpoint(header.IPv4ProtocolNumber, tcp.ProtocolNumber, peerID, tun.DefaultNIC)
			if peer == nil && ep != nil && tcp.EndpointState(ep.(*tcp.Endpoint).State()) == tcp.StateTimeWait {
				if generation == 2 {
					link.old.Store(ep.(*tcp.Endpoint))
				}
				if generation == 3 && link.old.Load() != nil {
					t.Fatal("duplicate SYN branch not exercised")
				}
				break
			}
			if time.Now().After(deadline) {
				t.Fatalf("generation %d did not leave just the server TIME_WAIT endpoint", generation)
			}
			time.Sleep(time.Millisecond)
		}
	}
}
