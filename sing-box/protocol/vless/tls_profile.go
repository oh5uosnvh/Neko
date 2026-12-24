package vless

import "github.com/sagernet/sing-box/option"

// Use the compatible Chrome profile for native TCP VLESS Vision over REALITY.
// This changes the ClientHello profile, not the server identity or verification.
// Preserve explicit alternative fingerprints and the saved subscription options.
func vlessTLSOptions(options option.VLESSOutboundOptions) option.OutboundTLSOptions {
	cfg := *options.TLS
	if !cfg.Enabled || cfg.Reality == nil || !cfg.Reality.Enabled || cfg.UTLS == nil || !cfg.UTLS.Enabled ||
		options.Flow != "xtls-rprx-vision" || (options.Transport != nil && options.Transport.Type != "") ||
		(cfg.UTLS.Fingerprint != "" && cfg.UTLS.Fingerprint != "chrome") {
		return cfg
	}
	utlsOptions := *cfg.UTLS
	utlsOptions.Fingerprint = "chrome120"
	cfg.UTLS = &utlsOptions
	return cfg
}
