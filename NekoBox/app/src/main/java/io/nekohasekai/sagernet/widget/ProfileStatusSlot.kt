package io.nekohasekai.sagernet.widget

import android.content.Context
import android.util.AttributeSet
import android.view.View.MeasureSpec
import android.widget.FrameLayout
import kotlin.math.roundToInt

/** The status may grow with its text while leaving space for the protocol label. */
class ProfileStatusSlot(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {
    private val minimumProtocolWidth = (48f * resources.displayMetrics.density).roundToInt()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val statusWidthSpec = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.AT_MOST) {
            val available = MeasureSpec.getSize(widthMeasureSpec)
            val protocolWidth = minimumProtocolWidth.coerceAtMost(available / 3)
            MeasureSpec.makeMeasureSpec(available - protocolWidth, MeasureSpec.AT_MOST)
        } else {
            widthMeasureSpec
        }
        super.onMeasure(statusWidthSpec, heightMeasureSpec)
    }
}
