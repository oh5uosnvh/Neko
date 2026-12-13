# NekoPro MG routing and fallback

In VPN mode, OpenMinis participates in NekoPro routing when Android sends its traffic into the VPN. App filtering controls which traffic enters the tunnel, not which outbound is chosen. In proxy-only mode the app must use the local proxy explicitly.

In rule mode, a matching enabled rule selects its outbound. Keep a relay-specific rule such as `full:relay.example.com` above generic China domain/IP direct rules if that relay needs the overseas proxy. Use `domain:example.com` only when the same policy should cover all subdomains. Match the relay hostname, not the app name, API path or model name. If no configured rule matches, the core's `route.final` uses the selected proxy. A match or an outbound connection failure is not retried with the opposite outbound. Global mode bypasses custom routes.

- `ChinaClassical` and `ChinaCIDR` overlap existing `geosite:cn` and `geoip:cn` direct rules. Add them only when testing confirms a coverage gap; a broader direct rule can otherwise capture a relay that must use a proxy.
- `ProxyClassical` and `ProxyMedia` mainly add explicit coverage and exceptions before direct rules. They are not required for unmatched traffic to use the proxy. A Clash `RULE-SET` YAML or provider collection is not a sing-box binary rule set.
- `MATCH` is the last policy in the Clash export template; it is separate from the live sing-box `route.final`. Do not add an all-matching direct rule above the built-in or user rules.

For a specific relay, test its hostname with a high-priority explicit proxy rule in VPN/rule mode first. Check DNS resolution and connection logs before broadening any list. Avoid placing private relay URLs or tokens in logs or shared fixtures.
