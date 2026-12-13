package masque

import (
	"bytes"
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"encoding/base64"
	"fmt"
	"github.com/sagernet/quic-go"
	"github.com/sagernet/quic-go/http3"
	"github.com/sagernet/quic-go/quicvarint"
	"github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
	M "github.com/sagernet/sing/common/metadata"
	"golang.org/x/net/http2"
	"io"
	"net"
	"net/http"
	"testing"
	"time"
)

func keys(t *testing.T) (string, string, tls.Certificate) {
	t.Helper()
	k, e := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if e != nil {
		t.Fatal(e)
	}
	pr, _ := x509.MarshalECPrivateKey(k)
	pu, _ := x509.MarshalPKIXPublicKey(k.Public())
	priv, pub := base64.StdEncoding.EncodeToString(pr), base64.StdEncoding.EncodeToString(pu)
	cfg, e := clientTLS(priv, pub, "test.invalid", false)
	if e != nil {
		t.Fatal(e)
	}
	cert, e := cfg.GetClientCertificate(nil)
	if e != nil {
		t.Fatal(e)
	}
	return priv, pub, *cert
}
func TestLoopbackTransport(t *testing.T) {
	for _, mode := range []string{"h2", "h3", "h3-l4proxy"} {
		t.Run(mode, func(t *testing.T) {
			priv, pub, cert := keys(t)
			ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
			defer cancel()
			done := make(chan error, 1)
			payload := []byte("fixture payload")
			handler := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				if r.Method != "CONNECT" || (mode != "h2" && (r.TLS == nil || len(r.TLS.PeerCertificates) != 1)) {
					done <- fmt.Errorf("wrong CONNECT or no mTLS client cert")
					return
				}
				switch mode {
				case "h2":
					if r.Header.Get("cf-connect-proto") != "cf-connect-ip" {
						done <- fmt.Errorf("missing H2 protocol")
						return
					}
					w.WriteHeader(200)
					w.(http.Flusher).Flush()
					typ, b, e := http3.ParseCapsule(quicvarint.NewReader(r.Body))
					if e != nil || typ != 0 {
						done <- fmt.Errorf("H2 capsule: %v", e)
						return
					}
					data, e := io.ReadAll(b)
					if e != nil || !bytes.Equal(data, payload) {
						done <- fmt.Errorf("invalid H2 payload")
						return
					}
					e = http3.WriteCapsule(quicvarint.NewWriter(w), 0, data)
					w.(http.Flusher).Flush()
					done <- e
				case "h3":
					if r.Proto != "cf-connect-ip" || r.Header.Get("Capsule-Protocol") != "?1" {
						done <- fmt.Errorf("missing H3 extended CONNECT")
						return
					}
					w.WriteHeader(200)
					s := w.(http3.HTTPStreamer).HTTPStream()
					defer s.Close()
					typ, b, e := http3.ParseCapsule(quicvarint.NewReader(s))
					if e != nil || typ != 3 {
						done <- fmt.Errorf("route advertisement: %v", e)
						return
					}
					routes, e := io.ReadAll(b)
					if e != nil || len(routes) != 44 {
						done <- fmt.Errorf("invalid route advertisement")
						return
					}
					data, e := s.ReceiveDatagram(ctx)
					if e != nil || !bytes.Equal(data, append([]byte{0}, payload...)) {
						done <- fmt.Errorf("missing context ID/payload: %v", e)
						return
					}
					done <- s.SendDatagram(data)
					<-ctx.Done()
				case "h3-l4proxy":
					if r.Host != "127.0.0.1:80" {
						done <- fmt.Errorf("wrong authority %s", r.Host)
						return
					}
					w.WriteHeader(200)
					s := w.(http3.HTTPStreamer).HTTPStream()
					defer s.Close()
					b := make([]byte, len(payload))
					_, e := io.ReadFull(s, b)
					if e == nil {
						_, e = s.Write(b)
					}
					done <- e
				}
			})
			cfg := &tls.Config{Certificates: []tls.Certificate{cert}, ClientAuth: tls.RequireAnyClientCert, NextProtos: []string{mode}}
			var addr net.Addr
			if mode == "h2" {
				ln, e := net.Listen("tcp4", "127.0.0.1:0")
				if e != nil {
					t.Fatal(e)
				}
				defer ln.Close()
				addr = ln.Addr()
				go func() {
					c, e := ln.Accept()
					if e == nil {
						defer c.Close()
						tc := tls.Server(c, cfg)
						if e = tc.HandshakeContext(ctx); e == nil {
							(&http2.Server{}).ServeConn(tc, &http2.ServeConnOpts{Handler: handler})
						}
					}
				}()
			} else {
				pc, e := net.ListenPacket("udp4", "127.0.0.1:0")
				if e != nil {
					t.Fatal(e)
				}
				defer pc.Close()
				addr = pc.LocalAddr()
				cfg.NextProtos = []string{"h3"}
				srv := &http3.Server{TLSConfig: cfg, EnableDatagrams: true, QUICConfig: &quic.Config{EnableDatagrams: true}, Handler: handler}
				go srv.Serve(pc)
				defer srv.Close()
			}
			port := M.SocksaddrFromNet(addr).Port
			o, e := NewOutbound(ctx, nil, log.NewNOPFactory().Logger(), "fixture", option.MasqueOutboundOptions{ServerOptions: option.ServerOptions{Server: "127.0.0.1", ServerPort: port}, PrivateKey: priv, PublicKey: pub, Network: mode})
			if e != nil {
				t.Fatal(e)
			}
			ob := o.(*Outbound)
			defer ob.Close()
			if mode == "h3-l4proxy" {
				c, e := ob.DialContext(ctx, "tcp", M.ParseSocksaddr("127.0.0.1:80"))
				if e != nil {
					t.Fatal(e)
				}
				defer c.Close()
				c.SetDeadline(time.Now().Add(3 * time.Second))
				if _, e = c.Write(payload); e != nil {
					t.Fatal(e)
				}
				b := make([]byte, len(payload))
				if _, e = io.ReadFull(c, b); e != nil || !bytes.Equal(b, payload) {
					t.Fatalf("L4 echo: %v", e)
				}
			} else {
				link, e := ob.openLink(ctx)
				if e != nil {
					t.Fatal(e)
				}
				defer link.Close()
				if e = link.write(payload); e != nil {
					t.Fatal(e)
				}
				b, e := link.read(ctx)
				if e != nil || !bytes.Equal(b, payload) {
					t.Fatalf("datagram echo: %v", e)
				}
			}
			select {
			case e := <-done:
				if e != nil {
					t.Fatal(e)
				}
			case <-ctx.Done():
				t.Fatal(ctx.Err())
			}
			cancel()
		})
	}
}
