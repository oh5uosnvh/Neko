package io.nekohasekai.sagernet.backup

import com.esotericsoftware.kryo.io.ByteBufferInput
import com.esotericsoftware.kryo.io.ByteBufferOutput
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyEntity.Companion.TYPE_ANYTLS
import io.nekohasekai.sagernet.database.ProxyEntity.Companion.TYPE_HTTP
import io.nekohasekai.sagernet.database.ProxyEntity.Companion.TYPE_JUICITY
import io.nekohasekai.sagernet.database.ProxyEntity.Companion.TYPE_SNELL
import io.nekohasekai.sagernet.database.ProxyEntity.Companion.TYPE_SSH
import io.nekohasekai.sagernet.database.ProxyEntity.Companion.TYPE_SS
import io.nekohasekai.sagernet.database.ProxyEntity.Companion.TYPE_TROJAN
import io.nekohasekai.sagernet.database.ProxyEntity.Companion.TYPE_VMESS
import io.nekohasekai.sagernet.group.GroupHosts

/** Official 1.4.2, Starifly 1.4.2-rev-24 and Neko-UI 1.4.2-mg-pre26 write profile v0. */
internal object LegacyProfileBackup {
    private fun unsupported(feature: String): Nothing =
        throw LegacyBackupException("Unsupported legacy $feature; no data was changed")

    private val upstreamTypes = setOf(0, 1, 2, 3, 4, 6, 7, 8, 9, 15, 17, 18, 19, 20, 21, 22, 23, 24, 998, 999)

    fun decode(bytes: ByteArray, groups: Map<Long, LegacyBackupCodec.Group>): ProxyEntity {
        val input = ByteBufferInput(bytes)
        val version = input.readInt()
        val id = input.readLong()
        val groupId = input.readLong()
        val group = requireNotNull(groups[groupId]) { "Backup profile references missing group" }
        if (group.format == LegacyBackupCodec.Format.CURRENT) {
            input.setPosition(0)
            return ProxyEntity().apply {
                deserializeFromBufferStrict(input)
                require(input.position() == bytes.size) { "Trailing profile payload" }
            }
        }
        require(version == 0) { "Unexpected legacy profile version" }
        val oldType = input.readInt()
        val upstream = group.format == LegacyBackupCodec.Format.UPSTREAM
        // The releases share group/profile v0; only Starifly emits IDs 3, 23 and 24.
        val type = if (upstream) {
            if (oldType !in upstreamTypes) unsupported("upstream profile type $oldType")
            when (oldType) {
                23 -> TYPE_JUICITY
                24 -> TYPE_SNELL
                else -> oldType
            }
        } else Pre26ProfileBackup.targetType(oldType)
        val profile = ProxyEntity(id = id, groupId = groupId, type = type, userOrder = input.readLong(),
            tx = input.readLong(), rx = input.readLong(), status = input.readInt(), ping = input.readInt(),
            uuid = input.readString().orEmpty(), error = input.readString())
        val size = input.readVarInt(true)
        require(size > 0 && size == bytes.size - input.position() - 1) { "Invalid legacy profile payload size" }
        val rawPayload = input.readBytes(size)
        val payload = if (upstream) adaptBean(type, rawPayload) else Pre26ProfileBackup.adaptBean(oldType, rawPayload)
        profile.dirty = when (input.readByte().toInt()) {
            0 -> false
            1 -> true
            else -> unsupported("profile dirty flag")
        }
        profile.putByteArrayForBackup(payload) { extraVersion, snapshot, source ->
            if (upstream) require(extraVersion == 1) { "Unsupported upstream profile trailer" }
            if (!upstream && extraVersion >= 2 && (!snapshot.isNullOrBlank() ||
                    (group.dnsSource == "file" && source == "file"))) {
                val sameAsGroup = try {
                    GroupHosts.loadDocument(snapshot.orEmpty()) == GroupHosts.loadDocument(group.dnsSnapshot.orEmpty())
                } catch (_: IllegalArgumentException) { false }
                if (!sameAsGroup) unsupported("per-profile DNS policy")
            }
        }
        if (!upstream) Pre26ProfileBackup.adaptHostsMapping(oldType, profile.requireBean())
        return profile
    }

    // Fork beans have incompatible layouts even though the outer profile framing matches.
    internal fun adaptBean(type: Int, bytes: ByteArray, pre26: Boolean = false): ByteArray {
        val input = ByteBufferInput(bytes)
        val version = input.readInt()
        val out = ByteBufferOutput(128, -1)
        fun string() { out.writeString(input.readString()) }
        fun int() { out.writeInt(input.readInt()) }
        fun bool() { out.writeBoolean(input.readBoolean()) }
        fun address() { string(); int() }
        when {
            type == TYPE_SNELL -> {
                require(version in 1..4) { "Unsupported legacy Snell bean version" }
                out.writeInt(3); address(); string()
                val protocolVersion = input.readInt()
                if (protocolVersion !in 4..6) unsupported("Snell protocol version")
                out.writeInt(protocolVersion)
                val obfsMode = input.readString()
                val obfsHost = input.readString()
                // Upstream v4/v5 suppresses the exact "tls" mode; preserve that effective setting.
                val suppressedTls = protocolVersion in 4..5 && obfsMode == "tls"
                out.writeString(if (suppressedTls) "" else obfsHost)
                out.writeString(if (suppressedTls) "none" else obfsMode)
                val reuse = input.readBoolean()
                val network = if (version >= 2) input.readString().orEmpty() else ""
                val userKey = if (version >= 3) input.readString() else ""
                val mode = if (version >= 3) input.readString() else ""
                val quicProxy = version >= 4 && input.readBoolean()
                if (quicProxy) unsupported("Snell QUIC mode")
                if (network !in setOf("", "tcp", "udp", "tcp,udp", "udp,tcp")) unsupported("Snell network")
                out.writeString(""); out.writeString(mode); out.writeString(userKey)
                // The current Snell builder hardcodes reuse=true and has no network field in its bean.
                // Preserve the source options through the existing custom-outbound merge, whose existing
                // explicit overrides must take precedence over generated fields, just as in Starifly.
                val trailerVersion = input.readInt()
                require(if (pre26) trailerVersion in 1..3 else trailerVersion == 1) { "Unsupported Snell profile trailer" }
                out.writeInt(trailerVersion)
                string() // profile name
                val custom = input.readString()
                if (!reuse || network == "tcp" || network == "udp") {
                    val json = if (custom.isNullOrBlank()) JsonObject() else {
                        val parsed = try {
                            JsonParser.parseString(custom)
                        } catch (_: JsonParseException) {
                            unsupported("Snell custom outbound JSON")
                        }
                        when {
                            parsed.isJsonNull -> JsonObject() // the existing merge ignores a null root
                            parsed.isJsonObject -> parsed.asJsonObject
                            else -> unsupported("Snell custom outbound JSON")
                        }
                    }
                    if (!reuse && !json.has("reuse")) json.addProperty("reuse", false)
                    if ((network == "tcp" || network == "udp") && !json.has("network")) json.addProperty("network", network)
                    out.writeString(json.toString())
                } else out.writeString(custom)
            }
            type == TYPE_SSH && !pre26 -> return Pre26ProfileBackup.adaptSshV0(bytes)
            type == TYPE_ANYTLS -> {
                require(version in 0..1) { "Unsupported upstream AnyTLS bean version" }
                out.writeInt(3); address(); repeat(5) { string() }; bool(); string()
                // Starifly v1 adds Reality to official v0, unlike MG's v1 idle-session layout.
                val publicKey = if (version == 1) input.readString() else ""
                val shortId = if (version == 1) input.readString() else ""
                out.writeString(""); out.writeString("")
                out.writeInt(0); out.writeString("")
                // Neither upstream has a certificate pin. Do not run MG's old fingerprint heuristic.
                out.writeString("")
                out.writeString(publicKey); out.writeString(shortId)
            }
            type == TYPE_SS && version in 3..5 -> {
                out.writeInt(2); address(); repeat(3) { string() }; bool()
                val enabled = input.readBoolean(); input.readBoolean(); input.readInt(); input.readInt()
                if (enabled) unsupported("Shadowsocks Mux")
                // The source only applies these when mux is enabled. Disabled presets do not
                // prevent importing a working non-mux profile.
                if (version >= 4) repeat(3) { input.readInt() }
                if (version >= 5) { input.readBoolean(); repeat(2) { input.readInt() } }
            }
            type == TYPE_VMESS || type == TYPE_TROJAN || type == TYPE_HTTP -> {
                val fastUpField = type == TYPE_TROJAN && pre26 && version == 3
                val inner = when (type) {
                    TYPE_TROJAN -> {
                        require(version == 2 || fastUpField) { "Unsupported legacy Trojan bean version" }
                        out.writeInt(version)
                        input.readInt()
                    }
                    TYPE_HTTP -> {
                        require(version == 0) { "Unsupported legacy HTTP bean version" }
                        out.writeInt(version)
                        input.readInt()
                    }
                    else -> version
                }
                require(inner in 3..10) { "Unsupported upstream V2Ray bean version" }
                writeV2Ray(input, out, inner, type == TYPE_VMESS)
                if (type == TYPE_TROJAN) string() // Trojan password
                if (fastUpField) string()
                if (type == TYPE_HTTP) repeat(2) { string() } // HTTP username and password
            }
            else -> return bytes
        }
        out.writeBytes(input.readBytes(bytes.size - input.position())) // abstract bean trailer
        return out.toBytes()
    }

    private fun writeV2Ray(input: ByteBufferInput, out: ByteBufferOutput, version: Int, vmess: Boolean) {
        fun string() { out.writeString(input.readString()) }
        fun int() { out.writeInt(input.readInt()) }
        fun bool() { out.writeBoolean(input.readBoolean()) }
        out.writeInt(8)
        string(); int() // server address and port
        string(); string() // UUID and VMess encryption / VLESS flow
        val encryption = if (version >= 5) input.readString() else ""
        if (vmess) int() // alter ID
        val transport = input.readString()
        out.writeString(transport)
        var xhttpMode: String? = null
        var xhttpExtra: String? = null
        when (transport) {
            "tcp", "quic" -> Unit
            "ws" -> { string(); string(); int(); string() }
            "http", "httpupgrade" -> { string(); string() }
            "grpc" -> {
                val path = input.readString()
                out.writeString(path)
                // Official 1.3.9's v3 writer falls through to httpupgrade and writes
                // two unused strings. Its v4 writer and Starifly v10 do not.
                if (version == 3) {
                    input.readString() // unused host (upstream's reader discarded it)
                    require(input.readString() == path) { "Invalid legacy gRPC path" }
                }
            }
            "xhttp" -> {
                require(version >= 5) { "Unsupported upstream XHTTP layout" }
                string(); string()
                xhttpMode = input.readString()
                xhttpExtra = input.readString()
            }
            "kcp" -> unsupported("V2Ray mKCP transport")
            else -> unsupported("V2Ray transport")
        }
        val security = input.readString()
        out.writeString(security)
        if (security == "tls") {
            repeat(3) { string() }; bool(); repeat(3) { string() }
        }
        bool(); string(); int() // ECH and packet encoding
        val mux = input.readBoolean()
        out.writeBoolean(mux); bool(); int(); int()
        if (version >= 7) {
            val mode = input.readInt(); input.readInt(); input.readInt()
            if (mux && mode != 0) unsupported("Mux connection limits")
        }
        if (version >= 8) {
            val brutal = input.readBoolean(); input.readInt(); input.readInt()
            if (mux && brutal) unsupported("Brutal Mux")
        }
        out.writeString(xhttpMode)
        out.writeString(xhttpExtra)
        out.writeString(encryption)
    }
}
