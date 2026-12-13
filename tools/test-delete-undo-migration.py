#!/usr/bin/env python3
"""Verify the production 16→17 DDL and raw-row undo contract with SQLite."""
import json
import re
import sqlite3
import tempfile
from pathlib import Path

root = Path(__file__).resolve().parents[1] / 'NekoBox/app'
schemas = root / 'schemas/io.nekohasekai.sagernet.database.SagerDatabase'
source = root / 'src/main/java/io/nekohasekai/sagernet/database'


def schema(version):
    return json.loads((schemas / f'{version}.json').read_text())['database']


def create_tables(connection, definition):
    for table in definition['entities']:
        connection.execute(table['createSql'].replace('${TABLE_NAME}', table['tableName']))
        for index in table['indices']:
            connection.execute(index['createSql'].replace('${TABLE_NAME}', table['tableName']))


def shape(connection, tables):
    return {table: tuple(connection.execute(f'PRAGMA table_info(`{table}`)')) for table in tables}


before, after = schema(16), schema(17)
tables = [entity['tableName'] for entity in after['entities']]
ddl = re.findall(r'"""(CREATE TABLE[^\"]+)"""', (source / 'DeleteUndoSchema.kt').read_text())
assert len(ddl) == len(after['entities']) - len(before['entities']) == 5

with tempfile.TemporaryDirectory() as directory:
    path = Path(directory) / 'migration.sqlite'
    db = sqlite3.connect(path)
    create_tables(db, before)
    db.execute('''INSERT INTO proxy_groups (id, userOrder, ungrouped, name, type, subscription, `order`,
        isSelector, frontProxy, landingProxy, hostsOverride, directDnsOverride, dohEnabled, rewriteHosts)
        VALUES (8, 42, 0, 'group', 1, X'01020304', 0, 1, -1, -1, 'hosts', 'dns', 0, 1)''')
    db.executemany('''INSERT INTO proxy_entities (id, groupId, type, userOrder, tx, rx, status, ping, uuid, ssrBean)
        VALUES (?, 8, 27, ?, 123, 456, 2, 80, 'fixture', X'FF0008')''', ((i, i) for i in range(1, 1251)))
    original = list(db.execute('SELECT * FROM proxy_entities ORDER BY id'))
    group = db.execute('SELECT * FROM proxy_groups').fetchone()
    for sql in ddl:
        db.execute(sql)
    with sqlite3.connect(':memory:') as fresh:
        create_tables(fresh, after)
        assert shape(fresh, tables) == shape(db, tables)
    assert list(db.execute('SELECT * FROM proxy_entities ORDER BY id')) == original
    assert db.execute('SELECT * FROM proxy_groups').fetchone() == group

    columns = ', '.join(f'`{row[1]}`' for row in db.execute('PRAGMA table_info(proxy_entities)'))
    db.commit()
    db.setlimit(sqlite3.SQLITE_LIMIT_VARIABLE_NUMBER, 999)
    with db:
        batch = db.execute("INSERT INTO delete_undo_batches (kind, groupId, count, expiresAt) VALUES ('NODES', 8, 1250, 9000)").lastrowid
        for start in range(1, 1251, 400):
            ids = list(range(start, min(start + 400, 1251)))
            where = f"groupId = ? AND id IN ({', '.join('?' for _ in ids)})"
            db.execute(f'INSERT INTO undo_proxy_entities (batchId, {columns}) SELECT ?, {columns} FROM proxy_entities WHERE {where}', [batch, 8, *ids])
            db.execute(f'DELETE FROM proxy_entities WHERE {where}', [8, *ids])
    db.close()
    db = sqlite3.connect(path)
    assert db.execute('SELECT count(*) FROM proxy_entities').fetchone() == (0,)
    assert db.execute('SELECT count FROM delete_undo_batches WHERE id = ?', (batch,)).fetchone() == (1250,)
    with db:
        db.execute(f'INSERT INTO proxy_entities ({columns}) SELECT {columns} FROM undo_proxy_entities WHERE batchId = ?', (batch,))
        db.execute('DELETE FROM undo_proxy_entities WHERE batchId = ?', (batch,))
        db.execute('DELETE FROM delete_undo_batches WHERE id = ?', (batch,))
    assert list(db.execute('SELECT * FROM proxy_entities ORDER BY id')) == original
    db.close()

print('PASS: migration DDL matches schema 17, preserves v16 rows, and restores 1,250 rows after close/reopen with a 999-bind limit')
