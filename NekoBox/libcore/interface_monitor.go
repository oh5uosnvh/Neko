package libcore

import (
	"net"
	"net/netip"
	"slices"
	"sync"
	"github.com/sagernet/sing-box/adapter"

	tun "github.com/sagernet/sing-tun"
	"github.com/sagernet/sing/common/control"
	"github.com/sagernet/sing/common/logger"
	"github.com/sagernet/sing/common/x/list"
)

// Callers publish ConnectivityManager's underlying LinkProperties interface,
// not the VPN interface or an arbitrary active interface. Keep the latest event
// so a box created after Android's initial callback sees the same network.
var underlay struct {
	sync.Mutex
	index    int32
	name     string
	version  uint64
	monitors map[*interfaceMonitor]bool
}

func UpdateDefaultInterface(name string, index int32) {
	if name == "" || index <= 0 {
		name, index = "", 0
	}
	underlay.Lock()
	if underlay.version != 0 && underlay.name == name && underlay.index == index {
		underlay.Unlock()
		return
	}
	underlay.index, underlay.name = index, name
	underlay.version++
	var targets []*interfaceMonitor
	for m := range underlay.monitors {
		targets = append(targets, m)
	}
	underlay.Unlock()
	for _, m := range targets {
		m.publish()
	}
}

type interfaceMonitor struct {
	clientAccess sync.Mutex
	clients []netip.Addr
	networkManager adapter.NetworkManager
	delivery  sync.Mutex
	mu        sync.Mutex
	callbacks list.List[tun.DefaultInterfaceUpdateCallback]
	current   *control.Interface
	myName    string
	version   uint64
	refresh   func() error
	logger    logger.Logger
}

func (m *interfaceMonitor) Start() error {
	underlay.Lock()
	if underlay.monitors == nil {
		underlay.monitors = make(map[*interfaceMonitor]bool)
	}
	underlay.monitors[m] = true
	underlay.Unlock()
	m.publish()
	return nil
}

func (m *interfaceMonitor) Close() error {
	m.monitorClientLock(); m.clients = nil; m.monitorClientUnlock()
	underlay.Lock()
	delete(underlay.monitors, m)
	underlay.Unlock()
	m.delivery.Lock()
	m.delivery.Unlock() // drain an in-flight core notification
	return nil
}

func (m *interfaceMonitor) publish() {
	m.delivery.Lock()
	defer m.delivery.Unlock()
	underlay.Lock()
	active, version, name, index := underlay.monitors[m], underlay.version, underlay.name, underlay.index
	underlay.Unlock()
	if !active || version == m.version {
		return
	}
	var current *control.Interface
	if index > 0 {
		current = &control.Interface{Name: name, Index: int(index), Flags: net.FlagUp}
	}
	m.mu.Lock()
	m.current = current
	callbacks := m.callbacks.Array()
	m.mu.Unlock()
	m.version = version
	if current != nil && m.refresh != nil {
		if err := m.refresh(); err != nil && m.logger != nil {
			m.logger.Warn("refresh underlay interfaces: ", err)
		}
	}
	for _, cb := range callbacks {
		cb(current, 0)
	}
}

func (m *interfaceMonitor) DefaultInterface() *control.Interface {
	m.mu.Lock()
	defer m.mu.Unlock()
	return m.current
}
func (*interfaceMonitor) OverrideAndroidVPN() bool { return false }
func (*interfaceMonitor) AndroidVPNEnabled() bool  { return false }
func (m *interfaceMonitor) RegisterCallback(cb tun.DefaultInterfaceUpdateCallback) *list.Element[tun.DefaultInterfaceUpdateCallback] {
	m.mu.Lock()
	defer m.mu.Unlock()
	return m.callbacks.PushBack(cb)
}
func (m *interfaceMonitor) UnregisterCallback(e *list.Element[tun.DefaultInterfaceUpdateCallback]) {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.callbacks.Remove(e)
}
func (m *interfaceMonitor) RegisterMyInterface(name string) {
	m.mu.Lock()
	m.myName = name
	m.mu.Unlock()
}
func (m *interfaceMonitor) MyInterface() string { m.mu.Lock(); defer m.mu.Unlock(); return m.myName }
func (m *interfaceMonitor) MyInterfaces() []string { m.mu.Lock(); defer m.mu.Unlock(); if m.myName == "" { return nil }; return []string{m.myName} }
func (m *interfaceMonitor) setNetworkManager(n adapter.NetworkManager) { m.refresh = n.UpdateInterfaces }
func (m *interfaceMonitor) initDefault() { m.refresh = nil; m.clients = nil }
func (m *interfaceMonitor) MyInterfaceAddress() []netip.Addr { return m.clientAddresses() }
func (m *interfaceMonitor) setClientAddresses(v []netip.Addr) { m.monitorClientLock(); defer m.monitorClientUnlock(); m.clients = slices.Clone(v) }
func (m *interfaceMonitor) clientAddresses() []netip.Addr { m.monitorClientLock(); defer m.monitorClientUnlock(); return slices.Clone(m.clients) }
func (m *interfaceMonitor) monitorClientLock() { m.delivery.Lock() }
func (m *interfaceMonitor) monitorClientUnlock() { m.delivery.Unlock() }
