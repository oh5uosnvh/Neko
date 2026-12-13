package io.nekohasekai.sagernet.group

import org.junit.Assert.assertEquals
import org.junit.Test

class ImportedConfigProfilesTest {
    private fun node(name: String, address: String = "$name.example", kind: Class<*> = String::class.java) =
        ImportedConfigProfiles.Identity(name, address to 443, kind)

    @Test
    fun reorderRenameAndAddressEditKeepOwnedIdentities() {
        val before = listOf(node("alpha"), node("beta"), node("removed"))
        val after = listOf(node("renamed", "beta.example"), node("alpha", "new.example"), node("new", kind = Long::class.java))
        assertEquals(listOf(1, 0, null), ImportedConfigProfiles.matches(before, after))
    }

    @Test
    fun identicalNodesStillRetainDistinctIds() {
        val before = List(2) { node("same") }
        assertEquals(listOf(0, 1), ImportedConfigProfiles.matches(before, before))
    }
}
