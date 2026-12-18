// Package vless_xhttp accepts the Neko flat profile and builds starifly's native
// VLESS client and XHTTP transport. It is unrelated to the Heysocks xhttp outbound.
package vless_xhttp

import (
	"context"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"encoding/pem"
	"fmt"
	"reflect"
	"strings"

	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/adapter/outbound"
	"github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing-box/protocol/vless"
)

func RegisterOutbound(r *outbound.Registry) {
	outbound.Register[option.VlessXHTTPOutboundOptions](r, "vless_xhttp", NewOutbound)
}
func NewOutbound(ctx context.Context, r adapter.Router, l log.ContextLogger, tag string, o option.VlessXHTTPOutboundOptions) (adapter.Outbound, error) {
	cfg, e := native(o)
	if e != nil {
		return nil, e
	}
	ob, e := vless.NewOutbound(ctx, r, l, tag, cfg)
	if e != nil {
		return nil, e
	}
	inner := ob.(*vless.Outbound)
	inner.Adapter = outbound.NewAdapterWithDialerOptions("vless_xhttp", tag, cfg.Network.Build(), cfg.DialerOptions)
	return inner, nil
}
func native(o option.VlessXHTTPOutboundOptions) (option.VLESSOutboundOptions, error) {
	cfg := option.VLESSOutboundOptions{ServerOptions: o.ServerOptions, DialerOptions: o.DialerOptions, UUID: o.UUID, Flow: o.Flow, PacketEncoding: &o.PacketEncoding, Multiplex: o.OutboundMultiplexOptions}
	if !o.UDP {
		cfg.Network = "tcp"
	}
	if o.TLS || o.RealityPublicKey != "" {
		t := &option.OutboundTLSOptions{Enabled: true, ServerName: o.ServerName, Insecure: o.SkipCertVerify, ALPN: o.ALPN}
		fp := strings.TrimSpace(o.ClientFingerprint)
		if fp == "" {
			fp = o.ClientFingerprintAlt
		}
		if o.Fingerprint != "" {
			normalized := strings.ReplaceAll(strings.TrimSpace(o.Fingerprint), ":", "")
			if v, e := hex.DecodeString(normalized); e == nil && len(v) == 32 {
				t.PeerCertificateFingerprint = normalized
			} else if fp == "" {
				fp = o.Fingerprint
			} else {
				return cfg, fmt.Errorf("invalid certificate fingerprint")
			}
		}
		if o.RealityPublicKey != "" {
			if fp == "" {
				fp = "chrome"
			}
			t.Reality = &option.OutboundRealityOptions{Enabled: true, PublicKey: o.RealityPublicKey, ShortID: o.RealityShortID}
		}
		if fp != "" && fp != "golang" {
			t.UTLS = &option.OutboundUTLSOptions{Enabled: true, Fingerprint: fp}
		}
		if o.Certificate != "" {
			t.Certificate = []string{o.Certificate}
		}
		if o.ECHEnabled {
			t.ECH = &option.OutboundECHOptions{Enabled: true}
			if s := strings.TrimSpace(o.ECHConfig); s != "" {
				if !strings.HasPrefix(s, "-----BEGIN") {
					b, e := base64.StdEncoding.DecodeString(s)
					if e != nil {
						return cfg, fmt.Errorf("invalid ECHConfigList: %w", e)
					}
					s = string(pem.EncodeToMemory(&pem.Block{Type: "ECH CONFIGS", Bytes: b}))
				}
				t.ECH.Config = []string{s}
			}
		}
		cfg.TLS = t
	} else if o.Fingerprint != "" || o.ECHEnabled || o.Certificate != "" {
		return cfg, fmt.Errorf("certificate or ECH configured without TLS")
	}
	settings := map[string]any{"path": o.XHTTPPath, "host": o.XHTTPHost, "mode": o.XHTTPMode}
	if o.XHTTPHeaders != nil {
		settings["headers"] = o.XHTTPHeaders
	}
	if o.XHTTPReuse {
		settings["xmux"] = map[string]any{"max_connections": o.XHTTPReuseMaxConns}
	}
	if strings.TrimSpace(o.XHTTPExtra) != "" {
		var extra map[string]json.RawMessage
		if e := json.Unmarshal([]byte(o.XHTTPExtra), &extra); e != nil {
			return cfg, e
		}
		if extra == nil {
			return cfg, fmt.Errorf("xhttp_extra must be an object")
		}
		for k, v := range extra {
			key := fieldKey(k, reflect.TypeOf(option.V2RayXHTTPOptions{}))
			if key == "" {
				return cfg, fmt.Errorf("unrecognized xhttp_extra key %q", k)
			}
			if key == "xmux" {
				var fields map[string]json.RawMessage
				if e := json.Unmarshal(v, &fields); e != nil {
					return cfg, e
				}
				m := map[string]any{}
				for f, val := range fields {
					name := fieldKey(f, reflect.TypeOf(option.V2RayXHTTPXmuxOptions{}))
					if name == "" {
						return cfg, fmt.Errorf("unrecognized xmux key %q", f)
					}
					m[name] = val
				}
				settings[key] = m
			} else if key == "headers" {
				h := map[string]string{}
				for k, v := range o.XHTTPHeaders {
					h[k] = v
				}
				if e := json.Unmarshal(v, &h); e != nil {
					return cfg, e
				}
				settings[key] = h
			} else {
				settings[key] = v
			}
		}
	}
	data, e := json.Marshal(settings)
	if e != nil {
		return cfg, e
	}
	cfg.Transport = &option.V2RayTransportOptions{Type: "xhttp"}
	e = json.Unmarshal(data, &cfg.Transport.XHTTPOptions)
	return cfg, e
}

// Match native JSON keys as well as Clash's hyphenated and Xray's camelCase spelling.
func fieldKey(input string, t reflect.Type) string {
	canon := func(s string) string { return strings.ToLower(strings.NewReplacer("-", "", "_", "").Replace(s)) }
	s := canon(input)
	if s == "reusesettings" {
		s = "xmux"
	}
	for i := 0; i < t.NumField(); i++ {
		f := t.Field(i)
		if f.Anonymous {
			if k := fieldKey(input, f.Type); k != "" {
				return k
			}
			continue
		}
		key := strings.Split(f.Tag.Get("json"), ",")[0]
		if key != "" && canon(key) == s {
			return key
		}
	}
	return ""
}
