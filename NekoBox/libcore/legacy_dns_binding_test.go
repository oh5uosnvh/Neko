package libcore

import (
	"context"
	"net/netip"
	"testing"

	"github.com/sagernet/sing-box/constant"
	"github.com/sagernet/sing-box/dns"
	"github.com/sagernet/sing-box/dns/transport"
	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing/service"
)

func TestLegacyDNSBindsDefaultOutboundAndPreservesIndependentStrategies(t *testing.T) {
	registry := dns.NewTransportRegistry()
	transport.RegisterHTTPS(registry)
	transport.RegisterUDP(registry)
	ctx := service.ContextWith[option.DNSTransportOptionsRegistry](context.Background(), registry)
	cfg := `{"dns":{"servers":[{"address":"https://resolver.example/dns-query","tag":"remote","address_resolver":"bootstrap","address_strategy":"ipv4_only","strategy":"prefer_ipv6","client_subnet":"192.0.2.0/24"},{"tag":"bootstrap","type":"udp","server":"192.0.2.53"}]},"route":{"final":"proxy"}}`
	parsed, err := decodeLegacyDNSConfig(ctx, cfg)
	if err != nil {
		t.Fatal(err)
	}
	remote := parsed.DNS.Servers[0].Options.(*option.RemoteHTTPSDNSServerOptions)
	if !remote.LegacyDNSDialer || remote.Detour != "proxy" || remote.DomainResolver.Server != "bootstrap" || remote.DomainResolver.Strategy != option.DomainStrategy(constant.DomainStrategyIPv4Only) || remote.LegacyDNSDialerStrategy != option.DomainStrategy(constant.DomainStrategyPreferIPv6) || remote.LegacyDNSDialerClientSubnet != netip.MustParsePrefix("192.0.2.0/24") {
		t.Fatalf("legacy settings: %+v", remote)
	}
	typed := parsed.DNS.Servers[1].Options.(*option.RemoteDNSServerOptions)
	if typed.LegacyDNSDialer || typed.Detour != "" {
		t.Fatal("typed sibling inherited legacy detour", typed)
	}
}
