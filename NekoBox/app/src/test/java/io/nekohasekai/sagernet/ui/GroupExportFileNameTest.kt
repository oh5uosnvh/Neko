package io.nekohasekai.sagernet.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class GroupExportFileNameTest {
    @Test fun usesTheGroupNameAndRequestedExtension() {
        assertEquals("6666.TXT", groupExportFileName("6666", "TXT"))
        assertEquals("\u54e6\u54e6\u54e6.yaml", groupExportFileName("\u54e6\u54e6\u54e6", "yaml"))
        assertEquals("Provider.v2.yaml", groupExportFileName("Provider.v2", "yaml"))
    }

    @Test fun replacesOnlyPathSeparatorsAndControlCharacters() {
        assertEquals("A_B_C_.TXT", groupExportFileName("A/B\\C\n", "TXT"))
        assertEquals("profiles_Literal.yaml", groupExportFileName("profiles_Literal", "yaml"))
    }
}
