//go:build with_utls

package libcore

import (
	"context"
	"crypto/sha256"
	"crypto/tls"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http/httptest"
	"testing"
	"time"

	anytls "github.com/anytls/sing-anytls"
	"github.com/anytls/sing-anytls/padding"
	"github.com/metacubex/mihomo/common/net/packet"
	"github.com/metacubex/mihomo/transport/shadowsocks/core"
	"github.com/sagernet/sing-box/log"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
)

func startPre26Box(t *testing.T, outbound string) *BoxInstance {
	t.Helper()
	cfg := fmt.Sprintf(`{"log":{"level":"error"},"outbounds":[%s]}`, outbound)
	box, err := NewSingBoxInstance(cfg, nil)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() {
		if err := box.Close(); err != nil {
			t.Error(err)
		}
	})
	if err := box.Start(); err != nil {
		t.Fatal(err)
	}
	return box
}

type pre26AnyTLSEcho struct{}

func (pre26AnyTLSEcho) NewConnectionEx(_ context.Context, conn net.Conn, _, destination M.Socksaddr, _ N.CloseHandlerFunc) {
	defer conn.Close()
	if destination != M.ParseSocksaddr("127.0.0.1:80") {
		return
	}
	var b [2]byte
	if _, err := io.ReadFull(conn, b[:]); err == nil {
		_, _ = conn.Write(b[:])
	}
}

func TestPre26AnyTLSEchoLoopback(t *testing.T) {
	certSource := httptest.NewTLSServer(nil)
	cert := certSource.TLS.Certificates[0]
	certSource.Close()
	listener, err := tls.Listen("tcp4", "127.0.0.1:0", &tls.Config{Certificates: []tls.Certificate{cert}})
	if err != nil {
		t.Fatal(err)
	}
	defer listener.Close()
	service, err := anytls.NewService(anytls.ServiceConfig{
		Users:   []anytls.User{{Name: "fixture", Password: "fixture-only"}},
		Handler: pre26AnyTLSEcho{}, PaddingScheme: padding.DefaultPaddingScheme,
		Logger: log.NewNOPFactory().Logger(),
	})
	if err != nil {
		t.Fatal(err)
	}
	peer := make(chan error, 1)
	go func() {
		conn, err := listener.Accept()
		if err != nil {
			peer <- err
			return
		}
		defer conn.Close()
		_ = conn.SetDeadline(time.Now().Add(4 * time.Second))
		tc := conn.(*tls.Conn)
		if err := tc.Handshake(); err != nil {
			peer <- err
			return
		}
		peer <- service.NewConnection(context.Background(), tc, M.SocksaddrFromNet(conn.RemoteAddr()), nil)
	}()
	port := listener.Addr().(*net.TCPAddr).Port
	config := fmt.Sprintf(`{"type":"anytls","tag":"protocol","server":"127.0.0.1","server_port":%d,"password":"fixture-only","tls":{"enabled":true,"insecure":true,"server_name":"example.org","utls":{"enabled":true,"fingerprint":"chrome"}}}`, port)
	box := startPre26Box(t, config)
	outbound, _ := box.Outbound().Outbound("protocol")
	ctx, cancel := context.WithTimeout(context.Background(), 4*time.Second)
	defer cancel()
	conn, err := outbound.DialContext(ctx, "tcp", M.ParseSocksaddr("127.0.0.1:80"))
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	_ = conn.SetDeadline(time.Now().Add(4 * time.Second))
	if _, err := conn.Write([]byte("ok")); err != nil {
		t.Fatal(err)
	}
	var b [2]byte
	if _, err := io.ReadFull(conn, b[:]); err != nil || string(b[:]) != "ok" {
		t.Fatalf("AnyTLS echo %q: %v", b, err)
	}
	select {
	case err := <-peer:
		if err != nil {
			t.Fatal(err)
		}
	default:
	}
}

func TestPre26AnyTLSChromeLoopback(t *testing.T) {
	// Use a local AnyTLS server with httptest's self-signed cert.
	certSource := httptest.NewTLSServer(nil)
	cert := certSource.TLS.Certificates[0]
	certSource.Close()
	listener, err := tls.Listen("tcp4", "127.0.0.1:0", &tls.Config{Certificates: []tls.Certificate{cert}})
	if err != nil {
		t.Fatal(err)
	}
	defer listener.Close()
	port := listener.Addr().(*net.TCPAddr).Port
	pin := sha256.Sum256(cert.Certificate[0])
	for _, test := range []struct {
		name     string
		insecure bool
		pin      string
		ok       bool
	}{
		{"per-node-insecure", true, "", true},
		{"strict-rejects", false, "", false},
		{"matching-pin", false, base64.StdEncoding.EncodeToString(pin[:]), true},
		{"wrong-pin-even-with-insecure", true, base64.StdEncoding.EncodeToString(make([]byte, 32)), false},
	} {
		t.Run(test.name, func(t *testing.T) {
			accepted := make(chan error, 1)
			go func() {
				conn, err := listener.Accept()
				if err != nil {
					accepted <- err
					return
				}
				defer conn.Close()
				_ = conn.SetDeadline(time.Now().Add(4 * time.Second))
				tc := conn.(*tls.Conn)
				if err := tc.Handshake(); err != nil {
					accepted <- err
					return
				}
				if tc.ConnectionState().ServerName != "example.org" {
					accepted <- fmt.Errorf("wrong SNI %q", tc.ConnectionState().ServerName)
					return
				}
				var actual [32]byte
				if _, err = io.ReadFull(tc, actual[:]); err == nil && actual != sha256.Sum256([]byte("fixture-only")) {
					err = fmt.Errorf("wrong standard AnyTLS authentication digest")
				}
				accepted <- err
			}()
			tlsOptions := fmt.Sprintf(`"enabled":true,"insecure":%t,"server_name":"example.org","utls":{"enabled":true,"fingerprint":"chrome"}`, test.insecure)
			if test.pin != "" {
				tlsOptions += fmt.Sprintf(`,"certificate_sha256":[%q]`, test.pin)
			}
			config := fmt.Sprintf(`{"type":"anytls","tag":"protocol","server":"127.0.0.1","server_port":%d,"password":"fixture-only","tls":{%s}}`, port, tlsOptions)
			box := startPre26Box(t, config)
			outbound, _ := box.Outbound().Outbound("protocol")
			ctx, cancel := context.WithTimeout(context.Background(), 4*time.Second)
			defer cancel()
			conn, err := outbound.DialContext(ctx, "tcp", M.ParseSocksaddr("127.0.0.1:80"))
			if conn != nil {
				defer conn.Close()
			}
			select {
			case peerErr := <-accepted:
				if test.ok && (peerErr != nil || err != nil) {
					t.Fatalf("client: %v, peer: %v", err, peerErr)
				}
				if !test.ok && (err == nil || peerErr == nil) {
					t.Fatalf("certificate rejection expected, client: %v, peer: %v", err, peerErr)
				}
			case <-ctx.Done():
				t.Fatal("peer did not complete TLS")
			}
		})
	}
}

func TestPre26SSRLoopback(t *testing.T) {
	const password = "fixture-only"
	const method = "aes-128-cfb"
	for _, network := range []string{"tcp", "udp"} {
		t.Run(network, func(t *testing.T) {
			var port int
			peer := make(chan error, 1)
			cipher, err := core.PickCipher(method, nil, password)
			if err != nil {
				t.Fatal(err)
			}
			dest := M.ParseSocksaddr("target.invalid:53")
			if network == "tcp" {
				l, err := net.Listen("tcp4", "127.0.0.1:0")
				if err != nil {
					t.Fatal(err)
				}
				defer l.Close()
				port = l.Addr().(*net.TCPAddr).Port
				go func() {
					conn, err := l.Accept()
					if err != nil {
						peer <- err
						return
					}
					defer conn.Close()
					_ = conn.SetDeadline(time.Now().Add(4 * time.Second))
					stream := cipher.StreamConn(conn)
					actual, err := M.SocksaddrSerializer.ReadAddrPort(stream)
					if err == nil && actual != dest {
						err = fmt.Errorf("wrong SSR TCP target %v", actual)
					}
					if err == nil {
						_, err = stream.Write([]byte("ok"))
					}
					peer <- err
				}()
			} else {
				l, err := net.ListenPacket("udp4", "127.0.0.1:0")
				if err != nil {
					t.Fatal(err)
				}
				defer l.Close()
				port = l.LocalAddr().(*net.UDPAddr).Port
				_ = l.SetDeadline(time.Now().Add(6 * time.Second))
				go func() {
					pc := cipher.PacketConn(packet.NewEnhancePacketConn(l))
					var b [256]byte
					n, from, err := pc.ReadFrom(b[:])
					if err == nil {
						_, err = pc.WriteTo(b[:n], from)
					}
					peer <- err
				}()
			}
			fields, err := json.Marshal(map[string]any{"type": "shadowsocksr", "tag": "protocol", "server": "127.0.0.1", "server_port": port, "password": password, "method": method, "obfs": "plain", "protocol": "origin", "network": network})
			if err != nil {
				t.Fatal(err)
			}
			box := startPre26Box(t, string(fields))
			outbound, _ := box.Outbound().Outbound("protocol")
			if len(outbound.Network()) != 1 || outbound.Network()[0] != network {
				t.Fatal(outbound.Network())
			}
			ctx, cancel := context.WithTimeout(context.Background(), 4*time.Second)
			defer cancel()
			disallowed := "udp"
			if network == "udp" {
				disallowed = "tcp"
			}
			if _, err := outbound.DialContext(ctx, disallowed, dest); err == nil {
				t.Fatal("disabled network accepted")
			}
			conn, err := outbound.DialContext(ctx, network, dest)
			if err != nil {
				t.Fatal(err)
			}
			defer conn.Close()
			_ = conn.SetDeadline(time.Now().Add(4 * time.Second))
			if network == "udp" {
				if n, err := conn.Write([]byte("ok")); n != 2 || err != nil {
					t.Fatalf("UDP write %d: %v", n, err)
				}
			}
			b := make([]byte, 2)
			if _, err := io.ReadFull(conn, b); err != nil || string(b) != "ok" {
				t.Fatalf("SSR reply %q: %v", b, err)
			}
			if err := <-peer; err != nil {
				t.Fatal(err)
			}
		})
	}
}
