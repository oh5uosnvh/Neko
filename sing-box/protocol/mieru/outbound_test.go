package mieru

import (
	"bytes"
	"context"
	"fmt"
	"github.com/enfein/mieru/v3/apis/common"
	"github.com/enfein/mieru/v3/apis/model"
	"github.com/enfein/mieru/v3/apis/server"
	pb "github.com/enfein/mieru/v3/pkg/appctl/appctlpb"
	"github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
	M "github.com/sagernet/sing/common/metadata"
	"google.golang.org/protobuf/proto"
	"io"
	"net"
	"testing"
	"time"
)

type listeners struct{ port chan int }

func (l listeners) Listen(ctx context.Context, n, a string) (net.Listener, error) {
	c, e := new(net.ListenConfig).Listen(ctx, n, "127.0.0.1:0")
	if e == nil {
		l.port <- c.Addr().(*net.TCPAddr).Port
	}
	return c, e
}
func (l listeners) ListenPacket(ctx context.Context, n, a string) (net.PacketConn, error) {
	c, e := new(net.ListenConfig).ListenPacket(ctx, n, "127.0.0.1:0")
	if e == nil {
		l.port <- c.LocalAddr().(*net.UDPAddr).Port
	}
	return c, e
}
func TestNativeMieruInteroperability(t *testing.T) {
	for _, underlay := range []string{"TCP", "UDP"} {
		t.Run(underlay, func(t *testing.T) {
			ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
			defer cancel()
			srv := server.NewServer()
			l := listeners{make(chan int, 1)}
			user, pw := "fixture", "secret"
			e := srv.Store(&server.ServerConfig{Config: &pb.ServerConfig{ListenIPAddress: proto.String("127.0.0.1"), PortBindings: []*pb.PortBinding{{Port: proto.Int32(8000), Protocol: pb.TransportProtocol(pb.TransportProtocol_value[underlay]).Enum()}}, Users: []*pb.User{{Name: &user, Password: &pw}}}, StreamListenerFactory: l, PacketListenerFactory: l})
			if e != nil {
				t.Fatal(e)
			}
			if e = srv.Start(); e != nil {
				t.Fatal(e)
			}
			defer srv.Stop()
			var port int
			select {
			case port = <-l.port:
			case <-ctx.Done():
				t.Fatal(ctx.Err())
			}
			ob, e := NewOutbound(ctx, nil, log.NewNOPFactory().Logger(), "fixture", option.MieruOutboundOptions{ServerOptions: option.ServerOptions{Server: "127.0.0.1", ServerPort: uint16(port)}, UserName: user, Password: pw, Transport: underlay})
			if e != nil {
				t.Fatal(e)
			}
			defer ob.(*Outbound).Close()
			for _, network := range []string{"tcp", "udp"} {
				done := make(chan error, 1)
				go func() {
					c, req, e := srv.Accept()
					if e != nil {
						done <- e
						return
					}
					defer c.Close()
					c.SetDeadline(time.Now().Add(5 * time.Second))
					if req.DstAddr.String() != "fixture.invalid:443" {
						done <- fmt.Errorf("unexpected target %s", req.DstAddr.String())
						return
					}
					resp := &model.Response{BindAddr: model.AddrSpec{IP: net.IPv4(127, 0, 0, 1), Port: 9000}}
					if e = resp.WriteToSocks5(c); e != nil {
						done <- e
						return
					}
					var b [4]byte
					if network == "tcp" {
						_, e = io.ReadFull(c, b[:])
						if e == nil {
							_, e = c.Write(b[:])
						}
					} else {
						pc := common.NewUDPAssociateWrapper(common.NewPacketOverStreamTunnel(c), common.UDPAssociateReadFromFQDN{})
						var addr net.Addr
						_, addr, e = pc.ReadFrom(b[:])
						if e == nil {
							_, e = pc.WriteTo(b[:], addr)
						}
					}
					done <- e
				}()
				c, e := ob.DialContext(ctx, network, M.ParseSocksaddr("fixture.invalid:443"))
				if e != nil {
					t.Fatal(e)
				}
				c.SetDeadline(time.Now().Add(4 * time.Second))
				if _, e = c.Write([]byte("echo")); e != nil {
					t.Fatal(e)
				}
				var b [4]byte
				if _, e = io.ReadFull(c, b[:]); e != nil || !bytes.Equal(b[:], []byte("echo")) {
					t.Fatalf("%s echo %v %q", network, e, b)
				}
				c.Close()
				if e = <-done; e != nil {
					t.Fatal(e)
				}
			}
		})
	}
}
