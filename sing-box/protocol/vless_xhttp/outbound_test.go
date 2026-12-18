package vless_xhttp

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
	M "github.com/sagernet/sing/common/metadata"
	"io"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"
)

func TestFlatOptionsAndActualVLESSOverH2(t *testing.T) {
	received := make(chan []byte, 1)
	s := httptest.NewUnstartedServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.ProtoMajor != 2 || r.Method != "POST" || r.Header.Get("X-Test") != "preserved" || r.URL.Path != "/fixture/" {
			http.Error(w, "bad request", 400)
			return
		}
		w.WriteHeader(200)
		w.(http.Flusher).Flush()
		wire := make([]byte, 30)
		_, e := io.ReadFull(r.Body, wire)
		if e != nil {
			return
		}
		received <- wire
		w.Write([]byte{0, 0, 'o', 'k'})
		w.(http.Flusher).Flush()
	}))
	s.EnableHTTP2 = true
	s.StartTLS()
	defer s.Close()
	pin := sha256.Sum256(s.Certificate().Raw)
	var opts option.VlessXHTTPOutboundOptions
	if e := json.Unmarshal([]byte(`{"uuid":"00112233-4455-6677-8899-aabbccddeeff","tls":true,"server_name":"fixture.invalid","xhttp_path":"/fixture/","xhttp_mode":"stream-one","alpn":["h2"],"udp":true,"xhttp_extra":"{\"headers\":{\"X-Test\":\"preserved\"},\"noSSEHeader\":true,\"xPaddingBytes\":\"32-64\",\"xmux\":{\"maxConnections\":1}}"}`), &opts); e != nil {
		t.Fatal(e)
	}
	opts.Server = "127.0.0.1"
	opts.ServerPort = M.SocksaddrFromNet(s.Listener.Addr()).Port
	opts.Fingerprint = hex.EncodeToString(pin[:])
	cfg, e := native(opts)
	if e != nil {
		t.Fatal(e)
	}
	x := cfg.Transport.XHTTPOptions
	if !x.NoSSEHeader || x.XPaddingBytes.From != 32 || x.XPaddingBytes.To != 64 || x.Xmux.MaxConnections.To != 1 {
		t.Fatal("lost XHTTP extra")
	}
	ctx, cancel := context.WithTimeout(context.Background(), 4*time.Second)
	defer cancel()
	ob, e := NewOutbound(ctx, nil, log.NewNOPFactory().Logger(), "fixture", opts)
	if e != nil {
		t.Fatal(e)
	}
	scope := adapter.NewScope(ctx, log.NewNOPFactory().Logger())
	defer func() {
		if err := scope.Close(); err != nil {
			t.Error(err)
		}
	}()
	for _, stage := range adapter.ListStartStages {
		if err := scope.Start("fixture", ob.(adapter.Lifecycle), stage); err != nil {
			t.Fatal(err)
		}
	}
	c, e := ob.DialContext(ctx, "tcp", M.ParseSocksaddr("1.2.3.4:443"))
	if e != nil {
		t.Fatal(e)
	}
	defer c.Close()
	if _, e = c.Write([]byte("ping")); e != nil {
		t.Fatal(e)
	}
	select {
	case wire := <-received:
		want, _ := hex.DecodeString("0000112233445566778899aabbccddeeff000101bb010102030470696e67")
		if !bytes.Equal(wire, want) {
			t.Fatalf("wire: %x", wire)
		}
	case <-ctx.Done():
		t.Fatal(ctx.Err())
	}
	var b [2]byte
	if _, e = io.ReadFull(c, b[:]); e != nil || string(b[:]) != "ok" {
		t.Fatalf("response %q %v", b, e)
	}
}
func TestUnknownExtraIsNotIgnored(t *testing.T) {
	_, err := native(option.VlessXHTTPOutboundOptions{XHTTPExtra: `{"notImplemented":true}`})
	if err == nil {
		t.Fatal("lost option")
	}
}
