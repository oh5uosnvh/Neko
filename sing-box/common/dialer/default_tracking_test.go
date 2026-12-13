//go:build with_conntrack

package dialer

import (
	"context"
	"net"
	"testing"

	"github.com/sagernet/sing-box/common/conntrack"
	M "github.com/sagernet/sing/common/metadata"
)

func TestDefaultUDPTracksEachSocketOnce(t *testing.T) {
	d := &DefaultDialer{udpAddr4: "127.0.0.1:0"}
	packet, err := d.ListenPacket(context.Background(), M.ParseSocksaddr("127.0.0.1:1"))
	if err != nil {
		t.Fatal(err)
	}
	defer packet.Close()
	dest := M.SocksaddrFromNet(packet.LocalAddr().(*net.UDPAddr))
	conn, err := d.DialContext(context.Background(), "udp4", dest)
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	if n := conntrack.Count(); n != 2 {
		t.Fatalf("two UDP sockets registered %d times", n)
	}
	conntrack.Close()
	if n := conntrack.Count(); n != 0 {
		t.Fatalf("%d entries after reset", n)
	}
}
