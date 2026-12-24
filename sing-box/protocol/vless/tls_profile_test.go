package vless

import (
	"testing"

	"github.com/sagernet/sing-box/option"
)

func TestVlessRealityVisionChromeProfile(t *testing.T) {
	for _, tc := range []struct {
		name, fingerprint, flow, transport, want string
		reality                                  bool
	}{
		{"native vision", "chrome", "xtls-rprx-vision", "", "chrome120", true},
		{"default fingerprint", "", "xtls-rprx-vision", "", "chrome120", true},
		{"explicit fingerprint", "edge", "xtls-rprx-vision", "", "edge", true},
		{"ordinary TLS", "chrome", "xtls-rprx-vision", "", "chrome", false},
		{"other flow", "chrome", "", "", "chrome", true},
		{"stream transport", "chrome", "xtls-rprx-vision", "grpc", "chrome", true},
	} {
		t.Run(tc.name, func(t *testing.T) {
			identity := &option.OutboundRealityOptions{Enabled: tc.reality, PublicKey: "fixture", ShortID: "0102"}
			original := &option.OutboundTLSOptions{Enabled: true, ServerName: "fixture.example", Reality: identity,
				UTLS: &option.OutboundUTLSOptions{Enabled: true, Fingerprint: tc.fingerprint}}
			options := option.VLESSOutboundOptions{
				Flow: tc.flow, OutboundTLSOptionsContainer: option.OutboundTLSOptionsContainer{TLS: original},
			}
			if tc.transport != "" {
				options.Transport = &option.V2RayTransportOptions{Type: tc.transport}
			}
			got := vlessTLSOptions(options)
			if got.UTLS.Fingerprint != tc.want || original.UTLS.Fingerprint != tc.fingerprint {
				t.Fatalf("fingerprint = %q, original = %q", got.UTLS.Fingerprint, original.UTLS.Fingerprint)
			}
			if got.Reality != identity || got.ServerName != original.ServerName || got.Insecure != original.Insecure {
				t.Fatal("compatibility mapping changed identity or verification")
			}
		})
	}
}
