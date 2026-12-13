package moe.matsuri.nb4a.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.Shader
import android.view.MotionEvent
import android.view.View
import io.nekohasekai.sagernet.R

/** HSV saturation/value plane with a separate hue strip. */
internal class ThemeSpectrumView(context: Context, initialColor: Int) : View(context) {
    private val hsv = FloatArray(3).also { Color.colorToHSV(initialColor, it) }
    private val plane = RectF()
    private val strip = RectF()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density = resources.displayMetrics.density
    private var planeShader: Shader? = null
    private var stripShader: Shader? = null
    private var dragHue = false
    var onColorChanged: (Int) -> Unit = {}
    val color: Int get() = Color.HSVToColor(hsv)

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = context.getString(R.string.theme_color_spectrum) + ", " +
            context.getString(R.string.theme_color_hue)
    }

    fun setColor(color: Int) {
        Color.colorToHSV(color, hsv)
        updatePlane()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val inset = 9f * density
        val stripHeight = 24f * density
        if (w <= 2 * inset || h <= stripHeight + 4 * inset) return
        plane.set(inset, inset, w - inset, h - stripHeight - 3 * inset)
        strip.set(inset, h - stripHeight - inset, w - inset, h - inset)
        stripShader = LinearGradient(strip.left, 0f, strip.right, 0f, intArrayOf(
            Color.RED, Color.YELLOW, Color.GREEN, Color.CYAN, Color.BLUE, Color.MAGENTA, Color.RED,
        ), null, Shader.TileMode.CLAMP)
        updatePlane()
    }

    private fun updatePlane() {
        if (plane.isEmpty) return
        val hueColor = Color.HSVToColor(floatArrayOf(hsv[0], 1f, 1f))
        planeShader = ComposeShader(
            LinearGradient(plane.left, 0f, plane.right, 0f, Color.WHITE, hueColor, Shader.TileMode.CLAMP),
            LinearGradient(0f, plane.top, 0f, plane.bottom, Color.TRANSPARENT, Color.BLACK, Shader.TileMode.CLAMP),
            PorterDuff.Mode.SRC_OVER,
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (plane.isEmpty) return
        val radius = 6f * density
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        paint.shader = planeShader
        canvas.drawRoundRect(plane, radius, radius, paint)
        paint.shader = stripShader
        canvas.drawRoundRect(strip, radius, radius, paint)
        paint.shader = null
        drawMarker(canvas, plane.left + hsv[1] * plane.width(), plane.bottom - hsv[2] * plane.height(), radius)
        drawMarker(canvas, strip.left + hsv[0] / 360f * strip.width(), strip.centerY(), radius)
    }

    private fun drawMarker(canvas: Canvas, x: Float, y: Float, radius: Float) {
        paint.style = Paint.Style.STROKE
        paint.color = Color.BLACK
        paint.strokeWidth = 3.5f * density
        canvas.drawCircle(x, y, radius, paint)
        paint.color = Color.WHITE
        paint.strokeWidth = 1.5f * density
        canvas.drawCircle(x, y, radius, paint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (plane.isEmpty) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragHue = event.y >= (plane.bottom + strip.top) / 2f
                parent.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> Unit
            MotionEvent.ACTION_CANCEL -> {
                parent.requestDisallowInterceptTouchEvent(false)
                return true
            }
            else -> return true
        }
        val x = ((event.x - plane.left) / plane.width()).coerceIn(0f, 1f)
        if (dragHue) {
            hsv[0] = (360f * x).coerceAtMost(359.999f)
            updatePlane()
        } else {
            hsv[1] = x
            hsv[2] = ((plane.bottom - event.y) / plane.height()).coerceIn(0f, 1f)
        }
        onColorChanged(color)
        invalidate()
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            parent.requestDisallowInterceptTouchEvent(false)
            performClick()
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
