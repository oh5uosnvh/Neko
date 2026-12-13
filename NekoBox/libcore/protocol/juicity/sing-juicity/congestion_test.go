package juicity

import (
	"context"
	"crypto/tls"
	"net"
	"net/http/httptest"
	"reflect"
	"testing"
	"time"

	"github.com/sagernet/quic-go"
	"github.com/sagernet/quic-go/congestion"
	qtls "github.com/sagernet/sing-quic"
	meta1 "github.com/sagernet/sing-quic/congestion_meta1"
	meta2 "github.com/sagernet/sing-quic/congestion_meta2"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
	stls "github.com/sagernet/sing/common/tls"
)

// Intercept the setter on the real connection returned to Client.offerNew.
// The original sender still processes packets, so inspect only immutable mode information.
type recordingConnection struct {
	quic.Connection
	sender congestion.CongestionControl
}

func (c *recordingConnection) SetCongestionControl(sender congestion.CongestionControl) {
	c.Connection.SetCongestionControl(sender)
	c.sender = sender
}

type tlsConfig = stls.Config
type quicConfig = qtls.Config

type recordingTLS struct {
	tlsConfig
	quicConfig
	conn *recordingConnection
}

func (s *recordingTLS) Dial(ctx context.Context, pc net.PacketConn, addr net.Addr, cfg *quic.Config) (quic.Connection, error) {
	conn, err := quic.Dial(ctx, pc, addr, &tls.Config{NextProtos: []string{"h3"}, InsecureSkipVerify: true}, cfg)
	if err != nil {
		return nil, err
	}
	s.conn = &recordingConnection{Connection: conn}
	return s.conn, nil
}

func TestInstalledController(t *testing.T) {
	fixture := httptest.NewTLSServer(nil)
	cert := fixture.TLS.Certificates[0]
	fixture.Close()
	listener, err := quic.ListenAddr("127.0.0.1:0", &tls.Config{Certificates: []tls.Certificate{cert}, NextProtos: []string{"h3"}}, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer listener.Close()
	for _, name := range []string{"", "bbr", "cubic", "new_reno"} {
		t.Run(name, func(t *testing.T) {
			ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
			defer cancel()
			transport := new(recordingTLS)
			client, err := NewClient(ClientOptions{Context: ctx, Dialer: N.SystemDialer, ServerAddress: M.SocksaddrFromNet(listener.Addr()), TLSConfig: transport, CongestionControl: name})
			if err != nil {
				t.Fatal(err)
			}
			defer client.CloseWithError(net.ErrClosed)
			stream, err := client.DialConn(ctx, M.ParseSocksaddr("echo.test:80"))
			if err != nil {
				t.Fatal(err)
			}
			defer stream.Close()
			got := transport.conn.sender
			if name == "cubic" || name == "new_reno" {
				ref := meta1.NewCubicSender(meta1.DefaultClock{TimeFunc: time.Now}, 1280, false, nil)
				if reflect.TypeOf(got) != reflect.TypeOf(ref) {
					t.Fatalf("installed %T, want %T", got, ref)
				}
				// Both modes share an unexported sender type in the pinned sing-quic v0.5.2.
				reno := reflect.ValueOf(got).Elem().FieldByName("reno")
				if reno.Kind() != reflect.Bool || reno.Bool() != (name == "new_reno") {
					t.Fatalf("installed incorrect Reno mode for %q", name)
				}
			} else {
				ref := meta2.NewBbrSender(meta2.DefaultClock{TimeFunc: time.Now}, 1280, meta1.InitialCongestionWindow)
				if reflect.TypeOf(got) != reflect.TypeOf(ref) {
					t.Fatalf("installed %T, want %T", got, ref)
				}
			}
		})
	}
}
