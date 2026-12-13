package io.nekohasekai.sagernet.widget

/** Align the menu label's leading edge in screen coordinates, then fit the surface. */
internal fun choiceMenuLeft(
    frameLeft: Int,
    frameRight: Int,
    popupWidth: Int,
    textStart: Int,
    textInset: Int,
    rtl: Boolean,
): Int {
    val desiredLeft = if (rtl) textStart + textInset - popupWidth else textStart - textInset
    return desiredLeft.coerceIn(frameLeft, frameRight - popupWidth)
}

/** Cap the list so it fits on one side of the row and can scroll when needed. */
internal fun choiceMenuHeight(
    preferredHeight: Int,
    frameTop: Int,
    frameBottom: Int,
    anchorTop: Int,
    anchorBottom: Int,
): Int {
    val available = maxOf(anchorTop - frameTop, frameBottom - anchorBottom)
        .coerceIn(1, frameBottom - frameTop)
    return preferredHeight.coerceIn(1, available)
}
