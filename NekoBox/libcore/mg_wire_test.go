package libcore

import (
	"bytes"
	"context"
	"crypto/md5"
	"crypto/sha1"
	"crypto/tls"
	"encoding/binary"
	"encoding/hex"
	"io"
	"net"
	"net/http/httptest"
	"strconv"
	"strings"
	"testing"
	"time"

	anytls "github.com/anytls/sing-anytls"
	"github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
	oppa "github.com/sagernet/sing-box/protocol/oppa"
	ss "github.com/sagernet/sing-shadowsocks2"
	M "github.com/sagernet/sing/common/metadata"
	"golang.org/x/crypto/chacha20poly1305"
	"golang.org/x/crypto/hkdf"
)

func TestMGShanlianAuthenticationWire(t *testing.T) {
	a, b := net.Pipe()
	defer a.Close()
	defer b.Close()
	a.SetDeadline(time.Now().Add(2 * time.Second))
	b.SetDeadline(time.Now().Add(2 * time.Second))
	raw := strings.Repeat("ab", 32)
	c, err := anytls.NewClient(context.Background(), anytls.ClientConfig{Password: raw + "#SL", Logger: log.NewNOPFactory().Logger(), DialOut: func(context.Context) (net.Conn, error) { return a, nil }})
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	done := make(chan struct{})
	go func() {
		defer close(done)
		conn, err := c.CreateProxy(context.Background(), M.ParseSocksaddr("fixture.invalid:443"))
		if err == nil {
			conn.Close()
		}
	}()
	var auth [32]byte
	if _, err = io.ReadFull(b, auth[:]); err != nil {
		t.Fatal(err)
	}
	if hex.EncodeToString(auth[:]) != raw {
		t.Fatal("digest rehashed or marker transmitted")
	}
	b.Close()
	<-done
}
func TestMGViewTurboIndependentWire(t *testing.T) {
	a, b := net.Pipe()
	defer a.Close()
	defer b.Close()
	a.SetDeadline(time.Now().Add(3 * time.Second))
	b.SetDeadline(time.Now().Add(3 * time.Second))
	m, err := ss.CreateMethod(context.Background(), "chacha20-ietf-poly1305", ss.MethodOptions{Password: "fixture-token#vt"})
	if err != nil {
		t.Fatal(err)
	}
	done := make(chan error, 1)
	go func() {
		var pre []byte
		one := make([]byte, 1)
		for len(pre) < 100 {
			if _, err := io.ReadFull(b, one); err != nil {
				done <- err
				return
			}
			pre = append(pre, one[0])
			if bytes.HasSuffix(pre, []byte("\r\n\r\n")) {
				break
			}
		}
		auth := make([]byte, len("fixture-token")+1+27)
		if _, err := io.ReadFull(b, auth); err != nil {
			done <- err
			return
		}
		auth[1] = ^auth[1]
		if !bytes.HasPrefix(auth, []byte("fixture-token:")) {
			done <- io.ErrUnexpectedEOF
			return
		}
		salt := make([]byte, 32)
		if _, err := io.ReadFull(b, salt); err != nil {
			done <- err
			return
		}
		salt[0] ^= 255
		var key, prev []byte
		for len(key) < 32 {
			h := md5.New()
			h.Write(prev)
			h.Write([]byte("password"))
			prev = h.Sum(nil)
			key = append(key, prev...)
		}
		sub := make([]byte, 32)
		io.ReadFull(hkdf.New(sha1.New, key, salt, []byte("ss-subkey")), sub)
		cipher, _ := chacha20poly1305.New(sub)
		nonce := make([]byte, 12)
		header := make([]byte, 18)
		if _, err := io.ReadFull(b, header); err != nil {
			done <- err
			return
		}
		plain, err := cipher.Open(nil, nonce, header, nil)
		if err != nil {
			done <- err
			return
		}
		nonce[0]++
		payload := make([]byte, int(binary.BigEndian.Uint16(plain))+16)
		if _, err = io.ReadFull(b, payload); err != nil {
			done <- err
			return
		}
		plain, err = cipher.Open(nil, nonce, payload, nil)
		if err == nil && !bytes.Equal(plain, []byte{1, 1, 2, 3, 4, 0, 80, 'p', 'i', 'n', 'g'}) {
			err = io.ErrUnexpectedEOF
		}
		done <- err
	}()
	c := m.DialEarlyConn(a, M.ParseSocksaddr("1.2.3.4:80"))
	if _, err = c.Write([]byte("ping")); err != nil {
		t.Fatal(err)
	}
	if err = <-done; err != nil {
		t.Fatal(err)
	}
}
func TestMGOppaTLSWire(t *testing.T) {
	certServer := httptest.NewTLSServer(nil)
	certificate := certServer.TLS.Certificates[0]
	certServer.Close()
	ln, err := tls.Listen("tcp", "127.0.0.1:0", &tls.Config{Certificates: []tls.Certificate{certificate}})
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	_, p, _ := net.SplitHostPort(ln.Addr().String())
	port, _ := strconv.Atoi(p)
	done := make(chan error, 1)
	go func() {
		c, err := ln.Accept()
		if err != nil {
			done <- err
			return
		}
		defer c.Close()
		c.SetDeadline(time.Now().Add(3 * time.Second))
		wire := make([]byte, len("fixture-token")+1+7+4)
		_, err = io.ReadFull(c, wire)
		expected := append([]byte("fixture-token"), []byte{1, 1, 1, 2, 3, 4, 0, 80, 'p', 'i', 'n', 'g'}...)
		if err == nil && !bytes.Equal(wire, expected) {
			err = io.ErrUnexpectedEOF
		}
		if err == nil {
			_, err = c.Write([]byte("pong"))
		}
		done <- err
	}()
	o, err := oppa.NewOutbound(context.Background(), nil, log.NewNOPFactory().Logger(), "fixture", oppa.Options{ServerOptions: option.ServerOptions{Server: "127.0.0.1", ServerPort: uint16(port)}, Password: "fixture-token", OutboundTLSOptionsContainer: option.OutboundTLSOptionsContainer{TLS: &option.OutboundTLSOptions{Enabled: true, Insecure: true}}})
	if err != nil {
		t.Fatal(err)
	}
	c, err := o.DialContext(context.Background(), "tcp", M.ParseSocksaddr("1.2.3.4:80"))
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	c.SetDeadline(time.Now().Add(3 * time.Second))
	if _, err = c.Write([]byte("ping")); err != nil {
		t.Fatal(err)
	}
	var reply [4]byte
	if _, err = io.ReadFull(c, reply[:]); err != nil || string(reply[:]) != "pong" {
		t.Fatalf("bad reply %v", err)
	}
	if err = <-done; err != nil {
		t.Fatal(err)
	}
}
