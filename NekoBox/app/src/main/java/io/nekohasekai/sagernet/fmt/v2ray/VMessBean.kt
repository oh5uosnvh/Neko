package io.nekohasekai.sagernet.fmt.v2ray

import io.nekohasekai.sagernet.fmt.KryoConverters
import moe.matsuri.nb4a.utils.JavaUtil

class VMessBean : StandardV2RayBean() {

    @JvmField var alterId: Int? = null // alterID == -1 --> VLESS

    override fun initializeDefaultValues() {
        super.initializeDefaultValues()
        if (alterId == null) alterId = 0
        if (alterId == -2 && uuid?.endsWith("#x365", true) != true) uuid = uuid.orEmpty() + "#x365"
        if (isX365) {
            alterId = -1
            // Native X365 has its own UDP framing. Also repair saved Clash imports
            // that inherited ordinary VLESS's default XUDP before deserialization.
            packetEncoding = 0
        }
        encryption = if (isVLESS) {
            if (JavaUtil.isNotBlank(encryption)) encryption else ""
        } else {
            if (JavaUtil.isNotBlank(encryption)) encryption else "auto"
        }
    }

    override fun clone(): VMessBean =
        KryoConverters.deserialize(VMessBean(), KryoConverters.serialize(this))

    companion object {
        @JvmField val CREATOR = object : CREATOR<VMessBean>() {
            override fun newInstance() = VMessBean()
            override fun newArray(size: Int) = arrayOfNulls<VMessBean>(size)
        }
    }
}
