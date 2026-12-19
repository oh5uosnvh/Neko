# sing-box v1.14.10 upgrade candidate

- NekoPro release baseline: `1.15.0-mg.20` / `af52a3a222262ac7517ccc3e1422797292874a7f` (Starifly rev24 runtime; not the v1.14.6 tree described in the old README).
- Target: official SagerNet `v1.14.10` / `b6687472371b340a3eb800beeba34d899c5df659`.
- The vendored Go core is migrated via the previous v1.14-based Neko tree and the official v1.14.6 → v1.14.10 source delta, then brought forward with release-specific adaptations. The official clients and documentation are not used to build NekoPro. The two private module replacements and generated MG ports still use the pinned private checkout; do not commit the generated sources.
- Android registry now accepts OpenConnect and OpenVPN endpoint/DNS options from the official core. This does not add dedicated profile editors or establish device-level interoperability.

## Validation boundary

Passed locally on Go 1.26.7: tagged libcore tests, dependency graph check for Android arm64 (including actual vendored gVisor pin and absence of the legacy Mihomo runtime), targeted Go tests for DNS, Clash API, transparent TUN forwarding, MASQUE, VLESS XHTTP, Mieru, FastUp, Oppa and X365. Juicity loopback is covered in libcore tests. The general test run in PRoot encountered raw socket and netlink permission failures and did not complete.

Not release-qualified: real Android App-generated fixtures in CI, AAR/signed APK, installed-app upgrade, real TUN/VpnService and physical network handover, actual configured peer interoperability, and full parity with the mg.20 patches have not been validated. Keep this off the release tag until those gates pass. In particular, native QUIC BBR now uses the upstream standard profile; preservation of the old custom initial CWND knob and the newer release's specific transport and VMess/Snell extension behavior are not established.
