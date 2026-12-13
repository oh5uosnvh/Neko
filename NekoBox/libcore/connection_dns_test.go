package libcore

import (
	"context"
	"encoding/pem"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"net/netip"
	"sync/atomic"
	"testing"
	"time"

	mDNS "github.com/miekg/dns"
	"github.com/sagernet/sing-box/adapter"
)

// Use the relevant generated tags with loopback transports. This exercises the production
// registry and runtime DNS rules without a real Android TUN or an external resolver.
func TestConnectionDNSFinalFallbackAndNodeScope(t *testing.T) {
	var knownCalls, primaryCalls, backupCalls atomic.Int32
	newDoH := func(calls *atomic.Int32, ip string, rcode int) *httptest.Server {
		s := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			calls.Add(1)
			request := new(mDNS.Msg)
			payload, err := io.ReadAll(r.Body)
			if err != nil || request.Unpack(payload) != nil || len(request.Question) != 1 {
				http.Error(w, "bad query", http.StatusBadRequest)
				return
			}
			response := new(mDNS.Msg).SetReply(request)
			response.Rcode = rcode
			if ip != "" && request.Question[0].Qtype == mDNS.TypeA {
				response.Answer = append(response.Answer, &mDNS.A{
					Hdr: mDNS.RR_Header{Name: request.Question[0].Name, Rrtype: mDNS.TypeA, Class: mDNS.ClassINET, Ttl: 30},
					A:   net.ParseIP(ip),
				})
			}
			wire, err := response.Pack()
			if err != nil {
				http.Error(w, "bad response", http.StatusInternalServerError)
				return
			}
			w.Header().Set("Content-Type", "application/dns-message")
			_, _ = w.Write(wire)
		}))
		t.Cleanup(s.Close)
		return s
	}
	private := newDoH(&knownCalls, "192.0.2.30", mDNS.RcodeSuccess)
	primary := newDoH(&primaryCalls, "", mDNS.RcodeServerFailure)
	backup := newDoH(&backupCalls, "192.0.2.31", mDNS.RcodeSuccess)
	port := func(server *httptest.Server) int { return server.Listener.Addr().(*net.TCPAddr).Port }
	cert := pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: primary.Certificate().Raw})
	config := fmt.Sprintf(`{
		"log":{"disabled":true}, "certificate":{"certificate":%q},
		"dns":{"final":"dns-remote","servers":[
			{"type":"local","tag":"dns-direct"},
			{"type":"https","tag":"dns-group-7","server":"127.0.0.1","server_port":%d},
			{"type":"https","tag":"dns-remote-1","server":"127.0.0.1","server_port":%d,"detour":"proxy"},
			{"type":"https","tag":"dns-remote-2","server":"127.0.0.1","server_port":%d,"detour":"proxy"},
			{"type":"fallback","tag":"dns-remote","servers":["dns-remote-1","dns-remote-2"]},
			{"type":"fakeip","tag":"dns-fake","inet4_range":"198.18.0.0/15","inet6_range":"fc00::/18"}
		],"rules":[
			{"domain":["node.example"],"action":"route","server":"dns-group-7"},
			{"inbound":["tun-in"],"query_type":["A","AAAA"],"action":"route","server":"dns-fake"}
		]},
		"outbounds":[{"type":"direct","tag":"proxy","connect_timeout":"1s"}],
		"route":{"final":"proxy","default_domain_resolver":"dns-direct"}
	}`, cert, port(private), port(primary), port(backup))
	instance, err := NewTestSingBoxInstance(config, testNodeLocal{answerIPv4: "192.0.2.32"})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = instance.Close() })
	if err := instance.Start(); err != nil {
		t.Fatal(err)
	}
	query := func(name, inbound string, rr uint16) mDNS.RR {
		t.Helper()
		ctx, cancel := context.WithTimeout(context.Background(), 4*time.Second)
		defer cancel()
		ctx = adapter.WithContext(ctx, &adapter.InboundContext{Inbound: inbound})
		message := new(mDNS.Msg).SetQuestion(mDNS.Fqdn(name), rr)
		response, err := instance.dnsRouter.Exchange(ctx, message, adapter.DNSQueryOptions{})
		if err != nil || response == nil || response.Rcode != mDNS.RcodeSuccess || len(response.Answer) != 1 {
			t.Fatalf("DNS query %s/%d via %s failed: %v; response: %v", name, rr, inbound, err, response)
		}
		return response.Answer[0]
	}
	if got := query("node.example", "tun-in", mDNS.TypeA).(*mDNS.A).A.String(); got != "192.0.2.30" {
		t.Fatalf("node rule answer: %s", got)
	}
	fake := query("site.example", "tun-in", mDNS.TypeAAAA).(*mDNS.AAAA)
	addr, ok := netip.AddrFromSlice(fake.AAAA)
	if !ok || !netip.MustParsePrefix("fc00::/18").Contains(addr) {
		t.Fatalf("FakeIP AAAA outside pool: %v", fake)
	}
	if primaryCalls.Load() != 0 || backupCalls.Load() != 0 || knownCalls.Load() != 1 {
		t.Fatal("node/FakeIP queries escaped their DNS rules")
	}
	if got := query("site.example", "mixed-in", mDNS.TypeA).(*mDNS.A).A.String(); got != "192.0.2.31" {
		t.Fatalf("remote fallback answer: %s", got)
	}
	if primaryCalls.Load() != 1 || backupCalls.Load() != 1 || knownCalls.Load() != 1 {
		t.Fatal("final DNS did not use only the configured remote pair")
	}
}
