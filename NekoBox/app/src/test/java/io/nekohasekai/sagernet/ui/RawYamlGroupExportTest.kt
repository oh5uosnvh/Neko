package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.group.SubscriptionConfigStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RawYamlGroupExportTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun onlyOriginalYamlCanBeExportedAndItsExactBodyIsUsed() {
        val store = io.nekohasekai.sagernet.group.SubscriptionConfigFileStore(temp.newFolder())
        val source = "\uFEFF# original\r\nproxies: []\r\n"
        store.save(1, source, "subscription/http")
        assertEquals(source, store.read(1)!!.rawYamlForExport())

        store.save(2, "socks5://node.example:1080#n\r\n", "subscription/http")
        assertNull(store.read(2)!!.rawYamlForExport())
        store.save(3, "{\"outbounds\":[]}\n", "subscription/http")
        assertNull(store.read(3)!!.rawYamlForExport())
        store.save(1, "socks5://edited.example:1080\n", SubscriptionConfigStore.LOCAL_EDIT_USER_AGENT)
        assertEquals(source, store.read(1)!!.rawYamlForExport())
    }
}
