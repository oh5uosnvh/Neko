#!/usr/bin/env python3
"""No Gradle: executes the production rule model, local defaults, quick outbound store and JUnit tests.
Android/Room annotations, app strings and DB factory alone are platform stubs.
Set ROUTES_KOTLIN_LIB to a directory containing the Kotlin compiler, JUnit 4 and Gson jars.
"""
from pathlib import Path
import os, re, subprocess, tempfile
root=Path(__file__).resolve().parents[1]
main=root/'NekoBox/app/src/main/java'
tests=root/'NekoBox/app/src/test/java'
lib=Path(os.environ.get('ROUTES_KOTLIN_LIB','/tmp/topology-kotlin-test/lib'))
cp=':'.join(str(p) for p in lib.glob('*.jar'))
work=Path(tempfile.mkdtemp(prefix='routes-jvm-')); stubs=work/'stubs'; stubs.mkdir()
def stub(name,text): (stubs/(name+'.kt')).write_text(text)
stub('Parcelable','package android.os\ninterface Parcelable')
stub('Parcelize','package kotlinx.parcelize\nannotation class Parcelize')
stub('Room','''package androidx.room
import kotlin.reflect.KClass
annotation class Entity(val tableName: String)
annotation class PrimaryKey(val autoGenerate: Boolean)
annotation class ColumnInfo(val defaultValue: String = "")
annotation class TypeConverters(vararg val value: KClass<*>)
annotation class Dao
annotation class Query(val value: String)
annotation class Delete
annotation class Insert
annotation class Update
''')
stub('Database','''package io.nekohasekai.sagernet.database
class StringCollectionConverter
class Profile { fun requireBean(): Any = Any() }
object ProfileManager { fun getProfile(id: Long): Profile? = null }
object DataStore { val hideNodeAddress = true; val rulesFirstCreate = false }
class ProxyDao { fun getById(id: Long): Profile? = null }
class Cursor : AutoCloseable { fun moveToFirst(): Boolean = error("DB stub"); override fun close() {} }
class SqlDb { fun query(sql: String): Cursor = error("DB stub") }
class OpenHelper { val readableDatabase: SqlDb get() = error("DB stub") }
class SagerDatabase {
 val openHelper = OpenHelper()
 fun rulesDao(): RuleEntity.Dao = error("No real database in unit test")
 fun proxyDao() = ProxyDao()
 fun runInTransaction(block: () -> Unit) = block()
 companion object { val rulesDao: RuleEntity.Dao get() = error("Inject DAO") }
}
''')
stub('Redactor','''package io.nekohasekai.sagernet.ipinfo
object AddressRedactor { fun beanTitle(bean: Any, hidden: Boolean) = "profile" }
''')
stub('Ktx','''package io.nekohasekai.sagernet.ktx
object App { fun getString(id: Int, vararg args: Any): String = "resource-$id" }
val app = App
''')
names=['RuleEntity','DefaultRouteStore','RetiredRouteCatalog']
sources=[main/f'io/nekohasekai/sagernet/database/{n}.kt' for n in names]
sources += [main/'io/nekohasekai/sagernet/ui/RouteOutboundStore.kt', main/'io/nekohasekai/sagernet/fmt/LegacyRouteRuleSets.kt']
strings=set()
for p in sources: strings.update(re.findall(r'R.string.(\w+)',p.read_text()))
stub('R','package io.nekohasekai.sagernet\nobject R { object string {\n'+''.join(f'const val {n} = {i}\n' for i,n in enumerate(sorted(strings)))+'}}')
classes=['DefaultRouteStoreTest','RouteQuickOutboundTest']
sources += [tests/f'io/nekohasekai/sagernet/group/{c}.kt' for c in classes]
subprocess.run(['java','-Xmx384m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',cp,'-d',str(work/'classes')]+[str(p) for p in stubs.glob('*.kt')]+[str(p) for p in sources],check=True)
subprocess.run(['java','-Xmx256m','-cp',str(work/'classes')+':'+cp,'org.junit.runner.JUnitCore']+['io.nekohasekai.sagernet.group.'+c for c in classes],check=True)
print('Production behavioral test classes:', ', '.join(classes))
print('Platform-only stubs in',work)
