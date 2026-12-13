# Neko Pro MG: Ninja and private-protocol integration

This fork builds an independently signed Android app (`mod.nb4a.mg`).
It can coexist with the upstream app; it is not an in-place upgrade of the
upstream signing identity. Export/import profiles explicitly when migrating.

## Sources and protocol mapping

- App/core baseline: upstream NekoPro commit `4ca3b89df9627909600dc9518da4282a78cc19fa`.
- Compatibility reference: Neko-UI tag `1.4.2-mg-pre26`.
- Private module dependency: Nekobox-MG commit
  `9dfda13c6a51009a1de2ea4a818fb8b174577b35`, checked out with a read-only deploy key.
- Ninja transport: user-supplied `nekobox-ninja.tar.gz`, adapted to this core's
  production dialer/TLS/registration APIs. User subscriptions are not fixtures.

| Input | Core path |
| --- | --- |
| AnyTLS with Shanlian `#SL` credential | Replaced sing-anytls module |
| Shadowsocks with viewTurbo marker | Replaced sing-shadowsocks2 module |
| Trojan `#fastup` and nonempty `mpw`, or explicit FastUP | FastUP adapter |
| Oppa node YAML / `oppa://` node URL | Oppa raw outbound |
| x365 / VLESS `#x365` | x365 adapter, including XHTTP transport |
| Top-level XHTTP / Heysocks | Private raw-TCP XHTTP adapter (not VLESS XHTTP) |
| Ninja YAML / typed raw JSON | Ninja raw outbound |

Ninja preserves TCP/WS selection, TLS server name/fingerprint, node password,
PASS options and WS headers. A `ws-opts` section alone does not enable WS.
The supplied implementation supports TCP streams, not UDP datagrams; a Clash
`udp: true` hint does not create a UDP implementation. Oppa provider-account API
subscription retrieval is separate from importing Oppa node credentials.

## Topology privacy

Closing the toolbar eye removes the entire topology panel and current-node
summary, including region, ASN, ISP and relay/direct labels. Tests can update
the cache while hidden without reopening the eye. Reopening it restores cached
results. Existing node-address redaction remains. The existing open-eye default
is unchanged.

## Build and validation

CI runs Go tests (including pinned MG fixtures), the complete JVM unit suite,
release lint, and a signed four-ABI build. JVM tests export actual `buildConfig`
JSON to `NEKOPRO_FIXTURE_DIR`; the production libcore registry must decode these
complete configurations before artifact publication. A configured missing or
empty fixture directory fails the gate. Android emulator checks exercise profile
retention on reinstall and eye-toggle view removal/restoration.

Signing verification pins the MG certificate, checks 16 KB ELF alignment and
publishes APK metadata and checksum reports. A local protected signing backup
is kept outside the repository; no signing key or token belongs in Git.

Passing codec round trips and local fixture servers demonstrates internal
consistency, not interoperability with a third-party Ninja server. Real server
handshake/outbound HTTP results and Android VPN/protect behavior must be reported
separately from compilation, registry decoding and artifact generation.
