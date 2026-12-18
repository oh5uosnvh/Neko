"""Materialize the pinned gVisor with our small downstream patch, never edit GOMODCACHE."""
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
MODULE = 'github.com/sagernet/gvisor@v0.0.0-20260727.0-sing-box-mod.1'
ARCHIVE_SHA256 = '4948bbbcd3d1f409e3a7c6c6a9a7ff3a872e54a852239bc9d18f25894d072329'
PATCH = ROOT / 'tools/gvisor-forwarder-timewait.patch'


def main():
    deps = ROOT / '.build-deps'
    deps.mkdir(exist_ok=True)
    target = deps / 'gvisor'
    # Work from the authenticated module archive, not a mutable checkout or cached source tree.
    info = json.loads(subprocess.check_output(['go', 'mod', 'download', '-json', MODULE], cwd=ROOT))
    archive = Path(info['Zip'])
    if hashlib.sha256(archive.read_bytes()).hexdigest() != ARCHIVE_SHA256:
        raise SystemExit('unexpected gVisor archive digest')
    with tempfile.TemporaryDirectory(dir=deps) as work:
        with zipfile.ZipFile(archive) as z:
            z.extractall(work)
        source = Path(work) / MODULE
        subprocess.run(['git', 'apply', '--no-index', '--directory=' + str(source.relative_to(ROOT)), str(PATCH)],
                       cwd=ROOT, check=True)
        if target.exists():
            shutil.rmtree(target)
        os.rename(source, target)


if __name__ == '__main__':
    main()
