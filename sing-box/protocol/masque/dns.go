package masque

import (
	"context"
	"errors"
	"fmt"
	"github.com/miekg/dns"
	"github.com/sagernet/sing-box/adapter"
	M "github.com/sagernet/sing/common/metadata"
	"net/netip"
	"strings"
	"time"
)

// In-tunnel DNS servers are literal IPs. Never bootstrap them via system DNS.
func dnsAddress(raw, mode string) (string, M.Socksaddr, error) {
	n := "udp"
	addr := strings.TrimSpace(raw)
	if proto, rest, ok := strings.Cut(addr, "://"); ok {
		n, addr = proto, rest
	}
	if n != "udp" && n != "tcp" {
		return "", M.Socksaddr{}, errors.New("unsupported MASQUE tunnel DNS protocol")
	}
	if mode == "h3-l4proxy" {
		n = "tcp"
	}
	var d M.Socksaddr
	if a, e := netip.ParseAddr(strings.Trim(addr, "[]")); e == nil {
		d = M.SocksaddrFrom(a, 53)
	} else {
		d = M.ParseSocksaddr(addr)
	}
	if !d.IsIP() || d.Port == 0 {
		return "", d, errors.New("invalid MASQUE tunnel DNS IP or port")
	}
	return n, d, nil
}
func (o *Outbound) resolve(ctx context.Context, d M.Socksaddr) ([]netip.Addr, error) {
	if d.IsIP() {
		return []netip.Addr{d.Addr}, nil
	}
	var ips []netip.Addr
	var err error
	if !o.remote {
		if o.router == nil {
			return nil, errors.New("missing MASQUE target DNS router")
		}
		ips, err = o.router.Lookup(ctx, d.Fqdn, adapter.DNSQueryOptions{})
	} else {
		for _, raw := range o.dns {
			n, a, _ := dnsAddress(raw, o.mode)
			for _, typ := range []uint16{dns.TypeA, dns.TypeAAAA} {
				if !o.hasFamily(typ == dns.TypeAAAA) {
					continue
				}
				q := new(dns.Msg)
				q.SetQuestion(dns.Fqdn(d.Fqdn), typ)
				q.SetEdns0(1232, false)
				query := func(n string) (*dns.Msg, error) {
					qctx, cancel := context.WithTimeout(ctx, 5*time.Second)
					defer cancel()
					c, e := o.direct(qctx, n, a)
					if e != nil {
						return nil, e
					}
					defer c.Close()
					stop := context.AfterFunc(qctx, func() { c.Close() })
					defer stop()
					rsp, _, e := (&dns.Client{Net: n}).ExchangeWithConnContext(qctx, q, &dns.Conn{Conn: c, UDPSize: 1232})
					return rsp, e
				}
				rsp, e := query(n)
				if e == nil && rsp.Truncated && n == "udp" {
					rsp, e = query("tcp")
				}
				if e != nil {
					err = e
					continue
				}
				if rsp.Rcode != dns.RcodeSuccess {
					err = fmt.Errorf("MASQUE tunnel DNS rcode %d", rsp.Rcode)
					continue
				}
				for _, rr := range rsp.Answer {
					switch r := rr.(type) {
					case *dns.A:
						if ip, ok := netip.AddrFromSlice(r.A); ok {
							ips = append(ips, ip.Unmap())
						}
					case *dns.AAAA:
						if ip, ok := netip.AddrFromSlice(r.AAAA); ok {
							ips = append(ips, ip)
						}
					}
				}
				if len(ips) > 0 {
					break
				}
			}
			if len(ips) > 0 {
				break
			}
		}
	}
	var usable []netip.Addr
	for _, ip := range ips {
		if o.hasFamily(ip.Unmap().Is6()) {
			usable = append(usable, ip.Unmap())
		}
	}
	if len(usable) > 0 {
		return usable, nil
	}
	if err != nil {
		return nil, err
	}
	return nil, fmt.Errorf("no routable MASQUE address for %s", d.Fqdn)
}
func (o *Outbound) hasFamily(v6 bool) bool {
	if o.mode == "h3-l4proxy" {
		return true
	}
	for _, p := range o.prefixes {
		if p.Addr().Is6() == v6 {
			return true
		}
	}
	return false
}
