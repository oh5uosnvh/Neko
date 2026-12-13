package io.nekohasekai.sagernet.ui

import androidx.preference.PreferenceDataStore
import io.nekohasekai.sagernet.GroupOrder
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.Executors

class TemplateGroupScopeTest {
    private val prefs = object : PreferenceDataStore() {
        val bits = mutableMapOf<String, Boolean>()
        val sets = mutableMapOf<String, Set<String>>()
        override fun getBoolean(key: String, defValue: Boolean) = bits[key] ?: defValue
        override fun putBoolean(key: String, value: Boolean) { bits[key] = value }
        override fun getStringSet(key: String, defValues: Set<String>?) = sets[key] ?: defValues
        override fun putStringSet(key: String, values: Set<String>?) { sets[key] = values.orEmpty().toSet() }
    }
    private val settings = TemplateGroupScope(prefs)

    @Test fun globalSortMasksLocalModesAndRestoresThemAfterRecreation() {
        val locals = listOf(GroupOrder.ORIGIN, GroupOrder.BY_DELAY, GroupOrder.BY_NAME,
            GroupOrder.CUSTOM_MANUAL, GroupOrder.CUSTOM)
        fun orders() = locals.map { TemplateGroupScope(prefs).order(it) }
        assertFalse(settings.global(TemplateScope.ORDER))
        assertFalse(settings.global(TemplateScope.FILTER))
        assertEquals(locals, orders())
        settings.setScope(TemplateScope.ORDER, true)
        assertTrue(settings.toggleGlobalCustom())
        assertTrue(orders().all { it == GroupOrder.CUSTOM })
        assertEquals(GroupOrder.CUSTOM, TemplateGroupScope(prefs).order(GroupOrder.ORIGIN))
        assertTrue(settings.toggleGlobalCustom())
        assertEquals(locals.take(3) + listOf(GroupOrder.ORIGIN, GroupOrder.ORIGIN), orders())
        assertFalse(settings.global(TemplateScope.FILTER))
        settings.setScope(TemplateScope.ORDER, false)
        assertEquals(locals, orders())
    }

    @Test fun filterScopePreservesPerGroupSelectionAndCoversFutureIds() {
        settings.setFilter(17, true)
        val local = settings.filters()
        settings.setScope(TemplateScope.FILTER, true)
        assertNull(settings.orderOverride())
        assertFalse(settings.toggleGlobalCustom())
        settings.setFilter(18, true)
        assertTrue(listOf(17L, 18L, 999L).all { TemplateGroupScope(prefs).filters().enabled(it) })
        settings.setFilter(999, false)
        assertFalse(settings.filters().anyEnabled())
        settings.setScope(TemplateScope.FILTER, false)
        assertEquals(local, TemplateGroupScope(prefs).filters())
        assertTrue(local.enabled(17))
        assertFalse(local.enabled(18))
        assertFalse(local.enabled(999))
    }

    @Test fun legacyAndEmptyTemplate() {
        prefs.putBoolean("customNodeFilterEnabled", true)
        settings.setFilter(1, false)
        assertFalse(settings.filters().enabled(1))
        assertTrue(settings.filters().enabled(2))
        settings.setScope(TemplateScope.FILTER, true)
        assertTrue(settings.filters().enabled(1))
        settings.clearFilters()
        assertFalse(settings.filters().anyEnabled())
        settings.setScope(TemplateScope.FILTER, false)
        assertFalse(settings.filters().anyEnabled())
    }

    @Test fun menuToggleRejectsEmptyAndNeverTouchesMaskedLocalValues() {
        assertNull(settings.toggleFilter(17) { emptyList() })
        assertEquals(true, settings.toggleFilter(17) { listOf("renew") })
        settings.setScope(TemplateScope.FILTER, true)
        assertNull(settings.toggleFilter(17) { emptyList() })
        assertEquals(true, settings.toggleFilter(21) { listOf("renew") })
        assertEquals(false, settings.toggleFilter(17) { error("cancel doesn't read template") })
        settings.setScope(TemplateScope.FILTER, false)
        assertTrue(settings.filters().enabled(17))
        assertFalse(settings.filters().enabled(21))
    }

    @Test fun concurrentLocalUpdatesPreserveIndependentSelections() {
        val pool = Executors.newFixedThreadPool(4)
        try {
            (1L..128L).map { pool.submit { settings.setFilter(it, true) } }.forEach { it.get() }
            val snapshot = settings.filters()
            assertTrue((1L..128L).all(snapshot::enabled))
            assertFalse(snapshot.enabled(129))
        } finally { pool.shutdownNow() }
    }
}
