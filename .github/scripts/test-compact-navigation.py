#!/usr/bin/env python3
"""Run compact-navigation JVM behavior/wiring tests without Gradle or Android SDK.
Set KOTLIN_TEST_LIB to a folder containing Kotlin compiler/stdlib and JUnit 4 jars.
"""
from pathlib import Path
import os
import subprocess
import tempfile

repo = Path(__file__).resolve().parents[2]
app = repo / 'NekoBox/app'
lib = Path(os.environ.get('KOTLIN_TEST_LIB', '/tmp/topology-kotlin-test/lib'))
jars = sorted(lib.glob('*.jar'))
if not any('kotlin-compiler' in jar.name for jar in jars):
    raise SystemExit('Set KOTLIN_TEST_LIB to Kotlin compiler/stdlib + JUnit4 jar directory')
cp = os.pathsep.join(map(str, jars))
files = [
    app / 'src/main/java/io/nekohasekai/sagernet/widget/CompactMenuGeometry.kt',
    app / 'src/main/java/io/nekohasekai/sagernet/ui/CompactNavigationSelection.kt',
    app / 'src/test/java/io/nekohasekai/sagernet/ui/CompactNavigationBehaviorTest.kt',
]
with tempfile.TemporaryDirectory(prefix='compact-navigation-') as out:
    subprocess.run(['java', '-Xmx512m', '-cp', cp,
                    'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect',
                    '-classpath', cp, '-d', out, *map(str, files)], check=True)
    subprocess.run(['java', '-cp', out + os.pathsep + cp, 'org.junit.runner.JUnitCore',
                    'io.nekohasekai.sagernet.ui.CompactNavigationBehaviorTest'], cwd=app, check=True)
