package io.nekohasekai.sagernet.widget

import android.content.Context
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatTextView

/** API 21 compatible, remeasures after card/traffic/font-width changes. No fixed character limit. */
class ServerPortTextView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = android.R.attr.textViewStyle,
) : AppCompatTextView(context, attrs, defStyleAttr) {
    private var endpoint = ""

    init {
        setSingleLine(true)
        ellipsize = null
        textDirection = TEXT_DIRECTION_LTR
    }

    fun setEndpoint(value: String) {
        endpoint = value
        contentDescription = value
        text = value
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val available = (measuredWidth - compoundPaddingLeft - compoundPaddingRight).coerceAtLeast(0)
        val fitted = ServerPortTextPolicy.fit(endpoint, available.toFloat()) { paint.measureText(it) }
        if (text.toString() != fitted) {
            text = fitted
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }
}
