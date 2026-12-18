//go:build with_utls && with_conntrack

package libcore

import (
	"net"
	"testing"

	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing/service"
)

// Synthetic configuration: build/start/select/reset/close, never dial the node.
func TestServiceHandoverVisionQQ(t *testing.T) {
	const cfg = `{"log":{"disabled":true},"outbounds":[
 {"type":"selector","tag":"proxy","outbounds":["a","b"]},
 {"type":"direct","tag":"a"},
 {"type":"vless","tag":"b","server":"192.0.2.1","server_port":443,"uuid":"12345678-1234-4000-8000-123456789abc","flow":"xtls-rprx-vision","tls":{"enabled":true,"server_name":"fixture.invalid","utls":{"enabled":true,"fingerprint":"qq"},"reality":{"enabled":true,"public_key":"CQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA","short_id":"0123"}}}]}`
	underlay.Lock()
	name, index := underlay.name, underlay.index
	underlay.Unlock()
	defer UpdateDefaultInterface(name, index)
	UpdateDefaultInterface("", 0)
	box, err := NewTestSingBoxInstance(cfg, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer box.Close()
	if err = box.Start(); err != nil {
		t.Fatal(err)
	}
	UpdateDefaultInterface("", 0)
	UpdateDefaultInterface("fixture-wlan", 1001)
	if !box.SelectOutbound("b") || !selectedTagIs(box.selector, "b") {
		t.Fatal("selector did not switch in place")
	}
	if !box.ResetConnections() {
		t.Fatal("live reset skipped")
	}
	if err = box.Close(); err != nil {
		t.Fatal(err)
	}
	next, err := NewTestSingBoxInstance(cfg, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer next.Close()
	if err = next.Start(); err != nil {
		t.Fatal(err)
	}
	a, b := net.Pipe()
	defer b.Close()
	manager := service.FromContext[adapter.ConnectionManager](next.lifetime)
	if manager == nil {
		t.Fatal("missing connection manager")
	}
	tracked := manager.TrackConn(a)
	defer tracked.Close()
	if box.ResetConnections() || manager.Count() != 1 {
		t.Fatal("stale reset affected replacement")
	}
	if !next.ResetConnections() || manager.Count() != 0 {
		t.Fatal("replacement reset did not drain")
	}
}

func selectedTagIs(g adapter.OutboundGroup, tag string) bool {
	selected := g.Selected(selectedNetwork(g))
	return selected != nil && selected.Tag() == tag
}
