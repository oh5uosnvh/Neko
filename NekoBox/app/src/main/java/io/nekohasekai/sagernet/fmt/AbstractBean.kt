package io.nekohasekai.sagernet.fmt

import com.esotericsoftware.kryo.io.ByteBufferInput
import com.esotericsoftware.kryo.io.ByteBufferOutput
import io.nekohasekai.sagernet.ktx.wrapIPV6Host
import io.nekohasekai.sagernet.ktx.unwrapIPV6Host
import moe.matsuri.nb4a.utils.JavaUtil

abstract class AbstractBean : Serializable(), Cloneable {

    @JvmField var serverAddress: String? = null
    @JvmField var serverPort: Int? = null
    @JvmField var name: String? = null
    @JvmField var customOutboundJson: String? = null
    @JvmField var customConfigJson: String? = null
    @JvmField var mappedOriginalAddress: String? = null
    @JvmField var mappedTargetAddress: String? = null
    @JvmField var mappedIdentityFields: String? = null

    @JvmField @Transient var finalAddress: String? = null
    @JvmField @Transient var finalPort: Int = 0

    open fun displayName(): String =
        if (JavaUtil.isNotBlank(name)) name!! else displayAddress()

    open fun displayAddress(): String =
        "${serverAddress!!.wrapIPV6Host()}:$serverPort"

    open fun network(): String = "tcp,udp"
    open fun canICMPing(): Boolean = true
    open fun canTCPing(): Boolean = true
    open fun canMapping(): Boolean = true

    override fun initializeDefaultValues() {
        if (JavaUtil.isNullOrBlank(serverAddress)) {
            serverAddress = "127.0.0.1"
        } else if (serverAddress!!.startsWith("[") && serverAddress!!.endsWith("]")) {
            serverAddress = serverAddress!!.unwrapIPV6Host()
        }
        if (serverPort == null) serverPort = 1080
        if (name == null) name = ""
        finalAddress = serverAddress
        finalPort = serverPort!!
        if (customOutboundJson == null) customOutboundJson = ""
        if (customConfigJson == null) customConfigJson = ""
    }

    override fun serializeToBuffer(output: ByteBufferOutput) {
        serialize(output)
        output.writeInt(if (mappedOriginalAddress == null) 1 else 4)
        if (serializeWithoutNameLocal.get() != true) {
            output.writeString(name)
        }
        output.writeString(customOutboundJson)
        output.writeString(customConfigJson)
        if (mappedOriginalAddress != null) {
            output.writeString(null)
            output.writeString(null)
            output.writeString(mappedOriginalAddress)
            output.writeString(mappedTargetAddress)
            output.writeString(mappedIdentityFields)
        }
    }

    override fun deserializeFromBuffer(input: ByteBufferInput) = readBuffer(input, null)

    internal fun readBuffer(input: ByteBufferInput, checkBackupTrailer: ((Int, String?, String?) -> Unit)?) {
        deserialize(input)
        val extraVersion = input.readInt()
        if (checkBackupTrailer != null) require(extraVersion in 0..4) { "Unsupported profile data version" }
        name = input.readString()
        customOutboundJson = input.readString()
        customConfigJson = input.readString()
        val snapshot = if (extraVersion >= 2) input.readString() else null // pre26 subscription DNS metadata
        val source = if (extraVersion >= 3) input.readString() else null
        checkBackupTrailer?.invoke(extraVersion, snapshot, source)
        mappedOriginalAddress = if (extraVersion >= 3) input.readString()?.takeIf { it.isNotBlank() } else null
        mappedTargetAddress = if (extraVersion >= 3) input.readString()?.takeIf { it.isNotBlank() } else null
        mappedIdentityFields = if (extraVersion >= 3) input.readString() else null
    }

    open fun serialize(output: ByteBufferOutput) {
        output.writeString(serverAddress)
        output.writeInt(serverPort!!)
    }

    open fun deserialize(input: ByteBufferInput) {
        serverAddress = input.readString()
        serverPort = input.readInt()
    }

    public abstract override fun clone(): AbstractBean
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other == null || javaClass != other.javaClass) return false
        val o = other as AbstractBean
        val prev = serializeWithoutNameLocal.get()
        return try {
            serializeWithoutNameLocal.set(true)
            KryoConverters.serialize(this).contentEquals(KryoConverters.serialize(o))
        } finally {
            serializeWithoutNameLocal.set(prev)
        }
    }

    override fun hashCode(): Int {
        val prev = serializeWithoutNameLocal.get()
        return try {
            serializeWithoutNameLocal.set(true)
            KryoConverters.serialize(this).contentHashCode()
        } finally {
            serializeWithoutNameLocal.set(prev)
        }
    }

    override fun toString(): String =
        "${javaClass.simpleName} ${JavaUtil.gson.toJson(this)}"

    companion object {
        private val serializeWithoutNameLocal = ThreadLocal.withInitial { false }
    }
}
