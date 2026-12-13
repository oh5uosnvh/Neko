package moe.matsuri.nb4a.proxy.xhttp

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.nekohasekai.sagernet.ktx.wrapIPV6Host
import moe.matsuri.nb4a.SingBoxOptions.CustomSingBoxOption
import moe.matsuri.nb4a.proxy.config.ConfigBean
import java.net.URLEncoder

fun buildSingBoxOutboundXhttpBean(bean: XhttpBean): CustomSingBoxOption {
    val json = if (bean.outboundExtraJson.isNullOrBlank()) JsonObject()
        else JsonParser.parseString(bean.outboundExtraJson).asJsonObject.deepCopy()
    json.addProperty("type", "xhttp")
    json.addProperty("server", bean.serverAddress)
    json.addProperty("server_port", bean.serverPort)
    for ((key, value) in mapOf("password" to bean.password, "sess" to bean.sess,
        "auth" to bean.effectiveAuth(), "uuid" to bean.uuid)) {
        if (!value.isNullOrEmpty()) json.addProperty(key, value) else json.remove(key)
    }
    return CustomSingBoxOption(json.toString())
}

/** Only recognized, valid outbound records migrate; malformed records are left intact. */
fun ConfigBean.toNativeXhttpOrNull(): XhttpBean? {
    if (type != 1) return null
    return runCatching {
        val json = JsonParser.parseString(config).asJsonObject
        if (json["type"]?.asString != "xhttp") return null
        val server = json["server"].asString
        val port = json["server_port"].asInt
        require(server.isNotBlank() && port in 1..65535)
        XhttpBean().also { bean ->
            bean.serverAddress = server
            bean.serverPort = port
            bean.name = name
            bean.password = json["password"]?.asString.orEmpty()
            bean.sess = json["sess"]?.asString.orEmpty()
            bean.auth = json["auth"]?.asString.orEmpty()
            bean.uuid = json["uuid"]?.asString.orEmpty()
            for (key in listOf("type", "server", "server_port", "password", "sess", "auth", "uuid")) json.remove(key)
            bean.outboundExtraJson = if (json.size() == 0) "" else json.toString()
            bean.customOutboundJson = customOutboundJson
            bean.customConfigJson = customConfigJson
            bean.initializeDefaultValues()
        }
    }.getOrNull()
}

/** Match pre26's password separator while escaping query delimiters and preserving IPv6. */
fun XhttpBean.toUri(): String {
    fun encode(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
    val fields = linkedMapOf("password" to password, "sess" to sess, "auth" to auth,
        "uuid" to uuid, "padding_len" to paddingLen?.takeUnless { it == "8-64" }, "landing_server" to landingServer,
        "landing_port" to landingPort?.takeUnless { it == 0 }?.toString(), "outbound_extra" to outboundExtraJson,
        "custom_outbound" to customOutboundJson, "custom_config" to customConfigJson)
    val query = fields.filterValues { !it.isNullOrEmpty() }.entries.joinToString("&") { (key, value) ->
        val encoded = encode(requireNotNull(value))
        "$key=${if (key == "password") encoded.replace("%3A", ":") else encoded}"
    }
    return "xhttp://${serverAddress!!.wrapIPV6Host()}:$serverPort" +
        (if (query.isNotEmpty()) "?$query" else "") + (if (!name.isNullOrEmpty()) "#${encode(name!!)}" else "")
}
