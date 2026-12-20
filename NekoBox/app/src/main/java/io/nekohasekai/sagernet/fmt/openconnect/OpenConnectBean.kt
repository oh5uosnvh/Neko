package io.nekohasekai.sagernet.fmt.openconnect

import com.esotericsoftware.kryo.io.ByteBufferInput
import com.esotericsoftware.kryo.io.ByteBufferOutput
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.KryoConverters

class OpenConnectBean : AbstractBean() {
    @JvmField var flavor: String? = null
    @JvmField var username: String? = null
    @JvmField var password: String? = null
    @JvmField var tokenMode: String? = null
    @JvmField var tokenSecret: String? = null
    @JvmField var tlsServerName: String? = null
    // Legacy serialized flag only. No editor or formatter can enable it.
    @JvmField var tlsInsecure: Boolean? = null
    @JvmField var noUdp: Boolean? = null
    @JvmField var mtu: Int? = null
    @JvmField var advancedJson: String? = null
    @JvmField var serverPath: String? = null
    @JvmField var authGroup: String? = null
    @JvmField var certificateAuthority: String? = null
    @JvmField var clientCertificate: String? = null
    @JvmField var clientKey: String? = null
    @JvmField var clientKeyPassword: String? = null
    @JvmField var peerFingerprint: String? = null

    override fun initializeDefaultValues() {
        if (serverPort == null) serverPort = 443
        super.initializeDefaultValues()
        if (flavor == null) flavor = "anyconnect"
        if (username == null) username = ""
        if (password == null) password = ""
        if (tokenMode == null) tokenMode = ""
        if (tokenSecret == null) tokenSecret = ""
        if (tlsServerName == null) tlsServerName = ""
        if (tlsInsecure == null) tlsInsecure = false
        if (noUdp == null) noUdp = false
        if (mtu == null) mtu = 1400
        if (advancedJson == null) advancedJson = ""
        if (serverPath == null) serverPath = ""
        if (authGroup == null) authGroup = ""
        if (certificateAuthority == null) certificateAuthority = ""
        if (clientCertificate == null) clientCertificate = ""
        if (clientKey == null) clientKey = ""
        if (clientKeyPassword == null) clientKeyPassword = ""
        if (peerFingerprint == null) peerFingerprint = ""
    }

    override fun serialize(output: ByteBufferOutput) {
        output.writeInt(2)
        super.serialize(output)
        // Keep the version 1 prefix byte-for-byte compatible.
        output.writeString(flavor)
        output.writeString(username)
        output.writeString(password)
        output.writeString(tokenMode)
        output.writeString(tokenSecret)
        output.writeString(tlsServerName)
        output.writeBoolean(tlsInsecure ?: false)
        output.writeBoolean(noUdp ?: false)
        output.writeInt(mtu ?: 1400)
        output.writeString(advancedJson)
        output.writeString(serverPath)
        output.writeString(authGroup)
        output.writeString(certificateAuthority)
        output.writeString(clientCertificate)
        output.writeString(clientKey)
        output.writeString(clientKeyPassword)
        output.writeString(peerFingerprint)
    }

    override fun deserialize(input: ByteBufferInput) {
        val version = input.readInt()
        require(version in 1..2) { "Unsupported OpenConnect profile version" }
        super.deserialize(input)
        flavor = input.readString()
        username = input.readString()
        password = input.readString()
        tokenMode = input.readString()
        tokenSecret = input.readString()
        tlsServerName = input.readString()
        tlsInsecure = input.readBoolean()
        noUdp = input.readBoolean()
        mtu = input.readInt()
        advancedJson = input.readString()
        if (version >= 2) {
            serverPath = input.readString()
            authGroup = input.readString()
            certificateAuthority = input.readString()
            clientCertificate = input.readString()
            clientKey = input.readString()
            clientKeyPassword = input.readString()
            peerFingerprint = input.readString()
        }
    }

    override fun clone(): OpenConnectBean = KryoConverters.deserialize(OpenConnectBean(), KryoConverters.serialize(this))

    companion object {
        @JvmField
        val CREATOR = object : CREATOR<OpenConnectBean>() {
            override fun newInstance() = OpenConnectBean()
            override fun newArray(size: Int) = arrayOfNulls<OpenConnectBean>(size)
        }
    }
}
