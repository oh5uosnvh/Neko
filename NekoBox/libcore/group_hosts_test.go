package libcore

import (
	"context"
	"testing"
	"time"

	mDNS "github.com/miekg/dns"
	box "github.com/sagernet/sing-box"
	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing/service"
)

// A full production-registry New/Start/Close test, complementary to App-generated
// connection/test fixture decoding (which retains Android TUN schema).
func TestGroupHostsProductionRegistryStartAndIsolatedQueries(t *testing.T) {
	config := `{"log":{"disabled":true},"dns":{"servers":[
        {"type":"local","tag":"dns-direct"},
        {"type":"neko-policy","tag":"group-a","fallback":["dns-direct"],"hosts":{"node.example":["alias.example"],"alias.example":["192.0.2.1","192.0.2.2"],"+.wild.example":["2001:db8::1"]}},
        {"type":"neko-policy","tag":"group-b","fallback":["dns-direct"],"hosts":{"node.example":["192.0.2.3"]}}
        ],"final":"group-a"},"outbounds":[{"type":"direct","tag":"direct"}],"route":{"final":"direct","default_domain_resolver":"group-a"}}`
	ctx := box.Context(context.Background(), nekoboxAndroidInboundRegistry(), nekoboxAndroidOutboundRegistry(), nekoboxAndroidEndpointRegistry(), nekoboxAndroidDNSTransportRegistry(testNodeLocal{answerIPv4: "192.0.2.99"}), nekoboxAndroidServiceRegistry(), nekoboxAndroidCertificateProviderRegistry())
	options, err := decodeLegacyDNSConfig(ctx, config)
	if err != nil {
		t.Fatal(err)
	}
	instance, err := box.New(box.Options{Context: ctx, Options: options})
	if err != nil {
		t.Fatal(err)
	}
	defer instance.Close()
	if err = instance.Start(); err != nil {
		t.Fatal(err)
	}
	router := service.FromContext[adapter.DNSRouter](ctx)
	manager := service.FromContext[adapter.DNSTransportManager](ctx)
	ctx, cancel := context.WithTimeout(ctx, 3*time.Second)
	defer cancel()
	cases := []struct {
		tag, name string
		typ       uint16
		want      []string
	}{
		{"group-a", "node.example.", mDNS.TypeA, []string{"192.0.2.1", "192.0.2.2"}},
		{"group-b", "node.example.", mDNS.TypeA, []string{"192.0.2.3"}},
		{"group-a", "deep.wild.example.", mDNS.TypeAAAA, []string{"2001:db8::1"}},
	}
	for _, tc := range cases {
		transport, ok := manager.Transport(tc.tag)
		if !ok {
			t.Fatal("resolver missing")
		}
		response, err := router.Exchange(ctx, new(mDNS.Msg).SetQuestion(tc.name, tc.typ), adapter.DNSQueryOptions{Transport: transport})
		if err != nil {
			t.Fatal(err)
		}
		var got []string
		for _, rr := range response.Answer {
			switch v := rr.(type) {
			case *mDNS.A:
				got = append(got, v.A.String())
			case *mDNS.AAAA:
				got = append(got, v.AAAA.String())
			}
		}
		if len(got) != len(tc.want) {
			t.Fatalf("%s: %v", tc.tag, got)
		}
		for i := range got {
			if got[i] != tc.want[i] {
				t.Fatalf("%s: %v", tc.tag, got)
			}
		}
	}
}
