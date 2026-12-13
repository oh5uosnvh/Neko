package io.nekohasekai.sagernet.ipinfo

/** Display and completion decisions shared by cards and their cached-result dialog. */
internal object TopologyDisplayPolicy {
    /** Hiding is display-only: never discard cached results or start a probe here. */
    inline fun visibleText(hidden: Boolean, content: () -> CharSequence?): CharSequence? =
        if (hidden) null else content()?.takeUnless { it.isBlank() }

    fun showInline(hidden: Boolean, dualColumn: Boolean): Boolean = !hidden && !dualColumn

    /** A literal server address is NOT a result. Entry-only caches need measured attribution. */
    fun hasTestedCache(updatedAt: Long, validEntry: Boolean, entryProvider: String,
                       validExit: Boolean): Boolean =
        updatedAt > 0L && (validExit || (validEntry && entryProvider.isNotBlank()))

    fun testedButton(hasCache: Boolean, probing: Boolean): Boolean = hasCache && !probing

    /** New explicit choice wins; the obsolete address mask is cleared only by migration. */
    fun migratedHidden(explicitHidden: Boolean?, legacyAddressHidden: Boolean): Boolean =
        explicitHidden ?: legacyAddressHidden
}
