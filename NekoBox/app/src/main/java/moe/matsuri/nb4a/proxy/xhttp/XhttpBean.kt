package moe.matsuri.nb4a.proxy.xhttp

import com.esotericsoftware.kryo.io.ByteBufferInput
import com.esotericsoftware.kryo.io.ByteBufferOutput
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.KryoConverters

/** Heysocks encrypted TCP; unrelated to the VLESS HTTP transport. */
class XhttpBean : AbstractBean() {
    @JvmField var password: String? = null
    @JvmField var sess: String? = null
    @JvmField var auth: String? = null
    @JvmField var uuid: String? = null
    @JvmField var paddingLen: String? = null
    @JvmField var landingServer: String? = null
    @JvmField var landingPort: Int? = null
    // Unknown raw outbound options survive migration, separately from the user's custom merge.
    @JvmField var outboundExtraJson: String? = null

    fun effectiveAuth(): String {
        if (!auth.isNullOrEmpty()) return auth!!
        val key2 = password.orEmpty().substringAfter(':', "")
        return if (key2.length == 100 && key2.startsWith("31") && key2.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) key2.substring(2) else key2
    }

    fun key1(): String = password.orEmpty().substringBefore(':')
    override fun canMapping() = false // Preserve the raw outbound's gateway dial path.

    override fun initializeDefaultValues() {
        super.initializeDefaultValues()
        if (password == null) password = ""
        if (sess == null) sess = ""
        if (auth == null) auth = ""
        if (uuid == null) uuid = ""
        if (paddingLen == null) paddingLen = "8-64"
        if (landingServer == null) landingServer = ""
        if (landingPort == null) landingPort = 0
        if (outboundExtraJson == null) outboundExtraJson = ""
    }

    override fun serialize(output: ByteBufferOutput) {
        output.writeInt(2)
        super.serialize(output)
        output.writeString(password)
        output.writeString(sess)
        output.writeString(auth)
        output.writeString(uuid)
        output.writeString(paddingLen)
        output.writeString(landingServer)
        output.writeInt(landingPort ?: 0)
        output.writeString(outboundExtraJson)
    }

    override fun deserialize(input: ByteBufferInput) {
        val version = input.readInt()
        require(version in 0..2) { "Unsupported XHTTP bean version" }
        super.deserialize(input)
        password = input.readString()
        sess = input.readString()
        auth = input.readString()
        uuid = input.readString()
        if (version >= 1) {
            paddingLen = input.readString()
            landingServer = input.readString()
            landingPort = input.readInt()
        }
        if (version >= 2) outboundExtraJson = input.readString()
    }

    override fun clone(): XhttpBean = KryoConverters.deserialize(XhttpBean(), KryoConverters.serialize(this))

    companion object {
        @JvmField val CREATOR = object : CREATOR<XhttpBean>() {
            override fun newInstance() = XhttpBean()
            override fun newArray(size: Int) = arrayOfNulls<XhttpBean>(size)
        }
    }
}
