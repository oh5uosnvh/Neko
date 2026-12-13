package io.nekohasekai.sagernet.widget

import android.content.Context
import android.util.AttributeSet
import android.view.View
import androidx.drawerlayout.widget.DrawerLayout

/** Compatibility host for old Toolbar/Configuration callbacks; contains no drawer views. */
class NavigationPopupHost @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : DrawerLayout(context, attrs, defStyleAttr) {
    var onOpenNavigation: (() -> Unit)? = null

    init {
        setDrawerLockMode(LOCK_MODE_LOCKED_CLOSED)
    }

    override fun openDrawer(gravity: Int) { onOpenNavigation?.invoke() }
    override fun openDrawer(gravity: Int, animate: Boolean) { onOpenNavigation?.invoke() }
    override fun openDrawer(drawerView: View) { onOpenNavigation?.invoke() }
    override fun openDrawer(drawerView: View, animate: Boolean) { onOpenNavigation?.invoke() }
}
