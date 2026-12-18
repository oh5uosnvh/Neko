package libcore

import (
	"context"
	"encoding/json"
	"strings"
	"testing"

	box "github.com/sagernet/sing-box"
	"github.com/sagernet/sing-box/include"
	"github.com/sagernet/sing-box/option"
)

func TestPrivateMarkersUseOnlyStandardRegistryTypes(t *testing.T) {
	for _, r := range []option.OutboundOptionsRegistry{nekoboxAndroidOutboundRegistry(), include.OutboundRegistry()} {
		for _, removed := range []string{"x365", "fastup"} {
			if _, found := r.CreateOptions(removed); found {
				t.Fatalf("legacy protocol still registered: %s", removed)
			}
		}
	}
	ctx := box.Context(context.Background(), nekoboxAndroidInboundRegistry(), nekoboxAndroidOutboundRegistry(), nekoboxAndroidEndpointRegistry(), nekoboxAndroidDNSTransportRegistry(nil), nekoboxAndroidServiceRegistry(), nekoboxAndroidCertificateProviderRegistry())
	for _, tc := range []struct{ input, want, marker string }{
		{`{"type":"x365","uuid":"fixture"}`, "vless", "#x365"},
		{`{"type":"x365","uuid":"fixture#X365"}`, "vless", "#x365"},
		{`{"type":"fastup","password":"fixture","mpw":"fixture-magic"}`, "trojan", "#fastup"},
		{`{"type":"trojan","password":"fixture#FASTUP","mpw":"fixture-magic"}`, "trojan", "#fastup"},
	} {
		var out option.Outbound
		if err := out.UnmarshalJSONContext(ctx, []byte(tc.input)); err != nil {
			t.Fatal(err)
		}
		if out.Type != tc.want {
			t.Fatalf("type: %s", out.Type)
		}
		switch o := out.Options.(type) {
		case *option.VLESSOutboundOptions:
			if strings.Count(strings.ToLower(o.UUID), tc.marker) != 1 {
				t.Fatal("UUID marker missing or duplicated")
			}
		case *option.TrojanOutboundOptions:
			if o.Mpw != "fixture-magic" || strings.Count(strings.ToLower(o.Password), tc.marker) != 1 {
				t.Fatal("mpw or marker lost")
			}
		default:
			t.Fatal("nonstandard option type")
		}
		encoded, err := out.MarshalJSONContext(ctx)
		if err != nil {
			t.Fatal(err)
		}
		var emitted struct {
			Type string `json:"type"`
		}
		if err := json.Unmarshal(encoded, &emitted); err != nil {
			t.Fatal(err)
		}
		if emitted.Type != tc.want {
			t.Fatalf("legacy output type: %s", emitted.Type)
		}
	}
}
