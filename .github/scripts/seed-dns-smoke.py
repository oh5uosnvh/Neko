#!/usr/bin/env python3
"""Seed an accepted YAML snapshot for the synthetic SOCKS group on the CI emulator."""
import os
from pathlib import Path
import sqlite3
import subprocess


adb = ["adb", "-s", os.environ["ADB_SERIAL"]]
assert subprocess.check_output(adb + ["shell", "getprop", "ro.kernel.qemu"]).strip() == b"1"
pkg = os.environ['FIXTURE_PACKAGE']
app = f"/data/user/0/{pkg}"


def run(*args, **kwargs):
    return subprocess.run(adb + list(args), check=True, **kwargs)


run("shell", "am", "force-stop", pkg)
local = Path(os.environ["RUNNER_TEMP"]) / "dns-fixture.db"
run("pull", f"{app}/databases/sager_net.db", str(local))
with sqlite3.connect(local) as db:
    [(group_id,)] = db.execute("SELECT groupId FROM proxy_entities WHERE type=0").fetchall()
local.unlink()
assert isinstance(group_id, int) and group_id > 0

directory = f"{app}/no_backup/subscription_configs"
fixture = f"{directory}/group_{group_id}.conf"
owner = subprocess.check_output(adb + ["shell", "stat", "-c", "%u:%g", app], text=True).strip()
assert all(part.isdecimal() for part in owner.split(":")) and owner.count(":") == 1
run("shell", "-T", f"umask 077; mkdir -p {directory} && cat > {fixture} && "
    f"chown {owner} {directory} {fixture} && chmod 700 {directory} && chmod 600 {fixture} && "
    f"restorecon -RF {directory}", input=b"""dns:
  enable: true
  nameserver: [https://dns.pub/dns-query]
  nameserver-policy:
    fixture.example: https://resolver.fixture.example/dns-query
hosts:
  fixture.example: 192.0.2.53
proxies:
  - {name: Smoke, type: socks5, server: fixture.example, port: 1080}
""")
