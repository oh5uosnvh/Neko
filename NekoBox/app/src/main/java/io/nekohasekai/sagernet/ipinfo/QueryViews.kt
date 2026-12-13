package io.nekohasekai.sagernet.ipinfo

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewPropertyAnimator
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.*
import com.google.android.material.snackbar.Snackbar
import io.nekohasekai.sagernet.widget.useCardSurface
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ui.*
import io.nekohasekai.sagernet.widget.ContentMotion
import io.nekohasekai.sagernet.widget.canAnimateContent

internal fun Context.column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
internal fun Context.queryText(value: String, sp: Float) = TextView(this).apply {
    text = value; textSize = sp; setTextColor(editorColor(R.color.surge_text_primary))
}
private fun Context.card() = column().apply {
    background = editorShape(editorColor(R.color.vpn_bar_panel), editorDp(14).toFloat())
    val pad = editorDp(12); setPadding(pad, pad, pad, pad)
}
private fun LinearLayout.addCard(view: View) = addView(view, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = context.editorDp(6) })
private fun LinearLayout.divider() = addView(View(context).apply {
    setBackgroundColor(context.editorColor(R.color.surge_text_secondary)); alpha = .22f
}, LinearLayout.LayoutParams(-1, context.editorDp(1)).apply { topMargin = context.editorDp(5); bottomMargin = topMargin })
private fun Context.ipLabel(ip: String, code: String) = queryText("${IpOwner.countryFlag(code)} $ip".trim(), 17f).apply {
    setTypeface(typeface, Typeface.BOLD); gravity = Gravity.CENTER_VERTICAL; minimumHeight = editorDp(44); isFocusable = true
    contentDescription = "复制 IP：$ip"
    setOnClickListener {
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("IP", ip))
        Snackbar.make(it, "已复制", 1000).useCardSurface().show()
    }
}

private val exitLayoutEasing = AccelerateDecelerateInterpolator()
private fun ViewPropertyAnimator.exitLayoutTiming() = setDuration(375L).setInterpolator(exitLayoutEasing)

/** Swaps old pixels out without delaying result binding or allowing stale callbacks to replace the new view. */
internal open class QuerySection(ctx: Context, private val parallelSwap: Boolean = false) : FrameLayout(ctx) {
    private var outgoing: View? = null
    private fun finish() {
        outgoing?.let { it.animate().cancel(); overlay.remove(it) }; outgoing = null
        getChildAt(0)?.let { it.animate().cancel(); ContentMotion.apply(it, 1f) }
    }
    fun clear() {
        finish()
        removeAllViews()
    }
    fun render(next: View) {
        val old = getChildAt(0)
        val animate = old != null && old.width > 0 && old.height > 0 && canAnimateContent()
        // A refresh can replace a partially revealed exit. Keep its current appearance in the overlay.
        val oldAlpha = old?.alpha ?: 1f
        clear(); addView(next, LayoutParams(-1, -2))
        if (!animate || old == null) return
        // Keep only the outgoing view in the overlay, not in the touch/accessibility tree.
        // Unlike a bitmap ghost this also works for a full-width card on high-density phones.
        outgoing = old; overlay.add(old)
        if (parallelSwap) ContentMotion.apply(old, oldAlpha)
        ContentMotion.apply(next, 0f)
        fun enter() {
            val reveal = next.animate().alpha(1f).scaleX(1f).scaleY(1f)
            if (parallelSwap) reveal.exitLayoutTiming()
            else reveal.setDuration(ContentMotion.ENTER_MS).setInterpolator(ContentMotion.easing)
            reveal.start()
        }
        if (parallelSwap) enter()
        old.animate().alpha(0f).scaleX(old.scaleX * .85f).scaleY(old.scaleY * .85f).setDuration(ContentMotion.EXIT_MS).withEndAction {
            if (outgoing === old) {
                overlay.remove(old); outgoing = null
                if (!parallelSwap) enter()
            }
        }.start()
    }
    override fun onDetachedFromWindow() { finish(); super.onDetachedFromWindow() }
    fun message(title: String, note: String) {
        render(context.column().apply { addCard(context.card().apply {
            addView(context.queryText(title, 15f)); addView(context.queryText(note, 13f))
        }) })
    }
}

/** Only the content currently on screen participates in measurement. */
internal class QueryExitSection(context: Context) : QuerySection(context, parallelSwap = true)

/** Like a moved list item, start at the last displayed position and translate to the new layout. */
internal class QueryEntrySection(context: Context) : QuerySection(context) {
    private var lastLayoutTop: Int? = null

    fun resetMove() {
        animate().cancel()
        translationY = 0f
        lastLayoutTop = null
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val oldTop = lastLayoutTop
        lastLayoutTop = top
        if (oldTop == null || oldTop == top) return
        val previousY = oldTop + translationY
        animate().cancel()
        translationY = if (canAnimateContent()) previousY - top else 0f
        if (translationY != 0f) animate().translationY(0f).exitLayoutTiming().start()
    }

    override fun onDetachedFromWindow() { resetMove(); super.onDetachedFromWindow() }
}

/** Heading, source, address and ownership are one surface. A failed attribution never hides a resolved IP. */
internal class QueryReportCard(ctx: Context, title: String, detail: String = "") : LinearLayout(ctx) {
    private val surface = ctx.card()
    init {
        orientation = VERTICAL; addCard(surface)
        surface.addView(ctx.queryText(title, 15f).apply { setTypeface(typeface, Typeface.BOLD) })
        if (detail.isNotBlank()) surface.addView(ctx.queryText(detail, 13f))
    }
    fun note(value: String) { surface.addView(context.queryText(value, 13f)) }
    fun address(ip: String, compact: Boolean, manual: Boolean): (AddressReport?) -> Unit {
        surface.divider()
        val slot = QuerySection(context); surface.addView(slot)
        fun details(r: AddressReport?, fallback: String): LinearLayout = context.column().apply {
            addView(context.ipLabel(ip, r?.country.orEmpty()), LinearLayout.LayoutParams(-1, -2))
            if (r == null) addView(context.queryText(fallback, 13f))
            else {
                if (r.basicOnly) {
                    r.basicOnlyRows().forEach { (key, value) ->
                        addView(context.queryText("$key    $value", 14f))
                    }
                } else {
                    val place = listOf(countryName(r.country), r.city).filter(String::isNotBlank).joinToString(" ")
                    if (compact) addView(context.queryText(r.localLabel.ifBlank {
                        listOf(place, r.org.ifBlank { r.asn }).filter(String::isNotBlank).joinToString(" ")
                    }.ifBlank { "归属未知" }, 14f)) else {
                        listOf("地区" to place, "ASN" to r.asn, "组织" to r.org).forEach { (k, v) ->
                            addView(context.queryText("$k    ${v.ifBlank { "未知" }}", 14f))
                        }
                        if (r.showExtraFacts(manual)) addFacts(r)
                    }
                }
            }
        }
        slot.render(details(null, "正在查询归属…"))
        return { r -> slot.render(details(r, "本次未取得归属")) }
    }
    private fun LinearLayout.addFacts(r: AddressReport) {
        val types = mapOf("hosting" to "机房", "datacenter" to "机房", "isp" to "家宽", "residential" to "家宽", "mobile" to "移动", "business" to "企业", "edu" to "教育网", "pseudo" to "伪家宽")
        listOf("注册地" to "${IpOwner.countryFlag(r.registered)} ${countryName(r.registered)}".trim(),
            "原生性" to when (r.native) { "native" -> "原生 IP"; "broadcast" -> "广播 IP"; else -> "未知" },
            "类型" to types[r.type].orEmpty(), "黑名单" to when (r.listed) { true -> "命中"; false -> "干净"; null -> "未知" }
        ).chunked(2).forEach { pair ->
            addView(LinearLayout(context).apply { pair.forEachIndexed { index, (k, v) ->
                addView(context.column().apply {
                    background = editorShape(context.editorColor(R.color.pre26_card_surface), context.editorDp(10).toFloat())
                    val pad = context.editorDp(8); setPadding(pad, pad, pad, pad)
                    addView(context.queryText(k, 12f)); addView(context.queryText(v.ifBlank { "未知" }, 16f).apply {
                        setTypeface(typeface, Typeface.BOLD)
                        when (v) { "原生 IP", "干净" -> setTextColor(0xff109865.toInt()); "命中" -> setTextColor(0xffe54848.toInt()); "机房" -> setTextColor(0xffd48923.toInt()) }
                    })
                }, LayoutParams(0, -2, 1f).apply { if (index == 1) marginStart = context.editorDp(6) })
            } }, LayoutParams(-1, -2).apply { topMargin = context.editorDp(6) })
        }
    }
}
