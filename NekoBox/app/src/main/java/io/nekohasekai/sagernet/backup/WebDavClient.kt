package io.nekohasekai.sagernet.backup

import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.IOException
import java.io.StringReader
import java.util.concurrent.TimeUnit
import javax.xml.parsers.DocumentBuilderFactory

/** Blocking IO; callers run on Dispatchers.IO. No permissive TLS or credential-bearing redirects. */
class WebDavClient(
    server: String,
    path: String,
    username: String,
    password: String,
    client: OkHttpClient = OkHttpClient(),
) {
    private val client = client.newBuilder()
        .followRedirects(false).followSslRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS).callTimeout(60, TimeUnit.SECONDS).build()
    private val authorization = Credentials.basic(username, password)
    private val root = requireNotNull(server.trim().toHttpUrlOrNull()) { "Invalid HTTP(S) WebDAV server" }.also {
        require(it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null) {
            "Use the username/password fields; server URL cannot contain credentials, query or fragment"
        }
    }.newBuilder().apply { if (!server.trim().substringBefore('?').endsWith('/')) addPathSegment("") }.build()
    // pre26 used NekoBox for the default preference and Nekobox when explicitly blank.
    private val segments = path.trim('/').ifBlank { "Nekobox" }.split('/').filter { it.isNotEmpty() }.also {
        require(it.none { part -> part == "." || part == ".." || '\\' in part }) { "Invalid WebDAV directory" }
    }
    val directory: HttpUrl = segments.fold(root) { url, part -> child(url, part, true) }

    data class Backup(val name: String, val url: HttpUrl, val modified: String)

    private fun child(parent: HttpUrl, name: String, directory: Boolean = false): HttpUrl =
        parent.newBuilder().addPathSegment(name).apply { if (directory) addPathSegment("") }.build()

    private fun request(url: HttpUrl, method: String, depth: String? = null): Request.Builder =
        Request.Builder().url(url).header("Authorization", authorization).apply {
            if (depth != null) header("Depth", depth)
            if (method == "PROPFIND") {
                method(method, PROPERTIES.toRequestBody("application/xml; charset=utf-8".toMediaType()))
            } else method(method, null)
        }

    private fun Response.check(operation: String) {
        if (!isSuccessful) throw IOException("WebDAV $operation failed (HTTP $code)")
    }

    private fun probe(url: HttpUrl): Int = client.newCall(request(url, "PROPFIND", "0").build()).execute().use {
        if (it.code != 404) it.check("PROPFIND")
        it.code
    }

    /** Test authentication and recursively create the configured backup directory, like pre26. */
    fun test() = ensureDirectory()

    fun ensureDirectory() {
        require(probe(root) != 404) { "WebDAV server directory not found" }
        var current = root
        for (segment in segments) {
            current = child(current, segment, true)
            if (probe(current) == 404) {
                client.newCall(request(current, "MKCOL").build()).execute().use {
                    // A concurrent creator may return 405; verify rather than treating arbitrary 405 as success.
                    if (it.code == 405) {
                        require(probe(current) != 404) { "WebDAV directory creation failed" }
                    } else it.check("MKCOL")
                }
            }
        }
    }

    fun upload(name: String, bytes: ByteArray) {
        require(isBackupName(name)) { "Invalid backup filename" }
        require(bytes.isNotEmpty() && bytes.size <= BackupArchive.MAX_BYTES) { "Empty or oversized backup" }
        ensureDirectory()
        val request = Request.Builder().url(child(directory, name))
            .header("Authorization", authorization).header("If-None-Match", "*")
            .put(bytes.toRequestBody("application/zip".toMediaType())).build()
        client.newCall(request).execute().use { it.check("PUT") }
    }

    fun list(): List<Backup> = client.newCall(request(directory, "PROPFIND", "1").build()).execute().use {
        it.check("PROPFIND")
        val body = requireNotNull(it.body) { "Empty WebDAV listing" }
        val xml = BackupArchive.readLimited(body.byteStream(), 2 * 1024 * 1024).toString(Charsets.UTF_8)
        parseListing(xml, directory)
    }

    fun download(backup: Backup): ByteArray = download(backup) { BackupArchive.readLimited(it) }

    fun <T> download(backup: Backup, consume: (java.io.InputStream) -> T): T {
        require(safeChild(directory, backup.url) && isBackupName(backup.name)) { "Invalid backup URL" }
        return client.newCall(request(backup.url, "GET").build()).execute().use {
            it.check("GET")
            consume(requireNotNull(it.body) { "Empty backup" }.byteStream())
        }
    }

    companion object {
        private const val PROPERTIES = "<?xml version=\"1.0\"?><d:propfind xmlns:d=\"DAV:\"><d:prop><d:resourcetype/><d:getlastmodified/></d:prop></d:propfind>"
        private val stamp = Regex("[0-9]{8}_[0-9]{6}")
        fun isBackupName(name: String) = name.startsWith("nekobox_backup_") &&
            (name.endsWith(".json", true) || name.endsWith(".zip", true)) &&
            name.none { it == '/' || it == '\\' || it.code < 32 }

        private fun safeChild(directory: HttpUrl, url: HttpUrl): Boolean =
            url.scheme == directory.scheme && url.host == directory.host && url.port == directory.port &&
                url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null &&
                url.encodedPath.substringBeforeLast('/') + "/" == directory.encodedPath

        /** Namespace-aware DAV XML, bounded by caller; never resolve external entities. */
        fun parseListing(xml: String, directory: HttpUrl): List<Backup> {
            require(!Regex("<!\\s*(DOCTYPE|ENTITY)", RegexOption.IGNORE_CASE).containsMatchIn(xml)) {
                "WebDAV listing cannot contain DTD or entities"
            }
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                isExpandEntityReferences = false
            }
            val builder = factory.newDocumentBuilder().apply {
                setEntityResolver { _, _ -> throw IOException("External XML entities are forbidden") }
            }
            val document = builder.parse(InputSource(StringReader(xml)))
            require(document.documentElement.localName == "multistatus" && document.documentElement.namespaceURI == "DAV:") {
                "Invalid WebDAV multistatus"
            }
            val nodes = document.getElementsByTagNameNS("DAV:", "response")
            val result = mutableListOf<Backup>()
            for (i in 0 until nodes.length) {
                val node = nodes.item(i) as Element
                val href = node.getElementsByTagNameNS("DAV:", "href").item(0)?.textContent?.trim() ?: continue
                val url = directory.resolve(href) ?: continue
                if (!safeChild(directory, url)) continue
                if (node.getElementsByTagNameNS("DAV:", "collection").length != 0) continue
                val statuses = node.getElementsByTagNameNS("DAV:", "status")
                if (statuses.length > 0 && (0 until statuses.length).none {
                        Regex("HTTP/[^ ]+ 2[0-9]{2}(?: |$)").containsMatchIn(statuses.item(it).textContent)
                    }) continue
                val name = url.pathSegments.last()
                if (!isBackupName(name)) continue
                result += Backup(name, url, node.getElementsByTagNameNS("DAV:", "getlastmodified").item(0)?.textContent.orEmpty())
            }
            return result.distinctBy { it.url }.sortedWith(compareByDescending<Backup> {
                stamp.findAll(it.name).lastOrNull()?.value.orEmpty()
            }.thenByDescending { it.name })
        }
    }
}
