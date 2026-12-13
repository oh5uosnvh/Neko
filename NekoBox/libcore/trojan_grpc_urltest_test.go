package libcore

import (
	"bufio"
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"encoding/pem"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"sync/atomic"
	"testing"

	wire "github.com/sagernet/sing-box/transport/v2raygrpc"
	M "github.com/sagernet/sing/common/metadata"
	"google.golang.org/grpc"
)

// Independent grpc-go server: authenticate the Trojan TCP command and answer
// the two RTT samples inside its stream. Never dial or resolve the destination.
const probeGRPCHost = "rtt-fixture.invalid:80"

type probeGRPCPeer struct {
	wire.UnimplementedGunServiceServer
	hits atomic.Int32
}

type probeHunkReader struct {
	s      wire.GunService_TunServer
	buffer bytes.Reader
}

func (r *probeHunkReader) Read(p []byte) (int, error) {
	for r.buffer.Len() == 0 {
		h, err := r.s.Recv()
		if err != nil {
			return 0, err
		}
		r.buffer.Reset(h.Data)
	}
	return r.buffer.Read(p)
}

func (p *probeGRPCPeer) Tun(s wire.GunService_TunServer) error {
	r := bufio.NewReader(&probeHunkReader{s: s})
	key := sha256.Sum224([]byte("fixture-only"))
	line, err := r.ReadString('\n')
	if err != nil {
		return err
	}
	if line != hex.EncodeToString(key[:])+"\r\n" {
		return fmt.Errorf("bad synthetic Trojan auth")
	}
	cmd, err := r.ReadByte()
	if err != nil {
		return err
	}
	if cmd != 1 {
		return fmt.Errorf("expected Trojan CONNECT")
	}
	addr, err := M.SocksaddrSerializer.ReadAddrPort(r)
	if err != nil {
		return err
	}
	if addr.String() != probeGRPCHost {
		return fmt.Errorf("unexpected probe destination")
	}
	line, err = r.ReadString('\n')
	if err != nil {
		return err
	}
	if line != "\r\n" {
		return fmt.Errorf("missing Trojan separator")
	}
	for {
		req, err := http.ReadRequest(r)
		if err == io.EOF {
			return nil
		}
		if err != nil {
			return err
		}
		req.Body.Close()
		if req.Method != "GET" || req.Host != probeGRPCHost || req.URL.Path != "/generate_204" {
			return fmt.Errorf("unexpected RTT request")
		}
		p.hits.Add(1)
		if err = s.Send(&wire.Hunk{Data: []byte("HTTP/1.1 204 No Content\r\n\r\n")}); err != nil {
			return err
		}
	}
}

func TestEphemeralTrojanGRPCURLTest(t *testing.T) {
	const svc = "synthetic.rtt"
	peer := new(probeGRPCPeer)
	server := grpc.NewServer()
	wire.RegisterGunServiceCustomNameServer(server, peer, svc)
	ts := httptest.NewUnstartedServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.TLS == nil || r.TLS.NegotiatedProtocol != "h2" || r.TLS.ServerName != "probe.example.com" || r.URL.Path != "/"+svc+"/Tun" {
			http.Error(w, "wrong transport", http.StatusBadRequest)
			return
		}
		server.ServeHTTP(w, r)
	}))
	ts.EnableHTTP2 = true
	ts.StartTLS()
	defer ts.Close()
	defer server.Stop()
	ca := pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: ts.Certificate().Raw})
	config := fmt.Sprintf(`{"log":{"disabled":true},"outbounds":[{"type":"trojan","tag":"proxy","server":"127.0.0.1","server_port":%d,"password":"fixture-only","tls":{"enabled":true,"server_name":"probe.example.com","certificate":%q},"transport":{"type":"grpc","service_name":%q}}]}`, ts.Listener.Addr().(*net.TCPAddr).Port, string(ca), svc)
	cancel := NewLatencyCancellation()
	defer cancel.Cancel()
	box, err := NewTestSingBoxInstanceCancellable(config, nil, cancel)
	if err != nil {
		t.Fatal(err)
	}
	defer box.Close()
	if err = box.Start(); err != nil {
		t.Fatal(err)
	}
	if _, err = UrlTestCancellable(box, "http://"+probeGRPCHost+"/generate_204", 3500, cancel); err != nil {
		t.Fatalf("probe failed (peer HTTP hits=%d): %v", peer.hits.Load(), err)
	}
	if hits := peer.hits.Load(); hits != 2 {
		t.Fatalf("peer HTTP hits=%d, want 2", hits)
	}
}
