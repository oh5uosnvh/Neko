package libcore

import (
	"context"
	"io"
	"strings"
	"testing"

	box "github.com/sagernet/sing-box"
	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/include"
	"github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
)

func TestMGProductionRegistryDecodeConstructLifecycle(t *testing.T) {
	fixtures := []string{
		`{"type":"anytls","password":"` + strings.Repeat("ab", 32) + `#SL","tls":{"enabled":true,"server_name":"fixture.invalid"}}`,
		`{"type":"shadowsocks","method":"chacha20-ietf-poly1305","password":"fixture-token#viewTurbo"}`,
		`{"type":"trojan","password":"fixture-token#fastup","mpw":"fixture-magic"}`,
		`{"type":"oppa","password":"fixture-token","tls":{"enabled":true,"server_name":"fixture.invalid"}}`,
		`{"type":"vless","uuid":"00112233-4455-6677-8899-aabbccddeeff#x365"}`,
		`{"type":"vless","uuid":"00112233-4455-6677-8899-aabbccddeeff#x365","transport":{"type":"xhttp","path":"/fixture","mode":"packet-up","no_sse_header":true,"x_padding_bytes":"32-64","headers":{"X-Fixture":"preserved"}}}`,
		`{"type":"xhttp","password":"fixture-key","sess":"` + strings.Repeat("aa", 68) + `","auth":"01020304"}`,
		`{"type":"ninja","method":"aes-128-gcm","password":"fixture-user","node_password":"fixture-node","network":"tcp","pass":true,"pass_options":{"password":"fixture-pass"}}`,
		`{"type":"anytls","password":"ordinary","tls":{"enabled":true,"server_name":"fixture.invalid"}}`,
		`{"type":"shadowsocks","method":"aes-128-gcm","password":"ordinary"}`,
		`{"type":"trojan","password":"ordinary"}`,
		`{"type":"vless","uuid":"00112233-4455-6677-8899-aabbccddeeff"}`,
	}
	for _, mode := range []string{"production-libcore", "sing-box-include"} {
		t.Run(mode, func(t *testing.T) {
			r := nekoboxAndroidOutboundRegistry()
			if mode == "sing-box-include" {
				r = include.OutboundRegistry()
			}
			ctx := box.Context(context.Background(), nekoboxAndroidInboundRegistry(), r, nekoboxAndroidEndpointRegistry(), nekoboxAndroidDNSTransportRegistry(nil), nekoboxAndroidServiceRegistry(), nekoboxAndroidCertificateProviderRegistry())
			for _, fixture := range fixtures {
				// Only synthetic credentials and loopback servers enter this fixture.
				fixture = `{"server":"127.0.0.1","server_port":443,` + fixture[1:]
				var options option.Options
				if err := options.UnmarshalJSONContext(ctx, []byte(`{"outbounds":[`+fixture+`]}`)); err != nil {
					t.Fatal(err)
				}
				o := options.Outbounds[0]
				ob, err := r.CreateOutbound(ctx, nil, log.NewNOPFactory().Logger(), "fixture", o.Type, o.Options)
				if err != nil {
					t.Fatalf("%s: %v", o.Type, err)
				}
				if lifecycle, ok := ob.(adapter.Lifecycle); ok {
					scope := adapter.NewScope(ctx, log.NewNOPFactory().Logger())
					t.Cleanup(func() { if err := scope.Close(); err != nil { t.Error(err) } })
					for _, stage := range adapter.ListStartStages {
						if err = scope.Start(o.Type, lifecycle, stage); err != nil {
							t.Fatal(err)
						}
					}
				}
				if closer, ok := ob.(io.Closer); ok {
					if err := closer.Close(); err != nil {
						t.Fatal(err)
					}
				}
			}
		})
	}
}
