package io.nekohasekai.sagernet.backup

import com.esotericsoftware.kryo.io.ByteBufferInput
import com.esotericsoftware.kryo.io.ByteBufferOutput
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.database.ProxyEntity.Companion.TYPE_ANYTLS
import io.nekohasekai.sagernet.database.ProxyEntity.Companion.TYPE_CONFIG
import io.nekohasekai.sagernet.database.ProxyEntity.Companion.TYPE_HTTP
import io.nekohasekai.sagernet.database.ProxyEntity.Companion.TYPE_JUICITY
import io.nekohasekai.sagernet.database.ProxyEntity.Companion.TYPE_SNELL
import io.nekohasekai.sagernet.database.ProxyEntity.Companion.TYPE_SS
import io.nekohasekai.sagernet.database.ProxyEntity.Companion.TYPE_SSH
import io.nekohasekai.sagernet.database.ProxyEntity.Companion.TYPE_TROJAN
import io.nekohasekai.sagernet.database.ProxyEntity.Companion.TYPE_VMESS

/** Node wire layouts at Neko-UI 1.4.2-mg-pre26 (49054c5845a9). */
internal object Pre26ProfileBackup {
    private const val OPPA = 27
    private val pre26Types = setOf(0, 1, 2, 3, 4, 6, 7, 8, 9, 15, 17, 18, 19, 20, 21, 22, 23, 24, 26, 27, 998, 999)

    private fun unsupported(feature: String): Nothing =
        throw LegacyBackupException("Unsupported pre26 $feature; no data was changed")

    fun targetType(type: Int): Int = when (type) {
        23 -> TYPE_JUICITY
        24 -> TYPE_SNELL
        OPPA -> TYPE_CONFIG
        in pre26Types -> type
        else -> unsupported("profile type $type")
    }

    fun adaptHostsMapping(type: Int, bean: AbstractBean) {
        val original = bean.mappedOriginalAddress
        val target = bean.mappedTargetAddress
        val identities = bean.mappedIdentityFields.orEmpty()
        if (original == null && target == null && identities.isBlank()) return
        if (original == null || target == null || type == OPPA || type == TYPE_CONFIG) unsupported("Hosts mapping")
        val entries = if (identities.isBlank()) emptySet() else {
            val fields = runCatching { JsonParser.parseString(identities).asJsonObject }.getOrNull()
                ?: unsupported("Hosts identity fields")
            fields.entrySet().onEach { (key, value) ->
                if (key !in setOf("sni", "host") || !value.isJsonPrimitive ||
                    !value.asJsonPrimitive.isString || value.asString != original) unsupported("Hosts identity fields")
            }
        }
        bean.mappedIdentityFields = entries.joinToString(",") { it.key }.ifEmpty { null }
    }

    fun adaptBean(type: Int, bytes: ByteArray): ByteArray {
        val target = targetType(type)
        if (target in setOf(TYPE_SS, TYPE_VMESS, TYPE_TROJAN, TYPE_HTTP, TYPE_SNELL)) {
            return LegacyProfileBackup.adaptBean(target, bytes, pre26 = true)
        }
        if (type != OPPA && type != TYPE_ANYTLS && type != TYPE_SSH) return bytes
        if (type == TYPE_SSH) return adaptSshV0(bytes)
        val input = ByteBufferInput(bytes)
        val version = input.readInt()
        val out = ByteBufferOutput(128, -1)
        fun string() = out.writeString(input.readString())
        if (type == TYPE_ANYTLS) {
            if (version == 0) return bytes
            if (version !in 1..2) unsupported("AnyTLS bean version")
            out.writeInt(3); string(); out.writeInt(input.readInt())
            repeat(5) { string() }; out.writeBoolean(input.readBoolean()); string()
            val publicKey = input.readString()
            val shortId = input.readString()
            fun idleValue(): Int {
                val value = input.readString().orEmpty()
                return if (value.isEmpty()) 0 else value.toIntOrNull()?.takeIf { it >= 0 } ?: unsupported("AnyTLS idle session value")
            }
            val min = if (version == 2) idleValue() else 0
            val interval = if (version == 2) idleValue() else 0
            val timeout = if (version == 2) idleValue() else 0
            out.writeString(if (interval > 0) "${interval}s" else "")
            out.writeString(if (timeout > 0) "${timeout}s" else "")
            out.writeInt(min); out.writeString(""); out.writeString("")
            out.writeString(publicKey); out.writeString(shortId)
        } else {
            if (version != 1) unsupported("Oppa bean version")
            val address = input.readString()?.takeIf { it.isNotBlank() } ?: unsupported("Oppa server")
            val port = input.readInt().takeIf { it in 1..65535 } ?: unsupported("Oppa port")
            val password = input.readString().orEmpty()
            if (password.isEmpty() || password.toByteArray().size > 4096) unsupported("Oppa password")
            val preConnect = input.readInt().takeIf { it in 1..64 } ?: unsupported("Oppa pre-connect count")
            val sni = input.readString().orEmpty()
            val insecure = input.readBoolean()
            val pin = input.readString().orEmpty()
            val config = JsonObject().apply {
                addProperty("type", "oppa")
                addProperty("server", address)
                addProperty("server_port", port)
                addProperty("password", password)
                addProperty("pre_connect", preConnect)
                if (pin.isNotBlank()) addProperty("pin_cert_sha256", pin)
                add("tls", JsonObject().apply {
                    addProperty("enabled", true)
                    if (sni.isNotBlank()) addProperty("server_name", sni)
                    // Keep the node's choice; never turn off verification based on a global setting.
                    addProperty("insecure", insecure)
                })
            }
            out.writeInt(0); out.writeString(address); out.writeInt(port)
            out.writeInt(1); out.writeString(config.toString()) // ConfigBean raw outbound
        }
        out.writeBytes(input.readBytes(bytes.size - input.position()))
        return out.toBytes()
    }

    /** v0 conditionally wrote credentials; v1 always writes all three slots. */
    internal fun adaptSshV0(bytes: ByteArray): ByteArray {
        val input = ByteBufferInput(bytes)
        if (input.readInt() != 0) unsupported("SSH bean version")
        val out = ByteBufferOutput(128, -1)
        out.writeInt(1)
        out.writeString(input.readString()); out.writeInt(input.readInt())
        out.writeString(input.readString()) // username
        val auth = input.readInt()
        if (auth !in 0..2) unsupported("SSH authentication type")
        out.writeInt(auth)
        out.writeString(if (auth == 1) input.readString() else "")
        out.writeString(if (auth == 2) input.readString() else "")
        out.writeString(if (auth == 2) input.readString() else "")
        out.writeBytes(input.readBytes(bytes.size - input.position())) // host key and trailer
        return out.toBytes()
    }
}
