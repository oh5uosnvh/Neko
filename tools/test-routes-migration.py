#!/usr/bin/env python3
"""Exercise the actual 13->14 SQL against a synthetic SQLite v13 database; no user data."""
from pathlib import Path
import json, re, sqlite3, xml.etree.ElementTree as ET
root=Path(__file__).resolve().parents[1]
app=root/'NekoBox/app'
schema=app/'schemas/io.nekohasekai.sagernet.database.SagerDatabase'
v13=json.loads((schema/'13.json').read_text())['database']
v14=json.loads((schema/'14.json').read_text())['database']
db=sqlite3.connect(':memory:')
for e in v13['entities']: db.execute(e['createSql'].replace('${TABLE_NAME}',e['tableName']))
# Populate every old column so any destructive rewrite of profiles/groups/rules is detected.
for entity in v13['entities']:
    values=[]
    for field in entity['fields']:
        if field['columnName']=='id': value=7
        elif field['affinity']=='INTEGER': value=1
        elif field['affinity']=='BLOB': value=b'fixture-private-group-v3-opaque'
        else: value='fixture-'+field['columnName']
        values.append(value)
    cols=','.join('`'+f['columnName']+'`' for f in entity['fields'])
    db.execute('INSERT INTO '+entity['tableName']+' ('+cols+') VALUES ('+','.join('?' for _ in values)+')',values)
old={e['tableName']:db.execute('SELECT * FROM '+e['tableName']).fetchall() for e in v13['entities']}
source=(app/'src/main/java/io/nekohasekai/sagernet/database/SagerDatabase.kt').read_text()
block=source.split('val MIGRATION_13_14')[1].split('val MIGRATION_14_15')[0]
commands=re.findall(r'database.execSQL\("([^"\n]+)"\)',block)
assert len(commands)==6
for command in commands: db.execute(command)
for e in v13['entities']:
    cols=','.join('`'+f['columnName']+'`' for f in e['fields'])
    assert db.execute('SELECT '+cols+' FROM '+e['tableName']).fetchall()==old[e['tableName']]
assert db.execute('SELECT builtinKey,sourceUrl,subscriptionState,lastUpdateError,cachedRuleCount,skippedRuleCount FROM rules').fetchone()==('','','','',0,0)
for e in v14['entities']:
    actual={row[1]:(row[2],bool(row[3]),row[4]) for row in db.execute('PRAGMA table_info('+e['tableName']+')')}
    expected={f['columnName']:(f['affinity'],f['notNull'],f.get('defaultValue')) for f in e['fields']}
    assert actual==expected,(e['tableName'],actual,expected)
# Exercise the actual 19->20 deletion SQL on sparse IDs and mixed ownership.
db.execute("ALTER TABLE rules ADD COLUMN legacyRuleSets TEXT NOT NULL DEFAULT ''")
retire=re.search(r'MIGRATION_19_20.*?database.execSQL\("""(.*?)"""',source,re.S)[1]
fields=v14['entities'][[e['tableName'] for e in v14['entities']].index('rules')]['fields']
blank={f['columnName']: (0 if f['affinity']=='INTEGER' else '') for f in fields}
base='https://fastly.jsdelivr.net/gh/blackmatrix7/ios_rule_script@master/rule/Clash/'
def put(id, name, **overrides):
    values=dict(blank, id=id, name=name, userOrder=1000-id, enabled=1,
                builtinKey='remote_'+name.lower(), sourceUrl=f'{base}{name}/{name}.yaml')
    values.update(overrides)
    db.execute(f"INSERT INTO rules({','.join(values)}) VALUES ({','.join('?' for _ in values)})",tuple(values.values()))
put(17,'Google',domains='\n'.join(f'full:g{i}.test' for i in range(695)),cachedRuleCount=695,subscriptionState='ready')
put(94,'Twitter',ip='\n'.join(f'192.0.2.{i}' for i in range(33)),cachedRuleCount=33,subscriptionState='stale',lastUpdateError='failed')
put(101,'Facebook',subscriptionState='waiting',lastUpdateError='failed')
put(123,'Apple')
put(16,'Google',builtinKey='',domains='full:manual.test',outbound=78)
put(20,'Google',builtinKey='remote_other')
put(22,'Renamed',builtinKey='remote_google',sourceUrl=base+'Google/Google.yaml')
put(31,'Google',sourceUrl='https://mine.test/custom')
put(37,'Google',packages='com.example.app',cachedRuleCount=695)
put(44,'Google',outbound=78,cachedRuleCount=695)
put(47,'Google',domains='full:manual.test')
put(69,'Google',enabled=0)
expected=[row for row in db.execute('SELECT * FROM rules ORDER BY id') if row[0] not in (17,94,101,123)]
for _ in range(2):
    for name in ['Google','Twitter','Facebook','Apple']:
        db.execute(retire,('remote_'+name.lower(),name,f'{base}{name}/{name}.yaml'))
    assert list(db.execute('SELECT * FROM rules ORDER BY id'))==expected
print('PASS: cached Google 695, Twitter 33, sparse/failed/empty cards retire; all manual rows preserved byte-for-byte')
for lang in ['values','values-zh-rCN']:
    seen={}
    for file in (app/'src/main/res'/lang).glob('*.xml'):
        for elem in ET.parse(file).getroot():
            name=elem.get('name')
            if name and name.startswith('route_'):
                key=(elem.tag,name)
                assert key not in seen, (key,seen.get(key),file)
                seen[key]=file
android='{http://schemas.android.com/apk/res/android}'
attrs='{http://schemas.android.com/apk/res-auto}'
res=app/'src/main/res'
menu=ET.parse(res/'menu/add_route_menu.xml').getroot()
assert [item.get(android+'id') for item in menu]==['@+id/action_new_route','@+id/action_reset_route','@+id/action_manage_assets']
preferences=ET.parse(res/'xml/route_preferences.xml').getroot()
keys={node.get(attrs+'key') for node in preferences.iter()}
assert {'routeRuleUrl','routeRemoteSource','routeRemoteUpdate'}.isdisjoint(keys)
assert {'routePackages','routeDomain','routeOutbound','serverConfig'} <= keys
warning=ET.parse(res/'layout/layout_empty_route.xml').getroot()
assert warning.find('.//TextView').get(android+'textStyle')=='bold'
backup={node.get(android+'id'):node for node in ET.parse(res/'layout/backup_unified.xml').iter()
        if node.get(android+'id')}
for key in ['webdav_settings', 'backup_to_webdav', 'restore_from_webdav']:
    button=backup['@+id/'+key]
    assert button.get(android+'layout_height') == '44dp'
    for attr in ['style', attrs+'cornerRadius', attrs+'backgroundTint']:
        assert button.get(attr)==backup['@+id/action_import_file'].get(attr), (key, attr)
print('PASS: removed rule URL, route warning/menu, WebDAV button style')
fragment=(app/'src/main/java/io/nekohasekai/sagernet/ui/RouteFragment.kt').read_text()
assert 'GroupDragScroll.pixels(recyclerView, viewSizeOutOfBounds)' in fragment
assert 'R.menu.add_route_menu' in fragment and 'rulesDao.reset()' not in fragment
assert 'ChoiceMenuPopup' not in fragment
assert 'FlMenu.show' in (app/'src/main/java/io/nekohasekai/sagernet/ui/RouteOutboundMenu.kt').read_text()
group_codec=(app/'src/main/java/io/nekohasekai/sagernet/database/ProxyGroup.kt').read_text()
assert 'output.writeInt(version)' in group_codec and 'else -> 4' in group_codec and 'if (version >= 3)' in group_codec
print('PASS: actual migration SQL preserves all v13 fields and opaque blobs, matches v14 schema')
print('PASS: new metadata defaults; route resource uniqueness; single toolbar action; FlMenu/drag API; group v3 compatibility')
