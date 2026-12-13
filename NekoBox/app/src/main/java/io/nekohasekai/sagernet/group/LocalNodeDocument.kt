package io.nekohasekai.sagernet.group

import android.content.ContentResolver
import android.net.Uri
import android.os.CancellationSignal
import android.provider.OpenableColumns
import io.nekohasekai.sagernet.fmt.AbstractBean
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipInputStream

internal object LocalNodeDocument {
    private const val MAX_ZIP_ENTRY_BYTES = 2 * 1024 * 1024
    const val MAX_ZIP_BYTES = 16 * 1024 * 1024
    private const val MAX_ZIP_ENTRIES = 256
    internal data class LocalFile(val name: String?, val bytes: ByteArray)

    data class ParsedFile(
        val nodes: List<AbstractBean>,
        val sidebands: GroupYamlSidebands,
        val source: String?,
        val expandedBytes: Int = 0,
    )

    suspend fun append(file: LocalFile, targetId: Long, single: Boolean): Int {
        val parsed = parseFile(file, appendFile = true)
        if (parsed.nodes.isEmpty()) return 0
        // A ZIP or multiple documents have no single source. Leave the editor in row-recovery
        // mode, or leave an existing owned snapshot alone. Do not concatenate YAML/JSON text.
        return GroupDnsManagement.importProfiles(
            targetId, parsed.nodes, parsed.sidebands, parsed.source.takeIf { single }, file.name, appendFile = true,
        ).size
    }

    suspend fun parseFile(
        file: LocalFile, expansionLimit: Int = MAX_ZIP_BYTES, nodeLimit: Int = 20_000,
        appendFile: Boolean = false,
    ): ParsedFile {
        val job = currentCoroutineContext()
        val nodes = mutableListOf<AbstractBean>()
        var sidebands = GroupYamlSidebands.Empty
        suspend fun parse(text: String, name: String) {
            job.ensureActive()
            val found = RawUpdater.parseRaw(text, name).orEmpty()
            job.ensureActive()
            if (found.size > nodeLimit - nodes.size) throw InputLimit()
            if (found.isNotEmpty()) {
                nodes.addAll(found)
                val fields = GroupYamlSidebands.read(text)
                sidebands = if (appendFile) sidebands.mergeForAppend(fields) else sidebands.merged(fields)
            }
        }
        val isZip = file.name?.endsWith(".zip", ignoreCase = true) == true ||
            file.bytes.let { it.size >= 4 && it[0] == 0x50.toByte() && it[1] == 0x4b.toByte() &&
                (it[2] == 3.toByte() && it[3] == 4.toByte() || it[2] == 5.toByte() && it[3] == 6.toByte()) }
        if (!isZip) {
            if (file.bytes.size > SubscriptionConfigFileStore.MAX_CONFIG_BYTES) throw InputLimit()
            val text = file.bytes.decodeToString(throwOnInvalidSequence = true)
            parse(text, file.name.orEmpty())
            return ParsedFile(nodes, sidebands, text)
        }
        var total = 0
        val maxExpanded = minOf(expansionLimit, MAX_ZIP_BYTES)
        ZipInputStream(file.bytes.inputStream()).use { zip ->
            var entries = 0
            while (true) {
                job.ensureActive()
                val entry = zip.nextEntry ?: break
                if (++entries > MAX_ZIP_ENTRIES) throw InputLimit()
                // Bound even directory records because getNextEntry would otherwise drain them.
                val bytes = readBoundedBytes(zip, minOf(maxExpanded - total, MAX_ZIP_ENTRY_BYTES)) { job.ensureActive() }
                total += bytes.size
                if (!entry.isDirectory) parse(bytes.decodeToString(throwOnInvalidSequence = true), entry.name)
            }
        }
        // An archive may contain multiple independent configurations: as in single-file import,
        // there is no single editable source for the whole archive. Retain sidebands and nodes.
        return ParsedFile(nodes, sidebands, null, total)
    }

    suspend fun readLocalFile(resolver: ContentResolver, uri: Uri, limit: Int): LocalFile =
        suspendCancellableCoroutine { continuation ->
            val signal = CancellationSignal()
            val ownedStream = AtomicReference<InputStream?>()
            continuation.invokeOnCancellation {
                runCatching { signal.cancel() }
                runCatching { ownedStream.getAndSet(null)?.close() }
            }
            continuation.resumeWith(runCatching {
                val checkpoint = { continuation.context.ensureActive() }
                checkpoint()
                require(uri.scheme == ContentResolver.SCHEME_CONTENT) { "Expected a document URI" }
                val name = try {
                    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null, signal)?.use { cursor ->
                        val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
                    }
                } catch (_: UnsupportedOperationException) {
                    null // A readable stream does not require display-name metadata.
                }
                checkpoint()
                val descriptor = resolver.openAssetFileDescriptor(uri, "r", signal)
                    ?: throw IOException("Cannot open document")
                val stream = try {
                    descriptor.createInputStream()
                } catch (failure: Throwable) {
                    runCatching { descriptor.close() }
                    throw failure
                }
                ownedStream.set(stream)
                try {
                    LocalFile(name, readBoundedBytes(stream, limit, checkpoint))
                } finally {
                    ownedStream.getAndSet(null)?.close()
                }
            })
        }

    class InputLimit : IOException("Import file exceeds size limit")

    internal fun readBoundedBytes(input: InputStream, limit: Int, checkpoint: () -> Unit): ByteArray {
        val output = ByteArrayOutputStream(minOf(limit, DEFAULT_BUFFER_SIZE))
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            checkpoint()
            val count = input.read(buffer, 0, minOf(buffer.size, limit - output.size() + 1))
            checkpoint()
            if (count < 0) return output.toByteArray()
            if (count == 0) throw IOException("Document stream made no progress")
            if (count > limit - output.size()) throw InputLimit()
            output.write(buffer, 0, count)
        }
    }
}
