package juicity

import (
	"context"
	"encoding/base64"
	"encoding/hex"
	"strings"
	"testing"

	"github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
)

func TestJuicityPinAndCongestionContract(t *testing.T) {
	digest := certChainHash([][]byte{[]byte("fixture-certificate")})
	pin := base64.RawURLEncoding.EncodeToString(digest)
	for _, input := range []string{pin, hex.EncodeToString(digest)} {
		got, err := decodeCertSha256(input)
		if err != nil || hex.EncodeToString(got) != hex.EncodeToString(digest) {
			t.Fatalf("decode digest: %v", err)
		}
	}
	for _, tc := range []struct{ cc, pin, wantError string }{{"bbr", pin, ""}, {"", strings.Repeat("A", 64), ""}, {"bbr", "AAAA", "invalid 32-byte"}, {"cubic", pin, ""}, {"new_reno", pin, ""}, {"unknown", pin, "congestion_control"}} {
		opts := JuicityOutboundOptions{UUID: "00112233-4455-6677-8899-aabbccddeeff", Password: "fixture", ServerOptions: option.ServerOptions{Server: "127.0.0.1", ServerPort: 443}, OutboundTLSOptionsContainer: option.OutboundTLSOptionsContainer{TLS: &option.OutboundTLSOptions{Enabled: true}}, CongestionControl: tc.cc, PinCertSha256: tc.pin}
		ob, err := NewOutbound(context.Background(), nil, log.NewNOPFactory().Logger(), "fixture", opts)
		if tc.wantError != "" {
			if err == nil || !strings.Contains(err.Error(), tc.wantError) {
				t.Fatalf("%q: %v", tc.cc, err)
			}
			continue
		}
		if err != nil {
			t.Fatal(err)
		}
		if err := ob.(*Outbound).Close(); err != nil {
			t.Fatal(err)
		}
	}
}
