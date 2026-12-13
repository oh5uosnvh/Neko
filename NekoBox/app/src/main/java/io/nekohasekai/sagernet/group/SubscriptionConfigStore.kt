package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.SagerNet
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.StringReader
import java.util.Properties
import okio.utf8Size
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.nodes.MappingNode
import org.yaml.snakeyaml.nodes.ScalarNode

/**
 * Metadata and raw body of a locally persisted subscription configuration snapshot,
 * modeled after FlClash's local profile configuration storage.
 *
 * @property groupId Owning [io.nekohasekai.sagernet.database.ProxyGroup] ID.
 * @property content Raw downloaded or user-edited subscription configuration text.
 * @property userAgent HTTP `User-Agent` that produced this snapshot (or `"local-edit"`).
 * @property updatedAtMs Epoch timestamp in milliseconds when the snapshot was written.
 * @property ownedProfileIds Ordered IDs created by the import of this document into a basic group.
 * @property editorYaml Optional YAML view retained alongside a plain node-list edit.
 */
class StoredSubscriptionConfig(
    val groupId: Long,
    val content: String,
    val userAgent: String,
    val updatedAtMs: Long,
    val ownedProfileIds: List<Long> = emptyList(),
    val editorYaml: String? = null,
    private val storedSizeBytes: Int? = null,
    originalYaml: String? = null,
    legacySource: Boolean = false,
) {
    val sizeBytes: Int get() = storedSizeBytes ?: content.utf8Size().toInt()
    internal val configurationText: String get() = editorYaml ?: content

    internal val originalYaml: String? by lazy {
        // Legacy file and clipboard imports shared the same marker. Do not guess their provenance.
        if (legacySource && userAgent.isNotEmpty() && userAgent != SubscriptionConfigStore.IMPORT_USER_AGENT &&
            userAgent != SubscriptionConfigFileStore.LOCAL_EDIT_USER_AGENT && editorYaml == null
        ) OriginalYamlSource.find(content) else originalYaml
    }
}

/**
 * Manages owner-only (`0600`) local storage of downloaded subscription configuration files
 * inside Android's `noBackupFilesDir` so private DoH tokens and node credentials are never
 * exported to cloud backups while remaining inspectable and editable by the user.
 */
class SubscriptionConfigFileStore(private val baseDirectory: File) {

    @Synchronized
    fun readImportedHosts(groupId: Long): String? = importedHostsFile(groupId).takeIf {
        groupId > 0L && it.isFile && it.length() <= MAX_CONFIG_BYTES
    }?.let { runCatching { it.readText() }.getOrNull() }

    @Synchronized
    fun saveImportedHosts(groupId: Long, content: String) {
        require(groupId > 0L)
        val bytes = content.encodeToByteArray()
        require(bytes.size <= MAX_CONFIG_BYTES)
        ensureDirectory()
        writeAtomically(importedHostsFile(groupId)) { it.write(bytes) }
    }

    /**
     * Atomically writes [content] and its metadata for [groupId].
     *
     * @throws IllegalArgumentException if [groupId] is non-positive or [content] exceeds [MAX_CONFIG_BYTES].
     */
    @Synchronized
    fun save(
        groupId: Long,
        content: String,
        userAgent: String,
        updatedAtMs: Long? = null,
        ownedProfileIds: List<Long> = emptyList(),
        editorYaml: String? = null,
        originalYaml: String? = null,
    ) {
        require(groupId > 0L) { "groupId must be positive" }
        require(ownedProfileIds.size <= MAX_OWNED_PROFILES && ownedProfileIds.all { it > 0L })
        val encoded = content.toByteArray(Charsets.UTF_8)
        require(encoded.size <= MAX_CONFIG_BYTES) {
            "Subscription configuration exceeds 8 MiB limit"
        }
        val yaml = editorYaml?.encodeToByteArray()
        require(yaml == null || yaml.size <= MAX_CONFIG_BYTES) { "Retained YAML exceeds 8 MiB limit" }
        // Most snapshots still contain their original source; avoid storing it twice.
        val separateOriginal = originalYaml?.takeUnless { it == content }?.encodeToByteArray()
        require(separateOriginal == null || separateOriginal.size <= MAX_CONFIG_BYTES)
        val timestamp = updatedAtMs ?: nextTimestamp(groupId)
        ensureDirectory()
        writeAtomically(snapshotFile(groupId)) { stream ->
            DataOutputStream(stream).apply {
                writeInt(SNAPSHOT_VERSION)
                writeLong(timestamp)
                writeUTF(userAgent)
                writeInt(ownedProfileIds.size)
                ownedProfileIds.forEach(::writeLong)
                writeInt(encoded.size)
                write(encoded)
                writeInt(yaml?.size ?: -1)
                if (yaml != null) write(yaml)
                writeInt(separateOriginal?.size ?: if (originalYaml != null) ORIGINAL_IS_BODY else -1)
                if (separateOriginal != null) write(separateOriginal)
                flush()
            }
        }
        configFile(groupId).delete()
        metaFile(groupId).delete()
    }

    // The editor uses this value as a revision. Same-millisecond writes and clock rollback
    // must still invalidate drafts opened against the preceding source.
    private fun nextTimestamp(groupId: Long): Long {
        val previous = read(groupId)?.updatedAtMs ?: 0L
        check(previous < Long.MAX_VALUE) { "Configuration revision exhausted" }
        return maxOf(System.currentTimeMillis(), previous + 1L)
    }

    /**
     * Reads the persisted subscription configuration for [groupId], or returns `null` if none exists.
     */
    @Synchronized
    fun read(groupId: Long): StoredSubscriptionConfig? {
        if (groupId <= 0L) return null
        val snapshot = snapshotFile(groupId)
        if (snapshot.isFile) return runCatching {
            DataInputStream(snapshot.inputStream().buffered()).use { input ->
                val version = input.readInt()
                check(version in 1..SNAPSHOT_VERSION)
                val timestamp = input.readLong()
                val userAgent = input.readUTF()
                val ownedProfileIds = if (version >= 2) {
                    val count = input.readInt()
                    check(count in 0..MAX_OWNED_PROFILES)
                    List(count) { input.readLong().also { check(it > 0L) } }
                } else emptyList()
                val size = input.readInt()
                check(size in 0..MAX_CONFIG_BYTES)
                val body = ByteArray(size).also(input::readFully)
                val editorYaml = if (version < 3) null else input.readInt().let { size ->
                    check(size in -1..MAX_CONFIG_BYTES)
                    if (size < 0) null else ByteArray(size).also(input::readFully).decodeToString()
                }
                val content = body.decodeToString()
                val original = if (version < 4) null else when (val originalSize = input.readInt()) {
                    -1 -> null
                    ORIGINAL_IS_BODY -> content
                    in 1..MAX_CONFIG_BYTES -> ByteArray(originalSize).also(input::readFully).decodeToString(throwOnInvalidSequence = true)
                    else -> error("Invalid original YAML size")
                }
                check(input.read() == -1)
                StoredSubscriptionConfig(groupId, content, userAgent, timestamp, ownedProfileIds, editorYaml, size,
                    originalYaml = original, legacySource = version < 4)
            }
        }.getOrNull()
        val file = configFile(groupId)
        if (!file.isFile || file.length() > MAX_CONFIG_BYTES) return null
        val content = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return null
        val props = metaFile(groupId).takeIf { it.isFile }?.let { mf ->
            runCatching {
                Properties().apply { mf.inputStream().use { load(it) } }
            }.getOrNull()
        }
        val userAgent = props?.getProperty("userAgent").orEmpty()
        val updatedAtMs = props?.getProperty("updatedAtMs")?.toLongOrNull()?.takeIf { it > 0L }
            ?: file.lastModified()
        return StoredSubscriptionConfig(
            groupId = groupId,
            content = content,
            userAgent = userAgent,
            updatedAtMs = updatedAtMs,
            legacySource = true,
        )
    }

    /**
     * Returns `true` if a local configuration file exists for [groupId].
     */
    @Synchronized
    fun exists(groupId: Long): Boolean = groupId > 0L &&
        (snapshotFile(groupId).isFile || configFile(groupId).isFile)

    /** Includes unreadable and incomplete legacy snapshots, but not separate imported Hosts. */
    @Synchronized
    internal fun hasSourceFiles(groupId: Long): Boolean = groupId > 0L &&
        (snapshotFile(groupId).exists() || configFile(groupId).exists() || metaFile(groupId).exists())

    @Synchronized
    fun restore(groupId: Long, previous: StoredSubscriptionConfig?) {
        if (previous != null) {
            save(groupId, previous.content, previous.userAgent, previous.updatedAtMs, previous.ownedProfileIds,
                previous.editorYaml, previous.originalYaml)
        } else {
            snapshotFile(groupId).delete()
            configFile(groupId).delete()
            metaFile(groupId).delete()
        }
    }

    /**
     * Returns `true` if the stored configuration for [groupId] was manually edited by the user.
     */
    fun isLocalEdit(groupId: Long): Boolean =
        groupId > 0L && read(groupId)?.userAgent == LOCAL_EDIT_USER_AGENT

    /**
     * Deletes any persisted configuration and metadata files for [groupId].
     */
    @Synchronized
    fun delete(groupId: Long) {
        if (groupId <= 0L) return
        runCatching { snapshotFile(groupId).delete() }
        runCatching { configFile(groupId).delete() }
        runCatching { metaFile(groupId).delete() }
        runCatching { importedHostsFile(groupId).delete() }
    }

    /**
     * Deletes all cached subscription configuration and metadata files across all groups
     * (used during full database reset / backup restore to prevent group ID cross-contamination).
     */
    @Synchronized
    fun deleteAll() {
        if (!baseDirectory.isDirectory) return
        baseDirectory.listFiles()?.forEach { file ->
            if (file.isFile && (file.name.startsWith("group_") || file.name.startsWith(".group_"))) {
                runCatching { file.delete() }
            }
        }
    }

    private fun configFile(groupId: Long): File = File(baseDirectory, "group_${groupId}.conf")

    private fun snapshotFile(groupId: Long): File = File(baseDirectory, "group_${groupId}.snapshot")

    private fun importedHostsFile(groupId: Long): File = File(baseDirectory, "group_${groupId}.hosts")

    private fun metaFile(groupId: Long): File = File(baseDirectory, "group_${groupId}.meta.json")

    private fun ensureDirectory() {
        check(baseDirectory.isDirectory || baseDirectory.mkdirs()) {
            "Unable to create subscription_configs directory"
        }
        restrictToOwner(baseDirectory, allowExecute = true)
    }

    private fun writeAtomically(target: File, write: (FileOutputStream) -> Unit) {
        val tempFile = File.createTempFile(".${target.name}.", ".tmp", baseDirectory)
        try {
            restrictToOwner(tempFile, allowExecute = false)
            FileOutputStream(tempFile).use { stream ->
                write(stream)
                stream.fd.sync()
            }
            // Same-directory rename replaces the old generation without an unlink gap.
            check(tempFile.renameTo(target)) { "Unable to commit ${target.name}" }
        } finally {
            if (tempFile.exists()) tempFile.delete()
        }
    }

    private fun restrictToOwner(file: File, allowExecute: Boolean) {
        if (!file.exists()) return
        file.setReadable(false, false)
        file.setWritable(false, false)
        file.setExecutable(false, false)
        file.setReadable(true, true)
        file.setWritable(true, true)
        if (allowExecute) {
            file.setExecutable(true, true)
        }
    }

    companion object {
        private const val SNAPSHOT_VERSION = 4
        private const val ORIGINAL_IS_BODY = -2
        private const val MAX_OWNED_PROFILES = 1_000_000
        const val MAX_CONFIG_BYTES = 8 * 1024 * 1024
        const val LOCAL_EDIT_USER_AGENT = "local-edit"
    }
}

/** Classify the external body, never a filename, User-Agent, MIME type, or editor draft. */
internal object OriginalYamlSource {
    fun find(body: String): String? {
        val text = body.removePrefix("\uFEFF")
        if (text.firstOrNull { !it.isWhitespace() } == '{' && isJson(text)) return null
        // SnakeYAML composes the document for detection only; do not print or normalize it.
        return GroupYamlDocument.originalClashYaml(body)
    }

    private fun isJson(text: String): Boolean = runCatching {
        JsonReader(StringReader(text)).use { reader ->
            reader.strictness = Strictness.STRICT
            reader.skipValue()
            reader.peek() == JsonToken.END_DOCUMENT
        }
    }.getOrDefault(false)
}

/**
 * Process-wide accessor and DNS-section locator for persisted subscription configurations.
 */
object SubscriptionConfigStore {
    const val LOCAL_EDIT_USER_AGENT = SubscriptionConfigFileStore.LOCAL_EDIT_USER_AGENT
    const val IMPORT_USER_AGENT = "imported"

    private val surgeGeneralRegex = Regex("""(?im)^[\t ]*(?:doh-server|dns-server|encrypted-dns-server)[\t ]*=""")

    private fun dnsRange(content: String): IntRange? {
        val cleaned = content.removePrefix("\uFEFF")
        val root = runCatching {
            Yaml(LoaderOptions().apply {
                maxAliasesForCollections = 8
                nestingDepthLimit = 20
            }).compose(StringReader(cleaned)) as? MappingNode
        }.getOrNull() ?: return null
        val entry = root.value.firstOrNull { (it.keyNode as? ScalarNode)?.value == "dns" } ?: return null
        val bom = content.length - cleaned.length
        // SnakeYAML mark indices count Unicode code points, EditText indices are UTF-16.
        val start = cleaned.offsetByCodePoints(0, entry.keyNode.startMark.index) + bom
        val end = cleaned.offsetByCodePoints(0, entry.valueNode.endMark.index) + bom
        return (start until end).takeUnless { it.isEmpty() }
    }

    private val delegate by lazy {
        SubscriptionConfigFileStore(File(SagerNet.application.noBackupFilesDir, "subscription_configs"))
    }

    fun save(
        groupId: Long, content: String, userAgent: String, ownedProfileIds: List<Long> = emptyList(),
        editorYaml: String? = null, originalYaml: String? = null,
    ) {
        delegate.save(groupId, content, userAgent, ownedProfileIds = ownedProfileIds,
            editorYaml = editorYaml, originalYaml = originalYaml)
    }

    internal fun restore(groupId: Long, previous: StoredSubscriptionConfig?) = delegate.restore(groupId, previous)

    internal fun readImportedHosts(groupId: Long): String? = delegate.readImportedHosts(groupId)

    internal fun saveImportedHosts(groupId: Long, content: String) = delegate.saveImportedHosts(groupId, content)

    fun read(groupId: Long): StoredSubscriptionConfig? = delegate.read(groupId)

    fun exists(groupId: Long): Boolean = delegate.exists(groupId)

    internal fun hasSourceFiles(groupId: Long): Boolean = delegate.hasSourceFiles(groupId)

    fun isLocalEdit(groupId: Long): Boolean = delegate.isLocalEdit(groupId)

    fun delete(groupId: Long) {
        delegate.delete(groupId)
    }

    fun deleteAll() {
        delegate.deleteAll()
    }

    /**
     * Finds the character offset of the `dns:` block (YAML/JSON) or `doh-server`/`dns-server`
     * directive (Surge `.conf`) inside [content], or `-1` if not present.
     */
    fun findDnsSectionOffset(content: String): Int {
        return dnsRange(content)?.first ?: surgeGeneralRegex.find(content)?.range?.first ?: -1
    }

    /**
     * Extracts a human-readable snippet of the `dns:` section (up to 60 lines) from [content]
     * for quick inspection inside the Private DNS manager dialog.
     */
    fun extractDnsSectionSnippet(content: String): String? {
        dnsRange(content)?.let { range ->
            val end = minOf(range.last + 1, range.first + 16_384)
            val lines = content.substring(range.first, end).lineSequence().take(61).toList()
            return lines.take(60).joinToString("\n").trimEnd() +
                if (lines.size > 60 || end <= range.last) "\n…" else ""
        }
        val surgeLines = content.removePrefix("\uFEFF").lineSequence()
            .map { it.trim() }
            .filter {
                surgeGeneralRegex.containsMatchIn(it)
            }
            .take(20)
            .toList()
        return surgeLines.joinToString("\n").takeIf { it.isNotEmpty() }
    }
}
