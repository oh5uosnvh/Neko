package io.nekohasekai.sagernet.backup

import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.TimeUnit

class WebDavClientTest {
    private fun listing(hrefs: List<String>, prefix: String = "d") =
        "<${prefix}:multistatus xmlns:$prefix=\"DAV:\">" + hrefs.joinToString("") {
            "<$prefix:response><$prefix:href>$it</$prefix:href><$prefix:propstat><$prefix:prop/>" +
                "<$prefix:status>HTTP/1.1 200 OK</$prefix:status></$prefix:propstat></$prefix:response>"
        } + "</$prefix:multistatus>"

    @Test fun recursiveCollectionCreationUploadListAndDownloadUseTheSameEncodedDirectory() {
        MockWebServer().use { server ->
            server.start()
            val dav = WebDavClient(server.url("/dav").toString(), "备份/# home", "user", "secret")
            listOf(207, 404, 201, 404, 201, 201).forEach { server.enqueue(MockResponse().setResponseCode(it)) }
            val name = "nekobox_backup_v1_20261130_132000.zip"
            val bytes = BackupArchive.zip("{\"version\":1,\"settings\":[]}")
            dav.upload(name, bytes)
            val requests = (0 until 6).map { requireNotNull(server.takeRequest(1, TimeUnit.SECONDS)) }
            assertEquals(listOf("PROPFIND", "PROPFIND", "MKCOL", "PROPFIND", "MKCOL", "PUT"), requests.map { it.method })
            assertEquals("/dav/", requests[0].path)
            assertEquals("/dav/%E5%A4%87%E4%BB%BD/%23%20home/$name", requests.last().path)
            requests.forEach { assertEquals(Credentials.basic("user", "secret"), it.getHeader("Authorization")) }
            assertEquals("0", requests.first().getHeader("Depth"))
            assertEquals("*", requests.last().getHeader("If-None-Match"))
            assertArrayEquals(bytes, requests.last().body.readByteArray())
            val href = dav.directory.encodedPath + name
            server.enqueue(MockResponse().setResponseCode(207).setBody(listing(listOf(href), "X")))
            val files = dav.list()
            assertEquals(listOf(name), files.map { it.name })
            assertEquals("1", server.takeRequest().getHeader("Depth"))
            server.enqueue(MockResponse().setBody(okio.Buffer().write(bytes)))
            assertArrayEquals(bytes, dav.download(files.single()))
            assertEquals("GET", server.takeRequest().method)
        }
    }

    @Test fun listingSupportsDefaultNamespacesAbsoluteUrlsAndLegacyJsonSortsNewestFirst() {
        val directory = "https://example.test/dav/NekoBox/".toHttpUrl()
        val xml = """<multistatus xmlns="DAV:">
            <response><href>/dav/NekoBox/nekobox_backup_old_20200101_000001.json</href></response>
            <response><href>https://example.test/dav/NekoBox/nekobox_backup_new_20261201_030405.zip</href></response>
            <response><href>nekobox_backup_local%20date.json</href></response>
            </multistatus>"""
        assertEquals(listOf("nekobox_backup_new_20261201_030405.zip", "nekobox_backup_old_20200101_000001.json",
            "nekobox_backup_local date.json"), WebDavClient.parseListing(xml, directory).map { it.name })
    }

    @Test fun listingRejectsExternalParentNestedQueriesAndEncodedPathSeparators() {
        val directory = "https://example.test/dav/NekoBox/".toHttpUrl()
        val valid = "nekobox_backup_20261201_000001.json"
        val hrefs = listOf("https://attacker.test/$valid", "../$valid", "sub/$valid", "$valid?token=x", "$valid#f",
            "nekobox_backup_a%2Fb.json", "http://example.test/dav/NekoBox/$valid", valid, valid)
        assertEquals(listOf(valid), WebDavClient.parseListing(listing(hrefs), directory).map { it.name })
    }

    @Test fun collectionsAndFailedPropertiesAreNotBackups() {
        val xml = """<d:multistatus xmlns:d="DAV:">
            <d:response><d:href>nekobox_backup_collection.zip</d:href><d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
            <d:response><d:href>nekobox_backup_failed.zip</d:href><d:propstat><d:status>HTTP/1.1 404 Not Found</d:status></d:propstat></d:response>
            </d:multistatus>"""
        assertTrue(WebDavClient.parseListing(xml, "https://example.test/dav/".toHttpUrl()).isEmpty())
    }

    @Test fun externalEntitiesAreRejectedBeforeParsing() {
        assertThrows(IllegalArgumentException::class.java) {
            WebDavClient.parseListing("<!DOCTYPE root [<!ENTITY x SYSTEM 'file:///etc/passwd'>]><multistatus xmlns='DAV:'>&x;</multistatus>",
                "https://example.test/dav/".toHttpUrl())
        }
    }

    @Test fun authenticationFailureDoesNotCreateDirectoryAndDoesNotEchoCredentials() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(401).setBody("secret sensitive body"))
            val error = assertThrows(IOException::class.java) {
                WebDavClient(server.url("/dav").toString(), "backup", "user", "secret").test()
            }
            assertTrue(error.message!!.contains("401"))
            assertFalse(error.message!!.contains("secret"))
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun redirectsAreNotFollowedAndCannotLeakAuthorization() {
        MockWebServer().use { first -> MockWebServer().use { second ->
            second.start()
            first.enqueue(MockResponse().setResponseCode(302).setHeader("Location", second.url("/steal")))
            assertThrows(IOException::class.java) {
                WebDavClient(first.url("/dav").toString(), "backup", "user", "secret").test()
            }
            assertEquals(0, second.requestCount)
        } }
    }

    @Test fun concurrentMkcol405IsVerifiedAndBlankPathMatchesPre26Fallback() {
        MockWebServer().use { server ->
            listOf(207, 404, 405, 207).forEach { server.enqueue(MockResponse().setResponseCode(it)) }
            val dav = WebDavClient(server.url("/dav/").toString(), "", "", "")
            assertEquals("/dav/Nekobox/", dav.directory.encodedPath)
            dav.test()
            assertEquals(4, server.requestCount)
        }
    }

    @Test fun unsafeServerAndDirectoryValuesFailClosed() {
        for (url in listOf("file:///etc/passwd", "https://user:pass@example.test", "https://example.test?secret=1", "https://example.test/#part")) {
            assertThrows(IllegalArgumentException::class.java) { WebDavClient(url, "NekoBox", "", "") }
        }
        assertThrows(IllegalArgumentException::class.java) { WebDavClient("https://example.test", "../backup", "", "") }
    }

    @Test fun untrustedHttpsCertificateFailsOrdinaryTrustValidation() {
        MockWebServer().use { server ->
            val certificate = okhttp3.tls.HeldCertificate.Builder().commonName("localhost")
                .addSubjectAlternativeName("localhost").build()
            val tls = okhttp3.tls.HandshakeCertificates.Builder().heldCertificate(certificate).build()
            server.useHttps(tls.sslSocketFactory(), false)
            server.start()
            assertThrows(javax.net.ssl.SSLHandshakeException::class.java) {
                WebDavClient(server.url("/dav/").toString(), "NekoBox", "user", "secret").test()
            }
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun failedPutAndGetPropagateWithoutSuccessfulRestoreData() {
        MockWebServer().use { server ->
            val dav = WebDavClient(server.url("/").toString(), "NekoBox", "", "")
            listOf(207, 207, 507).forEach { server.enqueue(MockResponse().setResponseCode(it)) }
            assertThrows(IOException::class.java) { dav.upload("nekobox_backup_fixture.zip", byteArrayOf(1)) }
            server.enqueue(MockResponse().setResponseCode(403))
            assertThrows(IOException::class.java) { dav.download(WebDavClient.Backup("nekobox_backup_fixture.zip",
                dav.directory.resolve("nekobox_backup_fixture.zip")!!, "")) }
        }
    }
}
