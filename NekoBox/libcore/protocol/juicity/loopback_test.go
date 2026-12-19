package juicity

import (
	"context"
	"crypto/sha256"
	"crypto/tls"
	"encoding/base64"
	"encoding/hex"
	"io"
	"net"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	protocol "github.com/exclavenetwork/sing-juicity"
	"github.com/gofrs/uuid/v5"
	"github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing/common/auth"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
	stls "github.com/sagernet/sing/common/tls"
)

func (s loopTLS) HandshakeTimeout() time.Duration { return 0 }

type loopTLS struct {
	stls.ServerConfig
	conf *tls.Config
}

func (s loopTLS) STDConfig() (*tls.Config, error) { return s.conf, nil }

type echoHandler struct{ N.UDPConnectionHandlerEx }

func (echoHandler) NewConnectionEx(ctx context.Context, c net.Conn, _, dest M.Socksaddr, _ N.CloseHandlerFunc) {
	defer c.Close()
	user, ok := auth.UserFromContext[string](ctx)
	if !ok || user != "fixture" || dest.String() != "echo.test:80" {
		return
	}
	var data [4]byte
	if _, err := io.ReadFull(c, data[:]); err == nil {
		_, _ = c.Write(data[:])
	}
}

func TestJuicityLoopback(t *testing.T) {
	fixture := httptest.NewTLSServer(nil)
	cert := fixture.TLS.Certificates[0]
	fixture.Close()
	digest := sha256.Sum256(cert.Certificate[0])
	pin := base64.RawURLEncoding.EncodeToString(digest[:])
	hexPin := hex.EncodeToString(digest[:])
	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()
	logger := log.NewNOPFactory().Logger()
	service, err := protocol.NewService[string](protocol.ServiceOptions{Context: ctx, Logger: logger, TLSConfig: loopTLS{conf: &tls.Config{Certificates: []tls.Certificate{cert}, NextProtos: []string{"h3"}}}, Handler: echoHandler{}})
	if err != nil {
		t.Fatal(err)
	}
	id := uuid.Must(uuid.FromString("00112233-4455-6677-8899-aabbccddeeff"))
	service.UpdateUsers([]string{"fixture"}, [][16]byte{id}, []string{"password"})
	pc, err := net.ListenPacket("udp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer pc.Close()
	if err := service.Start(pc); err != nil {
		t.Fatal(err)
	}
	defer service.Close()
	for _, tc := range []struct{ name, cc, pin string }{{"default", "", pin}, {"cubic", "cubic", hexPin}, {"new_reno", "new_reno", pin}, {"bbr", "bbr", hexPin}, {"wrong-pin", "bbr", strings.Repeat("0", 64)}} {
		t.Run(tc.name, func(t *testing.T) {
			ob, err := NewOutbound(ctx, nil, logger, "loop", JuicityOutboundOptions{UUID: id.String(), Password: "password", CongestionControl: tc.cc, PinCertSha256: tc.pin, ServerOptions: option.ServerOptions{Server: "127.0.0.1", ServerPort: uint16(pc.LocalAddr().(*net.UDPAddr).Port)}, OutboundTLSOptionsContainer: option.OutboundTLSOptionsContainer{TLS: &option.OutboundTLSOptions{Enabled: true}}})
			if err != nil {
				t.Fatal(err)
			}
			defer ob.(*Outbound).Close()
			conn, err := ob.DialContext(ctx, "tcp", M.ParseSocksaddr("echo.test:80"))
			if tc.name == "wrong-pin" {
				if err == nil || !strings.Contains(err.Error(), "peer cert hash mismatch") {
					t.Fatalf("expected pin mismatch, got %v", err)
				}
				return
			}
			if err != nil {
				t.Fatal(err)
			}
			defer conn.Close()
			if err = conn.SetDeadline(time.Now().Add(3 * time.Second)); err != nil {
				t.Fatal(err)
			}
			if _, err = conn.Write([]byte("ping")); err != nil {
				t.Fatal(err)
			}
			var reply [4]byte
			if _, err = io.ReadFull(conn, reply[:]); err != nil || string(reply[:]) != "ping" {
				t.Fatalf("echo %q: %v", reply, err)
			}
		})
	}
}
