package io.nekohasekai.sagernet.fmt.openvpn

import com.esotericsoftware.kryo.io.ByteBufferInput
import com.esotericsoftware.kryo.io.ByteBufferOutput
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.KryoConverters

class OpenVPNBean : AbstractBean() {
    @JvmField var mode: String? = null
    @JvmField var network: String? = null
    @JvmField var username: String? = null
    @JvmField var password: String? = null
    @JvmField var address: String? = null
    @JvmField var certificate: String? = null
    @JvmField var tlsServerName: String? = null
    // Legacy serialized flag only. No editor or formatter can enable it.
    @JvmField var tlsInsecure: Boolean? = null
    @JvmField var mtu: Int? = null
    @JvmField var advancedJson: String? = null
    @JvmField var clientCertificate: String? = null
    @JvmField var clientKey: String? = null
    @JvmField var peerFingerprint: String? = null
    @JvmField var tlsServerNameType: String? = null
    @JvmField var tlsVersionMin: String? = null
    @JvmField var tlsVersionMax: String? = null
    @JvmField var controlWrapType: String? = null
    @JvmField var controlWrapKey: String? = null
    @JvmField var controlWrapDirection: String? = null
    @JvmField var staticKey: String? = null
    @JvmField var keyDirection: String? = null
    @JvmField var peerAddress: String? = null
    @JvmField var peerAddressIPv6: String? = null
    @JvmField var cipher: String? = null
    @JvmField var dataCiphers: String? = null
    @JvmField var dataCiphersFallback: String? = null
    @JvmField var auth: String? = null

    override fun initializeDefaultValues() {
        if (serverPort == null) serverPort = 1194
        super.initializeDefaultValues()
        if (mode == null) mode = "tls"
        if (network == null) network = "udp"
        if (username == null) username = ""
        if (password == null) password = ""
        if (address == null) address = ""
        if (certificate == null) certificate = ""
        if (tlsServerName == null) tlsServerName = ""
        if (tlsInsecure == null) tlsInsecure = false
        if (mtu == null) mtu = 1500
        if (advancedJson == null) advancedJson = ""
        if (clientCertificate == null) clientCertificate = ""
        if (clientKey == null) clientKey = ""
        if (peerFingerprint == null) peerFingerprint = ""
        if (tlsServerNameType == null) tlsServerNameType = ""
        if (tlsVersionMin == null) tlsVersionMin = ""
        if (tlsVersionMax == null) tlsVersionMax = ""
        if (controlWrapType == null) controlWrapType = ""
        if (controlWrapKey == null) controlWrapKey = ""
        if (controlWrapDirection == null) controlWrapDirection = ""
        if (staticKey == null) staticKey = ""
        if (keyDirection == null) keyDirection = ""
        if (peerAddress == null) peerAddress = ""
        if (peerAddressIPv6 == null) peerAddressIPv6 = ""
        if (cipher == null) cipher = ""
        if (dataCiphers == null) dataCiphers = ""
        if (dataCiphersFallback == null) dataCiphersFallback = ""
        if (auth == null) auth = ""
    }

    override fun serialize(output: ByteBufferOutput) {
        output.writeInt(2)
        super.serialize(output)
        // Keep the version 1 prefix byte-for-byte compatible.
        output.writeString(mode)
        output.writeString(network)
        output.writeString(username)
        output.writeString(password)
        output.writeString(address)
        output.writeString(certificate)
        output.writeString(tlsServerName)
        output.writeBoolean(tlsInsecure ?: false)
        output.writeInt(mtu ?: 1500)
        output.writeString(advancedJson)
        output.writeString(clientCertificate)
        output.writeString(clientKey)
        output.writeString(peerFingerprint)
        output.writeString(tlsServerNameType)
        output.writeString(tlsVersionMin)
        output.writeString(tlsVersionMax)
        output.writeString(controlWrapType)
        output.writeString(controlWrapKey)
        output.writeString(controlWrapDirection)
        output.writeString(staticKey)
        output.writeString(keyDirection)
        output.writeString(peerAddress)
        output.writeString(peerAddressIPv6)
        output.writeString(cipher)
        output.writeString(dataCiphers)
        output.writeString(dataCiphersFallback)
        output.writeString(auth)
    }

    override fun deserialize(input: ByteBufferInput) {
        val version = input.readInt()
        require(version in 1..2) { "Unsupported OpenVPN profile version" }
        super.deserialize(input)
        mode = input.readString()
        network = input.readString()
        username = input.readString()
        password = input.readString()
        address = input.readString()
        certificate = input.readString()
        tlsServerName = input.readString()
        tlsInsecure = input.readBoolean()
        mtu = input.readInt()
        advancedJson = input.readString()
        if (version >= 2) {
            clientCertificate = input.readString()
            clientKey = input.readString()
            peerFingerprint = input.readString()
            tlsServerNameType = input.readString()
            tlsVersionMin = input.readString()
            tlsVersionMax = input.readString()
            controlWrapType = input.readString()
            controlWrapKey = input.readString()
            controlWrapDirection = input.readString()
            staticKey = input.readString()
            keyDirection = input.readString()
            peerAddress = input.readString()
            peerAddressIPv6 = input.readString()
            cipher = input.readString()
            dataCiphers = input.readString()
            dataCiphersFallback = input.readString()
            auth = input.readString()
        }
    }

    override fun clone(): OpenVPNBean = KryoConverters.deserialize(OpenVPNBean(), KryoConverters.serialize(this))

    companion object {
        @JvmField
        val CREATOR = object : CREATOR<OpenVPNBean>() {
            override fun newInstance() = OpenVPNBean()
            override fun newArray(size: Int) = arrayOfNulls<OpenVPNBean>(size)
        }
    }
}
