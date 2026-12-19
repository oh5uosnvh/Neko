#!/usr/bin/env python3
"""Prepare the pinned MG ports. For a SHA-verified local archive use --archive.

Edit offsets are zero-based, half-open ranges in the input identified by SHA256.
Replacements contain only v1.14.10 API adaptations and route/pool integration.
Both sides are hashed so a pin update requires reviewing the compatibility edits.
"""
import argparse
import hashlib
import os
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
MG = ROOT / "Nekobox-MG"
PIN = "9dfda13c6a51009a1de2ea4a818fb8b174577b35"
# (private input, input digest, adapted digest)
FILES = [
    ("Neko-fastup/fastup/outbound.go",
     "ebba9e59aeec25c11f20b6a8bdb804ff275c305d79d156eb3b61f55591c72668",
     "36e5015cde5955a8c2e51ef6752d6045fab7ace435a71c97e712761e6d035196"),
    ("Neko-oppa/oppa/outbound.go",
     "e717764fdc3344eb4aeea15f6a596a6eaf3917a78ef6f885b680ed7d9254dae0",
     "5c7e38b838e725167ad8d0d2d44c57ace0deb4198d5582a59e184ce9ae5c752f"),
    ("Neko-oppa/oppa/outbound_test.go",
     "00ab697400cd17722ff935e6d33aeff334add80892df119e1dd7e7ed1f0205f8",
     "00ab697400cd17722ff935e6d33aeff334add80892df119e1dd7e7ed1f0205f8"),
    ("protocols/x365/conn.go",
     "1cf07193eec303e0b93d3e8311773c2158f10b98a7514c364969b1d3804ca1cb",
     "1cf07193eec303e0b93d3e8311773c2158f10b98a7514c364969b1d3804ca1cb"),
    ("protocols/x365/conn_test.go",
     "d7e3ef62bba7572c78f3f3ced11968b17fae720bb6bb107bfbb619266758bc6f",
     "d7e3ef62bba7572c78f3f3ced11968b17fae720bb6bb107bfbb619266758bc6f"),
    ("protocols/x365/outbound.go",
     "f41b4757aefc35b31d9b1c78b7f6a225724141a742d0473eb095604df5c03dbb",
     "74d28943b2a52bc93d06513f5ae6169c059fdb3ae1935cac72a6e78c4897c062"),
    ("protocols/x365/outbound_test.go",
     "69e14854f69089cfa5cf86918ea1873edf134976a42009001d18649d7d078d13",
     "69e14854f69089cfa5cf86918ea1873edf134976a42009001d18649d7d078d13"),
    ("protocols/x365/vless.go",
     "f0fc16e8ce5819fdaafaa59c548e36d7b28a7fe79ec2034f448e303198498464",
     "4c07f791b9f1c9abff56fe6f34e33af1034a10702d3c055012f7209c753ce393"),
    ("protocols/x365/vless_test.go",
     "0effb55164916a85b5e071cc2cc9e8a9569c765d82ccc30dfb1f9bee4b7723e6",
     "b2b07b9d929e8af05e01c12c60d71cf05c2f20c8219efc7325cefc2b21cab785"),
]

EDITS = {
    "Neko-fastup/fastup/outbound.go": [
        (18, 37, ""),
        (62, 64,
         'func RegisterTrojanOutbound(r *outbound.Registry) {\n'
         '\toutbound.Register[option.TrojanOutboundOptions](r, "trojan", newOutbound)\n'
         '}\n'
         'func newOutbound(ctx context.Context, router adapter.Router, logger log.ContextLogger, tag string, options option.TrojanOutboundOptions) (adapter.Outbound, error) {\n'
         '\tif !strings.HasSuffix(strings.ToLower(options.Password), "#fastup") {\n'
         '\t\treturn trojan.NewOutbound(ctx, router, logger, tag, options)\n'
         '\t}\n'
         '\t// The reference adapter adds mux/uTLS defaults. Do not mutate caller-owned options.\n'
         '\tif options.Multiplex != nil {\n'
         '\t\tcloned := *options.Multiplex\n'
         '\t\toptions.Multiplex = &cloned\n'
         '\t}\n'
         '\tif options.TLS != nil {\n'
         '\t\tcloned := *options.TLS\n'
         '\t\toptions.TLS = &cloned\n'
         '\t}\n'
         '\tinner := options\n'),
    ],
    "Neko-oppa/oppa/outbound.go": [
        (5, 5,
         '\t"crypto/sha256"\n'),
        (6, 7, ""),
        (59, 59,
         '\tpool       *warmPool\n'),
        (73, 74,
         '\ttlsConfig, err := tls.NewSTDClient(ctx, options.Server, *options.TLS)\n'),
        (82, 83,
         '\t\tstdConfig, _ := tlsConfig.Config()\n'),
        (97, 98,
         '\t\tif stdConfig, _ := tlsConfig.Config(); stdConfig != nil {\n'),
        (120, 121,
         '\tif options.PreConnect < 0 || options.PreConnect > 64 {\n'
         '\t\treturn nil, E.New("Oppa pre_connect must be in 0..64")\n'
         '\t}\n'
         '\tob := &Outbound{\n'),
        (127, 128,
         '\t}\n'
         '\tob.pool = newWarmPool(ctx, options.PreConnect, ob.openTLS)\n'
         '\treturn ob, nil\n'),
        (130, 131,
         'func (o *Outbound) Close() error                                  { o.pool.close(); return nil }\n'
         'func (o *Outbound) dialTLS(ctx context.Context) (net.Conn, error) { return o.pool.take(ctx) }\n'
         'func (o *Outbound) openTLS(ctx context.Context) (net.Conn, error) {\n'),
    ],
    "protocols/x365/outbound.go": [
        (84, 84,
         '\tif options.Flow != "" || (options.Encryption != "" && options.Encryption != "none") || (options.Multiplex != nil && options.Multiplex.Enabled) {\n'
         '\t\treturn nil, E.New("x365: flow, encryption and sing-mux are not supported")\n'
         '\t}\n'
         '\tif options.PacketEncoding != nil && *options.PacketEncoding != "" {\n'
         '\t\treturn nil, E.New("x365: only native UDP framing is supported")\n'
         '\t}\n'
         '\tif options.UUID == "" {\n'
         '\t\treturn nil, E.New("x365: empty credential")\n'
         '\t}\n'),
        (122, 123,
         '\t\traw := conn\n'
         '\t\tconn, err = tls.ClientHandshake(ctx, raw, h.tlsConfig)\n'),
        (124, 125,
         '\t\t\tcommon.Close(raw)\n'),
    ],
    "protocols/x365/vless.go": [
        (33, 34,
         '\tif options.Flow != "" || (options.Multiplex != nil && options.Multiplex.Enabled) {\n'),
        (40, 40,
         '\t\tEncryption:                  options.Encryption,\n'),
    ],
    "protocols/x365/vless_test.go": [
        (76, 77,
         '\tif c, ok := plain.(interface{ Close() error }); ok {\n'
         '\t\tdefer c.Close()\n'
         '\t}\n'),
    ],
}


UPSTREAM_API_EDITS = {'Neko-oppa/oppa/outbound.go': [('tls.NewSTDClient(ctx, options.Server', 'tls.NewSTDClient(ctx, logger, options.Server'), ('tlsConfig.Config()', 'tlsConfig.STDConfig()')], 'protocols/x365/outbound.go': [('tls.NewClient(ctx, options.Server', 'tls.NewClient(ctx, logger, options.Server'), ('InterfaceUpdated()', 'InterfaceUpdated(ctx context.Context)')]}

def prepare(archive):
    if not (MG / '.git').exists() and not archive:
        raise SystemExit('Pinned MG Git checkout required (use --archive only for a local snapshot)')
    if (MG / '.git').exists():
        head = subprocess.check_output(['git', '-C', MG, 'rev-parse', 'HEAD'], text=True).strip()
        if head != PIN:
            raise SystemExit('MG checkout does not match the required commit')

    # Validate the entire batch before touching any output. Never write through
    # an input symlink, or materialize private data into a tracked path.
    outputs = {}
    for name, source_digest, adapted_digest in FILES:
        source = MG / name
        data = source.read_bytes()
        if hashlib.sha256(data).hexdigest() != source_digest:
            raise SystemExit(f'MG input digest mismatch: {name}')
        lines = data.decode().splitlines(keepends=True)
        for start, stop, insertion in reversed(EDITS.get(name, [])):
            lines[start:stop] = [insertion]
        adapted_text = ''.join(lines)
        for before, after in UPSTREAM_API_EDITS.get(name, []):
            if before not in adapted_text:
                raise SystemExit(f'Missing API edit target: {name}')
            adapted_text = adapted_text.replace(before, after)
        adapted = adapted_text.encode()
        if hashlib.sha256(adapted).hexdigest() != adapted_digest:
            raise SystemExit(f'Adapted digest mismatch: {name}')
        directory = ROOT / 'sing-box' / 'protocol' / source.parent.name
        dest = directory / ('zz_mg_' + source.name)
        if directory.resolve() != directory or dest.is_symlink():
            raise SystemExit(f'Unexpected output symlink: {dest}')
        if (directory / source.name).exists():
            raise SystemExit(f'Legacy source present: {directory / source.name}')
        outputs[dest] = adapted

    paths = [str(dest.relative_to(ROOT)) for dest in outputs]
    tracked = subprocess.check_output(['git', 'ls-files', '--', *paths], cwd=ROOT)
    ignored = subprocess.check_output(['git', 'check-ignore', '--', *paths], cwd=ROOT)
    if tracked or set(ignored.decode().splitlines()) != set(paths):
        raise SystemExit('Generated files must be untracked and gitignored')
    for dest, data in outputs.items():
        # Interrupted writes leave only ignored, private-mode temp files.
        with tempfile.NamedTemporaryFile(dir=dest.parent, prefix='.mg-tmp-', delete=False) as tmp:
            tmp.write(data)
        os.replace(tmp.name, dest)
    print(f'Prepared {len(outputs)} verified MG files at {PIN}')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--archive', action='store_true', help='local archive without .git: verify pinned input digests')
    prepare(parser.parse_args().archive)
