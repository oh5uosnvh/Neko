package ninja

import (
	"bytes"
	"io"
	"net"
	"testing"
	"time"
)

// Tests the attachment's internal wire model, not interoperability with a vendor server.
func TestDuplexLargeRecords(t *testing.T) {
	for _, method := range []Method{MethodAES128GCM, MethodAES192GCM, MethodAES256GCM, MethodChacha20Poly1305} {
		for _, pass := range []bool{false, true} {
			t.Run(string(method)+map[bool]string{false: "/core", true: "/pass"}[pass], func(t *testing.T) {
				a, b := net.Pipe()
				defer a.Close()
				defer b.Close()
				a.SetDeadline(time.Now().Add(5 * time.Second))
				b.SetDeadline(time.Now().Add(5 * time.Second))
				var client, server net.Conn = a, b
				if pass {
					cfg, err := NewPassConfig(method, "fixture-outer")
					if err != nil {
						t.Fatal(err)
					}
					client = NewPassConn(a, cfg, nil)
					server = NewPassServerConn(b, cfg)
				}
				cfg := &Config{Method: method, Password: "fixture-inner", NodePassword: "fixture-node", Padding: PaddingConfig{Mode: PaddingMin, Min: 256}}
				cc := NewConn(client, cfg, true)
				addr, _ := EncodeSocksAddr("fixture.invalid", 443)
				cc.SetAddr(addr)
				ss := NewConn(server, cfg, false)
				payload := bytes.Repeat([]byte("abcdefgh"), 20000)
				result := make(chan error, 1)
				go func() {
					got := make([]byte, len(payload))
					_, err := io.ReadFull(ss, got)
					if err == nil && !bytes.Equal(got, payload) {
						err = io.ErrUnexpectedEOF
					}
					if err == nil {
						_, err = ss.Write(got)
					}
					if err == nil {
						var tail [4]byte
						_, err = io.ReadFull(ss, tail[:])
						if err == nil && string(tail[:]) != "tail" {
							err = io.ErrUnexpectedEOF
						}
					}
					result <- err
				}()
				if _, err := cc.Write(payload); err != nil {
					t.Fatal(err)
				}
				got := make([]byte, len(payload))
				if _, err := io.ReadFull(cc, got); err != nil {
					t.Fatal(err)
				}
				if !bytes.Equal(got, payload) {
					t.Fatal("reply mismatch")
				}
				if _, err := cc.Write([]byte("tail")); err != nil {
					t.Fatal(err)
				}
				if err := <-result; err != nil {
					t.Fatal(err)
				}
			})
		}
	}
}
func TestPassRejectsToken(t *testing.T) {
	a, b := net.Pipe()
	defer a.Close()
	defer b.Close()
	a.SetDeadline(time.Now().Add(time.Second))
	b.SetDeadline(time.Now().Add(time.Second))
	cc, _ := NewPassConfig(MethodAES128GCM, "fixture")
	sc, _ := NewPassConfig(MethodAES128GCM, "fixture")
	cc.token[0] ^= 1
	go NewPassConn(a, cc, nil).Write([]byte("payload"))
	var p [8]byte
	if _, err := NewPassServerConn(b, sc).Read(p[:]); err == nil {
		t.Fatal("accepted invalid token")
	}
}
func TestRejectNodePasswordMismatch(t *testing.T) {
	a, b := net.Pipe()
	defer a.Close()
	defer b.Close()
	a.SetDeadline(time.Now().Add(time.Second))
	b.SetDeadline(time.Now().Add(time.Second))
	cfg := &Config{Method: MethodAES128GCM, Password: "fixture", NodePassword: "right"}
	bad := *cfg
	bad.NodePassword = "wrong"
	c := NewConn(a, &bad, true)
	addr, _ := EncodeSocksAddr("fixture.invalid", 80)
	c.SetAddr(addr)
	go c.Write([]byte("payload"))
	s, _ := NewServer(cfg)
	if _, _, _, err := s.Handshake(b); err == nil {
		t.Fatal("accepted wrong node password")
	}
}
