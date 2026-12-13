package io.nekohasekai.sagernet.group

import com.google.gson.JsonParser
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.fmt.KryoConverters
import java.io.DataOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.DigestOutputStream
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import moe.matsuri.nb4a.proxy.config.ConfigBean

/** A local draft derived from persisted rows, with no claim about the original import. */
internal data class RecoveredGroupConfig(val content: String, val profileIds: List<Long>) {
    companion object {
        suspend fun from(
            profiles: List<ProxyEntity>, preserveNativeGraph: Boolean = false, retained: String? = null,
        ): RecoveredGroupConfig? {
            if (preserveNativeGraph) {
                val profile = profiles.singleOrNull()
                val native = profile?.configBean
                if (native != null) {
                    val exact = attempt {
                        val source = native.config.orEmpty()
                        if (!source.trimStart().startsWith('{')) return@attempt null
                        val parsed = RawUpdater.validateEditableConfig(source, preserveJsonGraph = true).singleOrNull() as? ConfigBean
                            ?: return@attempt null
                        if (JsonParser.parseString(source) != JsonParser.parseString(parsed.config.orEmpty())) return@attempt null
                        parsed.config = source // Compare every row-only field after restoring document whitespace.
                        source.takeIf { SubscriptionEditorFormat.sameNode(native, parsed) }
                    }
                    // The older Basic native-graph case still has the exact original JSON.
                    if (exact != null) return RecoveredGroupConfig(exact, listOf(profile.id))
                }
            }
            // Chains refer to row IDs and cannot be owned by a text document. For all other
            // rows construct one complete document or fail; never truncate the group to fit.
            val rows = editableRows(profiles)
            if (rows.isEmpty()) return null
            val draft = SubscriptionEditorFormat.nodeDocument(rows.map { it.requireBean() }, retained)
            return RecoveredGroupConfig(draft.text, rows.map { it.id })
        }

        private suspend fun <T> attempt(block: suspend () -> T): T? = try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

        fun editableRows(profiles: List<ProxyEntity>) = ordered(profiles).filter { it.haveLink() }

        private fun ordered(profiles: List<ProxyEntity>) = profiles.sortedWith(compareBy({ it.userOrder }, { it.id }))

        /** Fingerprint of the rows behind a recovered draft, independent of the source revision. */
        fun revision(group: ProxyGroup, profiles: List<ProxyEntity>): Long {
            val digest = MessageDigest.getInstance("SHA-256")
            val sink = object : OutputStream() {
                override fun write(b: Int) = Unit
                override fun write(b: ByteArray, off: Int, len: Int) = Unit
            }
            DataOutputStream(DigestOutputStream(sink, digest)).use { out ->
                fun writeBean(bytes: ByteArray) {
                    out.writeInt(bytes.size)
                    out.write(bytes)
                }
                writeBean(KryoConverters.serialize(group))
                for (profile in ordered(profiles)) {
                    out.writeLong(profile.id)
                    out.writeLong(profile.userOrder)
                    out.writeInt(profile.type)
                    writeBean(KryoConverters.serialize(runCatching { profile.requireBean() }.getOrNull()))
                }
            }
            return ByteBuffer.wrap(digest.digest()).long or Long.MIN_VALUE
        }
    }
}
