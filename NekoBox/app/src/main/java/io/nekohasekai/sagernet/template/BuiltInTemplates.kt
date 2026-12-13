package io.nekohasekai.sagernet.template

import android.content.Context
import android.util.AtomicFile
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.fmt.AbstractBean
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

object BuiltInTemplates {
    enum class Kind(internal val fileName: String) {
        CONFIG("config.yaml"), REGION("region.yaml"), FLAG("flag.yaml"), ORDER("order.yaml"),
        FILTER("filter.txt"), SCRIPT("conversion.txt"),
    }

    class TemplateException internal constructor(val kind: Kind, private val error: Error) :
        IllegalArgumentException(error.name) {
        fun localizedMessage(context: Context): String = context.getString(error.stringId)
    }

    internal enum class Error(val stringId: Int) {
        READ(R.string.template_error_read), WRITE(R.string.template_error_write),
        INVALID(R.string.template_error_invalid), SIZE(R.string.template_error_size),
    }

    /** Holds only the sort criteria. Equal keys intentionally preserve the original order. */
    class SortKey internal constructor(
        internal val region: Int,
        internal val priority: Int,
        private val protocol: Int,
        private val core: String,
        private val numbers: List<String>,
        internal val family: String = "",
        internal val isNotice: Boolean = false,
        internal val hasRegion: Boolean = !isNotice,
    ) : Comparable<SortKey> {
        override fun compareTo(other: SortKey): Int {
            region.compareTo(other.region).let { if (it != 0) return it }
            priority.compareTo(other.priority).let { if (it != 0) return it }
            protocol.compareTo(other.protocol).let { if (it != 0) return it }
            core.compareTo(other.core).let { if (it != 0) return it }
            for (index in 0 until minOf(numbers.size, other.numbers.size)) {
                val left = numbers[index]
                val right = other.numbers[index]
                left.length.compareTo(right.length).let { if (it != 0) return it }
                left.compareTo(right).let { if (it != 0) return it }
            }
            return numbers.size.compareTo(other.numbers.size)
        }
    }

    private const val DIRECTORY = "built-in-templates"
    private val lock = Any()

    fun read(context: Context, kind: Kind): String = synchronized(lock) {
        try {
            val store = store(context, kind)
            val stream = try {
                store.openRead()
            } catch (e: FileNotFoundException) {
                if (store.baseFile.exists() || File("${store.baseFile.path}.bak").exists()) throw e
                context.assets.open("$DIRECTORY/${kind.fileName}")
            }
            stream.use { readBounded(kind, it) }
        } catch (_: IOException) {
            throw TemplateException(kind, Error.READ)
        }
    }

    /** Validates editor input and throws a content-free [TemplateException] for invalid drafts. */
    fun validate(kind: Kind, text: String) {
        if (text.length > TemplateText.MAX_BYTES) throw TemplateException(kind, Error.SIZE)
        val bytes = try {
            text.encodeToByteArray(throwOnInvalidSequence = true)
        } catch (_: java.nio.charset.CharacterCodingException) {
            throw TemplateException(kind, Error.INVALID)
        }
        if (bytes.size > TemplateText.MAX_BYTES) throw TemplateException(kind, Error.SIZE)
        parse(kind, text)
    }

    fun save(context: Context, kind: Kind, text: String) {
        validate(kind, text)
        synchronized(lock) {
            val store = store(context, kind)
            try {
                val output = store.startWrite()
                try {
                    output.write(text.encodeToByteArray())
                    store.finishWrite(output)
                } catch (e: IOException) {
                    store.failWrite(output)
                    throw e
                }
                // AtomicFile may log a rename failure without throwing.
                if (store.openRead().use { readBounded(kind, it) } != text) {
                    throw TemplateException(kind, Error.WRITE)
                }
            } catch (_: IOException) {
                throw TemplateException(kind, Error.WRITE)
            }
        }
    }

    fun formatName(context: Context, name: String): String = rules(context).name(name)

    /** Load once, then compute one lightweight key per name/protocol pair. */
    fun ordering(context: Context): (name: String, protocol: String) -> SortKey = rules(context)::key

    internal fun orderedIds(keys: List<Pair<Long, SortKey>>): List<Long> {
        // Only matched nodes exchange source slots. Subscription notices and unclassified
        // names retain their positions even when they appear between two matched nodes.
        val nodes = keys.filterTo(ArrayList()) { it.second.hasRegion }
        val familyPriority = HashMap<String, Int>()
        for ((_, key) in nodes) {
            if (key.family.isEmpty()) continue
            familyPriority[key.family] = minOf(familyPriority[key.family] ?: Int.MAX_VALUE, key.priority)
        }
        if (familyPriority.size < 2) {
            nodes.sortBy { it.second }
        } else {
            // A family takes its best line priority, then stays together inside each region.
            nodes.sortWith(compareBy<Pair<Long, SortKey>> { it.second.region }
                .thenBy { familyPriority[it.second.family] ?: Int.MAX_VALUE }
                .thenBy { it.second.family }
                .thenBy { it.second })
        }
        val sorted = nodes.iterator()
        return keys.map { (id, key) -> if (key.hasRegion) sorted.next().first else id }
    }

    internal fun formatImported(context: Context, beans: List<AbstractBean>) {
        if (beans.isEmpty()) return
        val rules = rules(context)
        beans.forEach { bean -> bean.name?.let { bean.name = rules.name(it) } }
    }

    @Suppress("UNCHECKED_CAST") // The two map types are verified by TemplateText.
    internal fun rules(context: Context): TemplateRules = synchronized(lock) {
        TemplateRules(
            parse(Kind.REGION, read(context, Kind.REGION)) as Map<String, List<String>>,
            parse(Kind.FLAG, read(context, Kind.FLAG)) as Map<String, String>,
            parse(Kind.ORDER, read(context, Kind.ORDER)) as TemplateOrder,
        )
    }

    private fun parse(kind: Kind, text: String): Any? = try {
        TemplateText.parse(kind, text)
    } catch (_: RuntimeException) {
        // A YAML exception can contain excerpts of the original text.
        throw TemplateException(kind, Error.INVALID)
    }

    private fun store(context: Context, kind: Kind): AtomicFile =
        AtomicFile(File(File(context.noBackupFilesDir, DIRECTORY), kind.fileName))

    private fun readBounded(kind: Kind, input: InputStream): String {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (bytes.size() + count > TemplateText.MAX_BYTES) throw TemplateException(kind, Error.SIZE)
            bytes.write(buffer, 0, count)
        }
        return bytes.toByteArray().decodeToString(throwOnInvalidSequence = true)
    }
}
