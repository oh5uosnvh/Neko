"""Gate the actual tagged libcore dependency graph, not the contents of a source directory.
SSR transport primitives used by the pinned upstream are not a second routing engine.
"""
import os
import subprocess
from pathlib import Path

root = Path(__file__).resolve().parents[1]
go = os.environ.get('GO', 'go')
cwd = root / 'NekoBox/libcore'
tags = 'with_conntrack,with_gvisor,with_quic,with_wireguard,with_utls,with_clash_api,no_tailscale'

def output(args):
    return subprocess.check_output([go, *args], cwd=cwd, text=True,
                                   env={**os.environ, 'GOOS': 'android', 'GOARCH': 'arm64', 'CGO_ENABLED': '1'}).strip()

packages = set(output(['list', '-mod=readonly', '-tags='+tags, '-deps', '.']).splitlines())
for name in sorted(packages):
    for prefix in ('github.com/sagernet/sing-box/protocol/mihomo_adapter',
                   'github.com/metacubex/mihomo/adapter', 'github.com/metacubex/mihomo/tunnel',
                   'github.com/metacubex/mihomo/hub'):
        if name == prefix or name.startswith(prefix+'/'):
            raise SystemExit('Unexpected legacy runtime dependency: '+name)
if 'github.com/sagernet/sing-box' not in packages:
    raise SystemExit('Expected native sing-box to be linked')
fmt = '{{if .Replace}}{{.Replace.Path}}@{{.Replace.Version}}{{else}}{{.Path}}@{{.Version}}{{end}}'
for mod, want in {'github.com/sagernet/sing-vmess':'github.com/sagernet/sing-vmess@v0.2.9-0.20261130040717-f97239c0f17e',
                  'github.com/sagernet/sing-tun':'github.com/sagernet/sing-tun@v0.9.7-0.20261210153310-9920e8469dfc'}.items():
    actual = output(['list','-mod=readonly','-m','-f',fmt,mod])
    if actual != want:
        raise SystemExit(f'{mod}: expected {want}, resolved {actual}')
gvisor = 'github.com/sagernet/gvisor'
gv_version = 'v0.0.0-20260727.0-sing-box-mod.1'
if gvisor + '/pkg/tcpip/transport/tcp' not in packages:
    raise SystemExit('Android build does not link the gVisor TCP forwarder')
actual = output(['list', '-mod=readonly', '-m', '-f', '{{.Version}} {{.Dir}}', gvisor])
if actual != f'{gv_version} {root / ".build-deps/gvisor"}':
    raise SystemExit(f'Android gVisor pin or overlay mismatch: {actual}')
print('PASS: tagged Android core uses 1.14.9 TUN, VMess and patched gVisor ' + gv_version + '; no legacy Mihomo runtime')
