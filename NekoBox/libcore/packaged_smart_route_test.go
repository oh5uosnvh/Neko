package libcore

import (
	"bytes"
	"github.com/oschwald/maxminddb-golang"
	"net/netip"
	"os"
	"path/filepath"
	"testing"
)

// The Android CI supplies the assets of the signed APK, not synthetic GeoIP
// records. Construct the entire App-generated smart-mode graph: JSON decoding
// alone never asks the router to resolve geoip:cn. Starting the Android TUN
// itself remains the responsibility of the connected instrumentation tests.
func TestReleaseAPKSmartRouteConstruction(t *testing.T) {
	dir := os.Getenv("NEKOPRO_PACKAGED_GEO_DIR")
	if dir == "" {
		t.Skip("requires packaged release assets")
	}
	fixture := filepath.Join(os.Getenv("NEKOPRO_FIXTURE_DIR"), "remote-route-relay-fallback.json")
	config, err := os.ReadFile(fixture)
	if err != nil {
		t.Fatal(err)
	}
	prev := externalAssetsPath
	ResetGeoipCache()
	ResetGeositeCache()
	externalAssetsPath = dir
	t.Cleanup(func() { ResetGeoipCache(); ResetGeositeCache(); externalAssetsPath = prev })
	if r, err := getGeoSiteRules("cn"); err != nil || len(r) == 0 {
		t.Fatalf("packaged geosite:cn: %v", err)
	}
	// Exercise a retained provider database that has real records but lacks CN.
	custom := t.TempDir()
	customIP := writeTestGeoipDB(t, custom, "JP")
	before, err := os.ReadFile(customIP)
	if err != nil {
		t.Fatal(err)
	}
	site, err := os.ReadFile(filepath.Join(dir, geositeDat))
	if err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(custom, geositeDat), site, 0600); err != nil {
		t.Fatal(err)
	}
	externalAssetsPath = custom
	oldOpen := openPackagedGeoIP
	t.Cleanup(func() { openPackagedGeoIP = oldOpen })
	openPackagedGeoIP = func() (*maxminddb.Reader, error) { return maxminddb.Open(filepath.Join(dir, geoipDat)) }
	if r, err := getGeoIPRules("jp"); err != nil || len(r) != 1 {
		t.Fatalf("provider JP entry lost: %v", err)
	}
	r, err := getGeoIPRules("cn")
	if err != nil || len(r) != 1 {
		t.Fatalf("packaged CN fallback: %v", err)
	}
	var cn, us bool
	for _, cidr := range r[0].DefaultOptions.IPCIDR {
		p := netip.MustParsePrefix(cidr)
		cn = cn || p.Contains(netip.MustParseAddr("223.5.5.5"))
		us = us || p.Contains(netip.MustParseAddr("8.8.8.8"))
	}
	if !cn || us {
		t.Fatalf("misrouted CN=%t US=%t", cn, us)
	}
	after, err := os.ReadFile(customIP)
	if err != nil || !bytes.Equal(before, after) {
		t.Fatal("custom database was replaced")
	}
	core, err := NewTestSingBoxInstance(string(config), nil)
	if err != nil {
		t.Fatalf("construct App smart-mode router using packaged assets: %v", err)
	}
	if err := core.Close(); err != nil {
		t.Fatal(err)
	}
}
