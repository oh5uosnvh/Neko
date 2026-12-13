"""Extract EditorPerf samples from UTP's per-benchmark logcat captures."""
from pathlib import Path
import re
import sys

root = Path(sys.argv[1])
prefix = 'logcat-io.nekohasekai.sagernet.ui.SubscriptionConfigPerformanceTest-'
for method, fmt in [('yaml', 'YAML'), ('base64', 'BASE64'), ('plain', 'PLAIN'), ('jsonProfile', 'JSON')]:
    pattern = re.compile(r'\bI\s+EditorPerf\s*:\s*(' + fmt + r'/\d+ \(\d+ bytes\) (?:warmup|measured) .*)')
    for capture in sorted(root.rglob(prefix + method + '.txt')):
        with capture.open(encoding='utf-8', errors='replace') as lines:
            for line in lines:
                sample = pattern.search(line)
                if sample:
                    print(sample[1])
