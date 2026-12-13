#!/usr/bin/env python3
"""Validate the production DB14→15 SQL against synthetic v14 data."""
import json
from pathlib import Path
import re
import sqlite3

app = Path(__file__).resolve().parents[1] / "NekoBox/app"
source = (app / "src/main/java/io/nekohasekai/sagernet/database/SagerDatabase.kt").read_text()
migration = source.split("val MIGRATION_14_15")[1].split("val MIGRATION_15_16")[0]
assert "if (!hasSsrColumn)" in migration
query, = re.findall(r'database.query\("([^"\n]+)"\)', migration)
add, = re.findall(r'database.execSQL\("([^"\n]+)"\)', migration)
schema = app / "schemas/io.nekohasekai.sagernet.database.SagerDatabase"
v14 = json.loads((schema / "14.json").read_text())["database"]
v15 = json.loads((schema / "15.json").read_text())["database"]
for with_legacy_ssr in (False, True):
    db = sqlite3.connect(":memory:")
    old_data = {}
    for entity in v14["entities"]:
        table = entity["tableName"]
        db.execute(entity["createSql"].replace("${TABLE_NAME}", table))
        fields = entity["fields"]
        values = [{"TEXT": "fixture", "INTEGER": 3, "BLOB": b"opaque fixture"}[f["affinity"]] for f in fields]
        cols = ",".join(f'`{f["columnName"]}`' for f in fields)
        db.execute(f"INSERT INTO {table} ({cols}) VALUES ({','.join('?' for _ in values)})", values)
        old_data[table] = (cols, db.execute(f"SELECT {cols} FROM {table}").fetchall())
    if with_legacy_ssr:
        db.execute(add)
        db.execute("UPDATE proxy_entities SET ssrBean=?", (b"legacy SSR fixture",))
    if not any(row[1].lower() == "ssrbean" for row in db.execute(query)):
        db.execute(add)
    for e in v15["entities"]:
        table = e["tableName"]
        actual = {r[1]: (r[2], bool(r[3]), r[4]) for r in db.execute(f"PRAGMA table_info({table})")}
        expected = {f["columnName"]: (f["affinity"], f["notNull"], f.get("defaultValue")) for f in e["fields"]}
        assert actual == expected, table
        cols, expected_rows = old_data[table]
        assert db.execute(f"SELECT {cols} FROM {table}").fetchall() == expected_rows
    assert db.execute("SELECT ssrBean FROM proxy_entities").fetchone() == (b"legacy SSR fixture" if with_legacy_ssr else None,)
print("PASS: DB14→15 creates nullable SSR storage and preserves all prior data, including an existing SSR blob")

v16 = json.loads((schema / "16.json").read_text())["database"]
groups = next(e for e in v16["entities"] if e["tableName"] == "proxy_groups")
migration = source.split("val MIGRATION_15_16")[1].split("val instance by lazy")[0]
for statement in re.findall(r'database.execSQL\("([^"\n]+)"\)', migration):
    db.execute(statement)
actual = {r[1]: (r[2], bool(r[3]), r[4]) for r in db.execute("PRAGMA table_info(proxy_groups)")}
expected = {f["columnName"]: (f["affinity"], f["notNull"], f.get("defaultValue")) for f in groups["fields"]}
assert actual == expected
assert db.execute("SELECT directDnsOverride, dohOverride, dohEnabled, rewriteHosts FROM proxy_groups").fetchone() == (None, None, 1, 0)
for table, (cols, expected_rows) in old_data.items():
    assert db.execute(f"SELECT {cols} FROM {table}").fetchall() == expected_rows
print("PASS: DB15→16 preserves existing data and adds the four group DNS settings")
