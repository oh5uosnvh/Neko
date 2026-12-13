package moe.matsuri.nb4a.proxy.config

import com.esotericsoftware.kryo.io.ByteBufferInput
import com.esotericsoftware.kryo.io.ByteBufferOutput
import com.google.gson.JsonObject
import io.nekohasekai.sagernet.fmt.KryoConverters
import io.nekohasekai.sagernet.fmt.internal.InternalBean
import moe.matsuri.nb4a.utils.JavaUtil
import kotlin.math.abs

class ConfigBean : InternalBean() {

    @JvmField var type: Int? = null // 0=config 1=outbound
    @JvmField var config: String? = null

    override fun initializeDefaultValues() {
        super.initializeDefaultValues()
        if (type == null) type = 0
        if (config == null) config = ""
        config = ProtocolAliases.normalizeJson(config.orEmpty())
        refreshOutboundAddress()
    }

    /** JSON is authoritative after import, editing and database deserialization. */
    fun refreshOutboundAddress() {
        if (type != 1) return
        val json = runCatching { JavaUtil.gson.fromJson(config, JsonObject::class.java) }.getOrNull()
        serverAddress = runCatching { json?.get("server")?.asString }.getOrNull().orEmpty()
        serverPort = runCatching { json?.get("server_port")?.asInt }.getOrNull() ?: 0
        finalAddress = serverAddress
        finalPort = serverPort!!
    }

    override fun displayAddress(): String {
        config = ProtocolAliases.normalizeJson(config.orEmpty())
        refreshOutboundAddress()
        if (type != 1 || serverAddress.isNullOrBlank() || (serverPort ?: 0) !in 1..65535) return ""
        val host = serverAddress!!.let { if (it.contains(':') && !it.startsWith('[')) "[$it]" else it }
        return "$host:$serverPort"
    }

    override fun canTCPing(): Boolean = displayAddress().isNotEmpty()
    override fun canICMPing(): Boolean = displayAddress().isNotEmpty()

    override fun serialize(output: ByteBufferOutput) {
        output.writeInt(0); super.serialize(output)
        output.writeInt(type!!); output.writeString(config)
    }

    override fun deserialize(input: ByteBufferInput) {
        val version = input.readInt(); super.deserialize(input)
        type = input.readInt(); config = input.readString()
    }

    override fun displayName(): String =
        if (JavaUtil.isNotBlank(name)) name!! else "Custom ${abs(hashCode())}"

    fun displayType(): String {
        if (type == 1 && JavaUtil.isNotBlank(config)) {
            try {
                val json = JavaUtil.gson.fromJson(config, JsonObject::class.java)
                if (json?.has("type") == true) {
                    return when (val protocol = json.get("type").asString) {
                        "ninja" -> "Ninja"
                        "oppa" -> "Oppa"
                        "vless" -> "VLESS"
                        "trojan" -> "Trojan"
                        "xhttp" -> "XHTTP"
                        else -> "$protocol (sing-box)"
                    }
                }
            } catch (_: Exception) {}
        }
        return if (type == 0) "sing-box config" else "sing-box outbound"
    }

    override fun clone(): ConfigBean =
        KryoConverters.deserialize(ConfigBean(), KryoConverters.serialize(this))

    companion object {
        @JvmField val CREATOR = object : CREATOR<ConfigBean>() {
            override fun newInstance() = ConfigBean()
            override fun newArray(size: Int) = arrayOfNulls<ConfigBean>(size)
        }
    }
}
