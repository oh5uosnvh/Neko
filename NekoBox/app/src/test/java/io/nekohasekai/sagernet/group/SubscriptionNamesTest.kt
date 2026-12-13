package io.nekohasekai.sagernet.group

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubscriptionNamesTest {
    private val legacyPlaceholder = "Subscription #1700000000000"

    @Test fun localFileTitleRemovesFormatSuffixButKeepsDotsAndExtensionlessNames() {
        assertEquals("宇宙速度", SubscriptionNames.fromLocalFile("宇宙速度.YAML"))
        assertEquals("机场.备用", SubscriptionNames.fromLocalFile("folder/机场.备用.yMl"))
        assertEquals("Provider.v2", SubscriptionNames.fromLocalFile("C:\\Download\\Provider.v2.yaml.ZIP"))
        assertEquals("Provider", SubscriptionNames.fromLocalFile("Provider.custom"))
        assertEquals("Provider", SubscriptionNames.fromLocalFile("Provider"))
        assertNull(SubscriptionNames.fromLocalFile(".json"))
        assertNull(SubscriptionNames.fromLocalFile(null))
    }

    @Test fun copyNumberSurvivesBothFilenameConventionsAndKnownFormatChains() {
        for (name in listOf("Flower_SS.yaml(2)", "Flower_SS(2).YaMl", "Flower_SS.yaml.txt(2)",
            "Flower_SS.yaml(2).TXT", "Flower_SS(2).yml.conf.ZIP")) {
            assertEquals(name, "Flower_SS(2)", SubscriptionNames.fromLocalFile(name))
        }
        assertEquals("Flower_SS (002)", SubscriptionNames.fromLocalFile("dir/Flower_SS.YAML (002)"))
        assertEquals("Flower_SS (2)(3)", SubscriptionNames.fromLocalFile("Flower_SS (2).yaml(3).txt"))
        assertNull(SubscriptionNames.fromLocalFile(".yaml.txt(2)"))
        for (name in listOf("feed.example.com", "service.co.uk", "Provider.v2", "Provider.1.20", "1.2.3.4")) {
            assertEquals(name, SubscriptionNames.fromLocalFile(name))
            assertEquals(name, SubscriptionNames.fromLocalFile("$name.yaml.txt"))
            assertEquals(name, SubscriptionNames.fromLinkHints(name, null))
        }
    }

    @Test fun batchesUseTheSameTitlesButNeverCleanTheManualPrefixOrInventAUrlTitle() {
        val prefix = "Custom.YAML(2)"
        val link = "https://one.invalid/feed?name=Flower_SS.yaml%282%29"
        assertEquals("$prefix · Flower_SS(2)", SubscriptionNames.forBatchUrl(prefix, link, 1))
        assertEquals("Flower_SS(2)", SubscriptionNames.forBatchUrl(null, link, 1))
        assertEquals("$prefix · Flower_SS(2)", SubscriptionNames.forBatchFile(prefix, "Flower_SS(2).yaml.txt", 2))
        assertEquals("Flower_SS(2)", SubscriptionNames.forBatchFile(null, "Flower_SS.yaml(2)", 2))
        assertEquals("2", SubscriptionNames.forBatchFile(null, ".yaml", 2))
        assertNull(SubscriptionNames.forBatchUrl(null, "https://one.invalid/private", 2))
        assertEquals("$prefix · 2", SubscriptionNames.forBatchUrl(prefix, "https://one.invalid/private", 2))
    }

    @Test fun installUrlAndResponseMetadataNormalizeOnlyAutomaticNamesAfterDecoding() {
        val link = "https://example.org/sub?name=Flower_SS.yaml%282%29#Ignored"
        assertEquals("Flower_SS(2)", SubscriptionNames.fromUrl(link))
        assertEquals("Flower_SS(2)", SubscriptionNames.fromLinkHints(".txt", "Flower_SS(2).yaml.txt"))
        assertEquals("Airport.custom", SubscriptionNames.fromLinkHints("Airport.custom", null))
        assertEquals("Peer.v2 (2)", SubscriptionNames.fromResponse("", "Peer.v2.yml%20%282%29", ""))
        assertEquals("Flower_SS(2)", SubscriptionNames.fromResponse(
            "# profile-title: base64:Rmxvd2VyX1NTLnlhbWwoMik=", "Wrong", ""))
        assertEquals("region.net(3)", SubscriptionNames.fromResponse("", "",
            "attachment; filename=Wrong.txt; filename*=UTF-8''path%2Fregion.net.yaml.txt%283%29"))
        assertEquals("region.net(3)", SubscriptionNames.fromResponse("", ".yaml(2)",
            "attachment; filename=region.net(3).conf"))
        assertNull(SubscriptionNames.fromUrl("https://example.com/api/secret.yaml?token=secret"))
    }

    @Test
    fun unnamedSubscriptionsDisplayFallbackWithoutStoringIt() {
        for (unnamed in listOf(null, "", "  ", legacyPlaceholder)) {
            assertTrue(SubscriptionNames.needsTitle(unnamed))
            assertEquals("my group", SubscriptionNames.displayName(unnamed))
            assertEquals(unnamed, SubscriptionNames.afterRefresh(unnamed, null))
            assertEquals("Provider", SubscriptionNames.afterRefresh(unnamed, "Provider"))
        }
        assertNull(SubscriptionNames.explicitTitle(" \t "))
    }

    @Test
    fun refreshPreservesPersistedTitlesIncludingAnExplicitFallback() {
        for (saved in listOf("User title", " Flower_SS.yaml(2) ", "my group", "Subscription #2024")) {
            assertFalse(SubscriptionNames.needsTitle(saved))
            assertEquals(saved, SubscriptionNames.explicitTitle(saved))
            assertEquals(saved, SubscriptionNames.displayName(saved))
            assertEquals(saved, SubscriptionNames.afterRefresh(saved, "Provider"))
        }
    }

    @Test
    fun queryNameWinsOverFragmentAndInvalidQueryFallsBackToFragment() {
        assertEquals("Install name", SubscriptionNames.fromLinkHints(" Install name ", "Install fragment"))
        assertEquals("Query + title", SubscriptionNames.fromUrl("https://example.com/sub?name=Query%20%2B%20title#Other"))
        assertEquals("Fragment title", SubscriptionNames.fromUrl("https://example.com/sub?name=%0Ahidden#Fragment%20title"))
        assertNull(SubscriptionNames.fromUrl("https://example.com/sub?token=secret"))
        assertNull(SubscriptionNames.fromUrl("content://example.com/sub?name=File"))
    }

    @Test
    fun rootHttpProxyAndSubscriptionLinksRemainDistinct() {
        assertTrue(SubscriptionNames.isSubscriptionUrl("https://example.com/feed".toHttpUrl()))
        assertTrue(SubscriptionNames.isSubscriptionUrl("https://example.com/?token=secret".toHttpUrl()))
        assertFalse(SubscriptionNames.isSubscriptionUrl("https://example.com:8443/#Proxy".toHttpUrl()))
        assertFalse(SubscriptionNames.isSubscriptionUrl("https://example.com:8443/?sni=example.org".toHttpUrl()))
        assertFalse(SubscriptionNames.isSubscriptionUrl("https://user:pass@example.com:8443/?name=Proxy".toHttpUrl()))
    }

    @Test
    fun bodyProfileTitleTakesPrecedenceOverHttpMetadata() {
        val body = "\uFEFF# PROFILE-TITLE: base64:5pyN5Yqh\r\nproxies: []"
        val disposition = "attachment; filename=File.yaml"
        assertEquals("服务", SubscriptionNames.fromResponse(body, "Header", disposition))
        assertEquals("Header + title", SubscriptionNames.fromResponse("", "Header%20+%20title", disposition))
        assertEquals("File", SubscriptionNames.fromResponse("", "", disposition))
    }

    @Test
    fun invalidMetadataFallsThroughToTheNextValidSource() {
        val body = "# profile-title: base64:!!!!\n# profile-title: https://example.com/sub"
        val disposition = "attachment; filename=Provider.yml"
        assertEquals("Provider", SubscriptionNames.fromResponse(body, "Bad%0D%0ATitle", disposition))
        assertNull(SubscriptionNames.fromResponse(body, "Bad%0D%0ATitle", "attachment; filename=.."))
    }

    @Test
    fun dispositionPrefersUtf8FilenameAndFallsBackToPlainFilename() {
        val valid = "attachment; filename=Legacy.txt; filename*=UTF-8''dir%2F%E6%9C%8D%E5%8A%A1+Plus.YAML"
        val invalid = "attachment; filename*=UTF-8''Bad%ZZ; filename=\"Local; profile.conf\""
        assertEquals("服务+Plus", SubscriptionNames.fromResponse("", "", valid))
        assertEquals("Local; profile", SubscriptionNames.fromResponse("", "", invalid))
    }
}
