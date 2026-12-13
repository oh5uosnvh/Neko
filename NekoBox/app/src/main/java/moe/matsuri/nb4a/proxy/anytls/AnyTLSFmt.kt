package moe.matsuri.nb4a.proxy.anytls

import io.nekohasekai.sagernet.fmt.toUniversalLink
import io.nekohasekai.sagernet.ktx.blankAsNull
import io.nekohasekai.sagernet.ktx.linkBuilder
import io.nekohasekai.sagernet.ktx.redactLink
import io.nekohasekai.sagernet.ktx.toLink
import io.nekohasekai.sagernet.ktx.urlSafe
import moe.matsuri.nb4a.SingBoxOptions
import moe.matsuri.nb4a.utils.listByLineOrComma
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Validate TLS combinations before saving, importing or emitting an outbound. */
internal fun AnyTLSBean.validateTlsSettings(): List<String> {
    val pins = parseAnyTLSCertificatePins(certificateSha256)
    val hasPem = !certificates.isNullOrBlank()
    val hasReality = !realityPubKey.isNullOrBlank()
    require(pins.isEmpty() || !hasPem) {
        "AnyTLS cannot combine custom PEM certificates with certificate SHA-256 pins"
    }
    require(hasReality || realityShortId.isNullOrBlank()) {
        "AnyTLS Reality short ID requires a Reality public key"
    }
    if (hasReality) {
        require(pins.isEmpty() && !hasPem && echConfig.isNullOrBlank() && allowInsecure != true) {
            "AnyTLS Reality cannot be combined with certificate pins, custom PEM certificates, ECH, or Allow Insecure"
        }
    }
    return pins
}

fun buildSingBoxOutboundAnyTLSBean(bean: AnyTLSBean): SingBoxOptions.Outbound_AnyTLSOptions {
    val pins = bean.validateTlsSettings()
    return SingBoxOptions.Outbound_AnyTLSOptions().apply {
        type = "anytls"
        server = bean.serverAddress
        server_port = bean.serverPort
        password = bean.password

        tls = SingBoxOptions.OutboundTLSOptions().apply {
            enabled = true
            server_name = bean.sni.blankAsNull()
            if (bean.allowInsecure == true) insecure = true
            certificate_sha256 = pins.takeIf { it.isNotEmpty() }
            alpn = bean.alpn.blankAsNull()?.listByLineOrComma()
            certificate = bean.certificates.blankAsNull()
            bean.realityPubKey?.trim().blankAsNull()?.let { publicKey ->
                reality = SingBoxOptions.OutboundRealityOptions().apply {
                    enabled = true
                    public_key = publicKey
                    short_id = bean.realityShortId?.trim().blankAsNull()
                }
            }
            // Retain the default handshake for links without an explicit fingerprint.
            utls = SingBoxOptions.OutboundUTLSOptions().apply {
                enabled = true
                fingerprint = bean.utlsFingerprint?.trim().blankAsNull() ?: "chrome"
            }
            bean.echConfig.blankAsNull()?.let {
                // In new version, some complex options will be deprecated, so we just do this.
                ech = SingBoxOptions.OutboundECHOptions().apply {
                    enabled = true
                    config = listOf(it)
                }
            }
        }

    }
}

fun AnyTLSBean.toUri(): String {
    validateTlsSettings()
    if (!canUseAnyTLSUri()) return toUniversalLink()
    val builder = linkBuilder()
        .host(serverAddress!!)
        .port(serverPort!!)
        .username(password!!)
    val beanName = name
    if (!beanName.isNullOrBlank()) {
        builder.encodedFragment(beanName.urlSafe())
    }
    if (allowInsecure == true) {
        builder.addQueryParameter("insecure", "1")
    }
    if (!sni.isNullOrBlank()) {
        builder.addQueryParameter("sni", sni!!)
    }
    val alpnList = alpn.blankAsNull()?.listByLineOrComma().orEmpty()
    if (alpnList.isNotEmpty()) {
        builder.addQueryParameter("alpn", alpnList.joinToString(","))
    }
    if (!utlsFingerprint.isNullOrBlank()) {
        builder.addQueryParameter("fp", utlsFingerprint!!)
    }
    if (!realityPubKey.isNullOrBlank()) {
        builder.addQueryParameter("pbk", realityPubKey!!)
    }
    if (!realityShortId.isNullOrBlank()) {
        builder.addQueryParameter("sid", realityShortId!!)
    }
    return builder.toLink("anytls")
}

internal fun AnyTLSBean.canUseAnyTLSUri(): Boolean = certificateSha256.isNullOrBlank() &&
    certificates.isNullOrBlank() && echConfig.isNullOrBlank()

private val ANYTLS_SCHEME_REGEX = Regex("^anytls://", RegexOption.IGNORE_CASE)

fun parseAnytls(url: String): AnyTLSBean {
    // https://github.com/anytls/anytls-go/blob/main/docs/uri_scheme.md
    val trimmed = url.trim()
    require(ANYTLS_SCHEME_REGEX.containsMatchIn(trimmed)) { "invalid AnyTLS scheme" }
    val replaced = ANYTLS_SCHEME_REGEX.replaceFirst(trimmed, "https://")
    val link = replaced.toHttpUrlOrNull() ?: error(
        "invalid anytls link ${url.redactLink()}"
    )
    // Preserve passwords containing ':' (OkHttp splits userinfo on the first ':').
    val rawAuthority = replaced.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#')
    val hasUserInfoColon = rawAuthority.contains('@') && rawAuthority.substringBeforeLast('@').contains(':')
    return AnyTLSBean().apply {
        serverAddress = link.host
        serverPort = link.port
        name = link.fragment
        password = if (hasUserInfoColon || link.encodedPassword.isNotEmpty()) {
            "${link.username}:${link.password}"
        } else {
            link.username
        }
        sni = link.queryParameter("sni") ?: ""
        alpn = link.queryParameter("alpn") ?: ""
        allowInsecure = link.queryParameter("insecure")?.let { it == "1" || it.equals("true", ignoreCase = true) } ?: false
        utlsFingerprint = link.queryParameter("fp")?.trim().orEmpty()
        realityPubKey = link.queryParameter("pbk")?.trim().orEmpty()
        realityShortId = link.queryParameter("sid")?.trim().orEmpty()
        validateTlsSettings()
    }
}
