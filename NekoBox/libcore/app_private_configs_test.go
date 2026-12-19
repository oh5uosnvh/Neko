package libcore

import (
	"context"
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"

	box "github.com/sagernet/sing-box"
	"github.com/sagernet/sing-box/option"
)

// CI sets NEKOPRO_FIXTURE_DIR after the App's actual buildConfig exporter runs.
// Absence is optional locally, but a configured empty/missing directory fails.
func TestAppGeneratedPrivateConfigs(t *testing.T) {
	dir := os.Getenv("NEKOPRO_FIXTURE_DIR")
	if dir == "" {
		t.Skip("App-generated fixture directory not supplied")
	}
	entries, err := os.ReadDir(dir)
	if err != nil {
		t.Fatal("cannot read configured App fixture directory")
	}
	ctx := box.Context(context.Background(), nekoboxAndroidInboundRegistry(), nekoboxAndroidOutboundRegistry(), nekoboxAndroidEndpointRegistry(), nekoboxAndroidDNSTransportRegistry(nil), nekoboxAndroidServiceRegistry(), nekoboxAndroidCertificateProviderRegistry())
	count := 0
	for _, entry := range entries {
		if entry.IsDir() || filepath.Ext(entry.Name()) != ".json" {
			continue
		}
		count++
		t.Run(entry.Name(), func(t *testing.T) {
			raw, err := os.ReadFile(filepath.Join(dir, entry.Name()))
			if err != nil || len(raw) == 0 {
				t.Fatal("empty or unreadable fixture")
			}
			var opts option.Options
			if err = opts.UnmarshalJSONContext(ctx, raw); err != nil {
				t.Fatalf("full App config decode: %v", err)
			}
			for _, out := range opts.Outbounds {
				if out.Type == "fastup" || out.Type == "x365" {
					t.Fatal("legacy protocol name leaked into decoded App output")
				}
				// Decoding alone accepts XUDP; the marked adapter rejects it at creation.
				if v, ok := out.Options.(*option.VLESSOutboundOptions); ok && strings.HasSuffix(strings.ToLower(v.UUID), "#x365") && v.Flow == "" && v.Encryption == "" {
					instance, err := NewTestSingBoxInstance(string(raw), nil)
					if err != nil {
						t.Fatalf("construct marked VLESS graph: %v", err)
					}
					if err := instance.Close(); err != nil {
						t.Fatal(err)
					}
					break
				}
			}
			// Assert raw App output too: decoder compatibility must not hide an App regression.
			var rawGraph struct {
				Outbounds []struct {
					Type string `json:"type"`
				} `json:"outbounds"`
			}
			if err := json.Unmarshal(raw, &rawGraph); err != nil {
				t.Fatal(err)
			}
			for _, out := range rawGraph.Outbounds {
				if out.Type == "fastup" || out.Type == "x365" {
					t.Fatal("App must emit standard marker types")
				}
			}
			var document map[string]json.RawMessage
			if err := json.Unmarshal(raw, &document); err != nil {
				t.Fatal(err)
			}
			for _, key := range []string{"inbounds", "outbounds", "dns", "route"} {
				if _, present := document[key]; !present {
					t.Fatalf("complete App configuration is missing %s", key)
				}
			}
			if len(opts.Outbounds) == 0 {
				t.Fatal("fixture has no outbounds")
			}
			// URL latency tests dial an outbound directly and intentionally have no listener.
			// Validate the separately generated proxy-only fixture without relaxing
			// the TUN requirement for any existing connection/export fixture.
			if strings.HasPrefix(entry.Name(), "remote-route-rev24-proxy-sniff-") && !strings.HasSuffix(entry.Name(), "-test.json") {
				if len(opts.Inbounds) != 1 || opts.Inbounds[0].Type != "mixed" || opts.Inbounds[0].Tag != "mixed-in" {
					t.Fatal("proxy-only connection must have exactly its mixed listener")
				}
			} else if !strings.HasSuffix(entry.Name(), "-test.json") {
				hasTUN := false
				for _, inbound := range opts.Inbounds {
					hasTUN = hasTUN || inbound.Type == "tun"
				}
				if !hasTUN {
					t.Fatal("connection/export fixture has no TUN inbound")
				}
			}
		})
	}
	if count == 0 {
		t.Fatal("configured App fixture directory has no JSON files")
	}
}
