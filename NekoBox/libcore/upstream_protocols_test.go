package libcore

import "testing"

func TestUpstream1149ProtocolRegistry(t *testing.T) {
	endpoints := nekoboxAndroidEndpointRegistry()
	for _, kind := range []string{"openconnect", "openvpn-client", "openvpn-server"} {
		if _, ok := endpoints.CreateOptions(kind); !ok {
			t.Fatalf("missing endpoint: %s", kind)
		}
	}
	dns := nekoboxAndroidDNSTransportRegistry(nil)
	for _, kind := range []string{"openconnect", "openvpn"} {
		if _, ok := dns.CreateOptions(kind); !ok {
			t.Fatalf("missing DNS transport: %s", kind)
		}
	}
}
