package libcore

import (
	"bufio"
	"context"
	"crypto/tls"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	anytls "github.com/anytls/sing-anytls"
	"github.com/anytls/sing-anytls/padding"
	"github.com/sagernet/sing-box/log"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
)

const trafficHost = "active-probe.invalid:80" // only our AnyTLS peer can answer

// The peer speaks TLS, AnyTLS and HTTP; it never resolves or connects to the internet.
type trafficPeer struct {
	ln                 net.Listener
	mu                 sync.Mutex
	online             bool
	conns              map[*trafficPath]struct{}
	workers            sync.WaitGroup
	accepted, requests atomic.Int32
}

type trafficPath struct {
	net.Conn
	blackhole atomic.Bool
}

func (p *trafficPath) Read(b []byte) (int, error) {
	for {
		n, err := p.Conn.Read(b)
		if err != nil || !p.blackhole.Load() {
			return n, err
		}
		// Drop data on an old path without FIN/RST: unlike a refused fresh dial,
		// this leaves the client's socket open until timeout or explicit reset.
	}
}

func newTrafficPeer(t *testing.T) *trafficPeer {
	t.Helper()
	cert := httptest.NewTLSServer(nil)
	serverTLS := &tls.Config{Certificates: cert.TLS.Certificates}
	cert.Close()
	ln, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	p := &trafficPeer{ln: ln, online: true, conns: make(map[*trafficPath]struct{})}
	srv, err := anytls.NewService(anytls.ServiceConfig{Users: []anytls.User{{Name: "fixture", Password: "fixture"}}, PaddingScheme: padding.DefaultPaddingScheme, Handler: p, Logger: log.NewNOPFactory().Logger()})
	if err != nil {
		ln.Close()
		t.Fatal(err)
	}
	p.workers.Add(1)
	go func() {
		defer p.workers.Done()
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			path := &trafficPath{Conn: c}
			p.mu.Lock()
			if !p.online {
				p.mu.Unlock()
				c.Close()
				continue
			}
			p.conns[path] = struct{}{}
			p.accepted.Add(1)
			p.workers.Add(1)
			p.mu.Unlock()
			go func() {
				defer p.workers.Done()
				defer func() { path.Close(); p.mu.Lock(); delete(p.conns, path); p.mu.Unlock() }()
				_ = srv.NewConnection(context.Background(), tls.Server(path, serverTLS), M.SocksaddrFromNet(c.RemoteAddr()), nil)
			}()
		}
	}()
	t.Cleanup(func() { ln.Close(); p.setOnline(false); p.workers.Wait() })
	return p
}

func (p *trafficPeer) setOnline(online bool) {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.online = online
	if !online {
		for path := range p.conns {
			path.Close()
		}
	}
}

func (p *trafficPeer) NewConnectionEx(_ context.Context, c net.Conn, _, dst M.Socksaddr, _ N.CloseHandlerFunc) {
	defer c.Close()
	if dst.String() != trafficHost {
		return
	}
	if err := N.ReportHandshakeSuccess(c); err != nil {
		return
	}
	r := bufio.NewReader(c)
	for {
		req, err := http.ReadRequest(r)
		if err != nil {
			return
		}
		req.Body.Close()
		if req.Method != "GET" || req.URL.Path != "/probe" {
			return
		}
		p.requests.Add(1)
		if _, err = io.WriteString(c, "HTTP/1.1 204 No Content\r\n\r\n"); err != nil {
			return
		}
	}
}

func activeTrafficBox(t *testing.T, peers ...*trafficPeer) *BoxInstance {
	t.Helper()
	outs := `{"type":"selector","tag":"proxy","outbounds":["node0"],"default":"node0"}`
	for i, p := range peers {
		outs += fmt.Sprintf(`,{"type":"anytls","tag":"node%d","server":"127.0.0.1","server_port":%d,"password":"fixture","tls":{"enabled":true,"insecure":true}}`, i, p.ln.Addr().(*net.TCPAddr).Port)
	}
	b, err := NewSingBoxInstance(`{"log":{"disabled":true},"outbounds":[`+outs+`]}`, nil)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { b.Close() })
	if err = b.Start(); err != nil {
		t.Fatal(err)
	}
	return b
}

func probeTraffic(b *BoxInstance, budget int32) error {
	_, err := UrlTest(b, "http://"+trafficHost+"/probe", budget)
	return err
}

func TestActiveURLTestSameNodeRecovery(t *testing.T) {
	a, b := newTrafficPeer(t), newTrafficPeer(t)
	box := activeTrafficBox(t, a, b)
	if err := probeTraffic(box, 2500); err != nil {
		t.Fatal(err)
	}
	if a.requests.Load() != 2 || b.requests.Load() != 0 {
		t.Fatal("probe missed selected node")
	}
	// An independent live stream through B on the *same* Box isolates an A outage
	// from a frozen core. Never switch the selected node and never reset the Box.
	other, _ := box.Outbound().Outbound("node1")
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	c, err := other.DialContext(ctx, "tcp", M.ParseSocksaddr(trafficHost))
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	r := bufio.NewReader(c)
	checkB := func() {
		t.Helper()
		c.SetDeadline(time.Now().Add(2 * time.Second))
		if _, err := io.WriteString(c, "GET /probe HTTP/1.1\r\nHost: "+trafficHost+"\r\n\r\n"); err != nil {
			t.Fatal(err)
		}
		resp, err := http.ReadResponse(r, nil)
		if err != nil {
			t.Fatal(err)
		}
		resp.Body.Close()
		if resp.StatusCode != 204 {
			t.Fatal(resp.Status)
		}
	}
	checkB()
	a.setOnline(false)
	if err := probeTraffic(box, 750); err == nil {
		t.Fatal("A succeeded during outage")
	}
	checkB()
	a.setOnline(true)
	if err := probeTraffic(box, 2500); err != nil {
		t.Fatalf("first new probe to restored A: %v", err)
	}
	checkB()
	if a.requests.Load() != 4 || b.requests.Load() != 3 || b.accepted.Load() != 1 {
		t.Fatalf("A/B requests=%d/%d, B physical connections=%d", a.requests.Load(), b.requests.Load(), b.accepted.Load())
	}
}

func TestIndependentControlURLTestEscapesHalfOpenOutbound(t *testing.T) {
	a := newTrafficPeer(t)
	box := activeTrafficBox(t, a)
	box.SetAsMain()
	if err := probeTraffic(box, 2500); err != nil {
		t.Fatal(err)
	}
	// Leave the VPN's already-established session half-open. Control probes
	// must use their own core, not reset the shared VPN or inherit its pool.
	a.mu.Lock()
	for path := range a.conns {
		path.blackhole.Store(true)
	}
	a.mu.Unlock()
	before := a.accepted.Load()
	if got := box.MeasureControlLatency("http://"+trafficHost+"/probe", 250, NewLatencyCancellation()); got != ControlProbeTimeout {
		t.Fatalf("control probe during blackhole = %d, want timeout", got)
	}
	probeConfig := fmt.Sprintf(`{"log":{"disabled":true},"outbounds":[{"type":"anytls","tag":"proxy","server":"127.0.0.1","server_port":%d,"password":"fixture","tls":{"enabled":true,"insecure":true}}]}`, a.ln.Addr().(*net.TCPAddr).Port)
	for attempt := 0; attempt < 2; attempt++ {
		probe, err := NewTestSingBoxInstanceCancellable(probeConfig, nil, NewLatencyCancellation())
		if err != nil {
			t.Fatal(err)
		}
		if err = probe.Start(); err != nil {
			probe.Close()
			t.Fatal(err)
		}
		result := probe.MeasureControlLatency("http://"+trafficHost+"/probe", 2500, NewLatencyCancellation())
		probe.Close()
		if result < 0 {
			t.Fatalf("fresh independent probe %d returned %d", attempt, result)
		}
		mainInstanceAccess.RLock()
		stillMain := mainInstance == box
		mainInstanceAccess.RUnlock()
		if !stillMain || !box.probeReady.Load() {
			t.Fatal("temporary probe replaced or stopped VPN core")
		}
	}
	if a.accepted.Load() != before+2 {
		t.Fatal("independent probes did not each own a fresh session")
	}
}

func TestActiveURLTestResetDiscardsHalfOpenAnyTLS(t *testing.T) {
	a := newTrafficPeer(t)
	box := activeTrafficBox(t, a)
	if err := probeTraffic(box, 2500); err != nil {
		t.Fatal(err)
	}
	a.mu.Lock()
	for path := range a.conns {
		path.blackhole.Store(true)
	}
	a.mu.Unlock()
	before := a.accepted.Load()
	if err := probeTraffic(box, 300); err == nil {
		t.Fatal("blackholed old session unexpectedly answered")
	}
	if a.accepted.Load() != before {
		t.Fatal("did not exercise the idle AnyTLS session")
	}
	box.Network().ResetNetwork(context.Background()) // only for an explicit physical network change
	if err := probeTraffic(box, 2500); err != nil {
		t.Fatalf("first new probe after network reset: %v", err)
	}
	if a.accepted.Load() <= before || a.requests.Load() != 4 {
		t.Fatalf("no traffic on fresh physical session: accepted=%d requests=%d", a.accepted.Load(), a.requests.Load())
	}
}

// Android checks whether its Box handle was initialized; another goroutine can
// still close that same handle before the binder call reaches Go.
func TestActiveURLTestRefusesStaleHandle(t *testing.T) {
	var hits atomic.Int32
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { hits.Add(1); w.WriteHeader(http.StatusNoContent) }))
	defer server.Close()
	box, err := NewSingBoxInstance(`{"log":{"disabled":true},"outbounds":[{"type":"direct","tag":"proxy"}]}`, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer box.Close()
	if err = box.Start(); err != nil {
		t.Fatal(err)
	}
	if _, err = UrlTest(box, server.URL, 1000); err != nil {
		t.Fatal(err)
	}
	if err = box.Close(); err != nil {
		t.Fatal(err)
	}
	for _, handle := range []*BoxInstance{box, {}} {
		if _, err = UrlTest(handle, server.URL, 1000); err == nil {
			t.Errorf("non-running Box returned a successful latency")
		}
	}
	if got := hits.Load(); got != 2 {
		t.Fatalf("stale handles emitted %d HTTP requests", got-2)
	}
}

func TestActiveURLTestCloseCancelsPendingResponse(t *testing.T) {
	entered := make(chan struct{}, 1)
	release := make(chan struct{})
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		select {
		case entered <- struct{}{}:
		default:
		}
		select {
		case <-r.Context().Done():
		case <-release:
		}
	}))
	defer server.Close()
	defer close(release)
	b, err := NewSingBoxInstance(`{"log":{"disabled":true},"outbounds":[{"type":"direct","tag":"proxy"}]}`, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer b.Close()
	if err = b.Start(); err != nil {
		t.Fatal(err)
	}
	result := make(chan error, 1)
	go func() { _, e := UrlTest(b, server.URL, 15000); result <- e }()
	select {
	case <-entered:
	case <-time.After(3 * time.Second):
		t.Fatal("request never reached fixture")
	}
	if err = b.Close(); err != nil {
		t.Fatal(err)
	}
	select {
	case err = <-result:
		if err == nil {
			t.Fatal("closed core returned success")
		}
	case <-time.After(2 * time.Second):
		t.Fatal("in-flight probe outlived Box.Close")
	}
}
