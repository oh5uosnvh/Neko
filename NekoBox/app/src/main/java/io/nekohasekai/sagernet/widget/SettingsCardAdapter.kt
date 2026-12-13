package io.nekohasekai.sagernet.widget

import android.annotation.SuppressLint
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceGroupAdapter
import androidx.preference.PreferenceScreen
import androidx.preference.PreferenceViewHolder
import androidx.preference.SwitchPreference
import androidx.recyclerview.widget.RecyclerView
import io.nekohasekai.sagernet.R
import java.util.IdentityHashMap

/** Immutable, rebuilt on hierarchy/visibility changes, never from the drawing loop. */
internal class SettingsCardIndex(source: List<Preference>) {
    val preferences = ArrayList<Preference>()
    val sourcePositions: IntArray
    val sourceToPosition = IntArray(source.size) { RecyclerView.NO_POSITION }
    val sections = ArrayList<IntRange>()
    val sectionAt: IntArray
    val reserveIconSlot: BooleanArray

    init {
        val positions = ArrayList<Int>()
        val populated = IdentityHashMap<PreferenceCategory, Boolean>()
        fun hasContent(group: PreferenceCategory): Boolean = populated[group] ?: run {
            var found = false
            for (i in 0 until group.preferenceCount) {
                val child = group.getPreference(i)
                if (!child.isVisible) continue
                // Only categories are headings; a nested PreferenceScreen/custom group is
                // still a real clickable preference even when it has no children here.
                if (child !is PreferenceCategory || hasContent(child)) found = true
            }
            populated[group] = found
            found
        }
        fun closeEmptyHeadings(first: Int) {
            while (preferences.size > first) {
                preferences.removeAt(preferences.lastIndex)
                sourceToPosition[positions.removeAt(positions.lastIndex)] = RecyclerView.NO_POSITION
            }
        }
        var first = 0
        var hasRows = false
        var previousHeading: PreferenceCategory? = null
        source.forEachIndexed { sourcePosition, preference ->
            if (preference is PreferenceCategory) {
                // Do not mutate isVisible: a later visible child must revive its category.
                if (!hasContent(preference)) return@forEachIndexed
                if (hasRows) {
                    sections.add(first until preferences.size)
                    first = preferences.size
                    hasRows = false
                } else if (previousHeading != null) {
                    var parent = preference.parent
                    while (parent != null && parent !== previousHeading) parent = parent.parent
                    // Only keep stacked ancestor headings. An unrelated heading with no
                    // displayed content (e.g. a collapsed group) must not label its sibling.
                    if (parent == null) closeEmptyHeadings(first)
                }
                previousHeading = preference
                // Consecutive parent/nested headings stay with their first content row,
                // rather than producing an empty parent-heading card.
                if (preference.title.isNullOrEmpty() && preference.summary.isNullOrEmpty() &&
                    preference.icon == null) return@forEachIndexed
            } else {
                hasRows = true
            }
            sourceToPosition[sourcePosition] = preferences.size
            preferences.add(preference)
            positions.add(sourcePosition)
        }
        if (!hasRows) closeEmptyHeadings(first)
        if (preferences.size > first) sections.add(first until preferences.size)
        sourcePositions = positions.toIntArray()
        sectionAt = IntArray(preferences.size)
        reserveIconSlot = BooleanArray(preferences.size)
        sections.forEachIndexed { section, range ->
            val parentsWithIcons = range.map { preferences[it] }
                .filter { it !is PreferenceCategory && it.icon != null }.map { it.parent }.toSet()
            for (position in range) {
                sectionAt[position] = section
                reserveIconSlot[position] = preferences[position].parent in parentsWithIcons
            }
        }
    }
}

/**
 * A presentation adapter, not a new preference hierarchy. Original Preference objects and the
 * stock adapter own IDs, listeners, widget inflation, resetState(), payloads and persistence.
 * Filtering only empty/untitled category headings avoids zero-height recycled ghost rows.
 */
@SuppressLint("RestrictedApi")
class SettingsCardAdapter(screen: PreferenceScreen) : RecyclerView.Adapter<PreferenceViewHolder>(),
    PreferenceGroup.PreferencePositionCallback {
    private val source = PreferenceGroupAdapter(screen)
    internal var index = buildIndex()
        private set
    private var decoration: SettingsCardDecoration? = null
    private var observing = false
    private val summaries = java.util.WeakHashMap<PreferenceViewHolder, SummaryBinding>()

    private class SummaryBinding(val parent: ViewGroup) {
        val motion = ContentSwap(parent)
        var preference: Preference? = null
    }

    private fun buildIndex() = SettingsCardIndex(List(source.itemCount) {
        source.getItem(it)!!.also { preference ->
            if (preference is PreferenceCategory) {
                preference.layoutResource = R.layout.preference_settings_card_heading
            } else if (preference is SwitchPreference) {
                // Shared presentation for stock and long-click switches across every editor.
                preference.widgetLayoutResource = R.layout.preference_widget_switch
            }
        }
    })

    private val changes = object : RecyclerView.AdapterDataObserver() {
        override fun onChanged() = refreshStructure()
        override fun onItemRangeInserted(positionStart: Int, itemCount: Int) = refreshStructure()
        override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) = refreshStructure()
        override fun onItemRangeMoved(fromPosition: Int, toPosition: Int, itemCount: Int) = refreshStructure()
        override fun onItemRangeChanged(positionStart: Int, itemCount: Int) =
            onItemRangeChanged(positionStart, itemCount, null)

        override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) {
            if ((positionStart until positionStart + itemCount).any { source.getItem(it) is PreferenceCategory }) {
                val next = buildIndex()
                val structureChanged = !next.sourcePositions.contentEquals(index.sourcePositions) ||
                    next.sections != index.sections
                index = next
                if (structureChanged) {
                    notifyDataSetChanged()
                    return
                }
            }
            // Keep AndroidX's non-null Preference payload: the same holder/widget is rebound
            // in place, so ReferenceSwitch's running animation is not replaced by a crossfade.
            for (sourcePosition in positionStart until positionStart + itemCount) {
                val position = index.sourceToPosition.getOrNull(sourcePosition) ?: continue
                if (position != RecyclerView.NO_POSITION) notifyItemChanged(position, payload ?: getItem(position))
            }
        }
    }

    init {
        setHasStableIds(source.hasStableIds())
        observe()
    }

    private fun observe() {
        if (!observing) {
            source.registerAdapterDataObserver(changes)
            observing = true
        }
    }

    private fun refreshStructure() {
        index = buildIndex()
        // Stock PreferenceGroupAdapter also uses this for hierarchy changes by default.
        // It invalidates cached decoration insets, including a recycled new first/last row.
        notifyDataSetChanged()
    }

    fun getItem(position: Int): Preference? = index.preferences.getOrNull(position)
    override fun getItemCount(): Int = index.preferences.size
    override fun getItemId(position: Int): Long = source.getItemId(index.sourcePositions[position])

    override fun getItemViewType(position: Int): Int =
        source.getItemViewType(index.sourcePositions[position])

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PreferenceViewHolder =
        source.onCreateViewHolder(parent, viewType)

    override fun onBindViewHolder(holder: PreferenceViewHolder, position: Int) {
        val preference = getItem(position)!!
        val sourcePosition = index.sourcePositions[position]
        val switch = holder.findViewById(android.R.id.switch_widget) as? ReferenceSwitch
        val summary = holder.findViewById(android.R.id.summary) as? TextView
        val summaryParent = summary?.parent as? ViewGroup
        val summaryBinding = summaryParent?.let { summaries.getOrPut(holder) { SummaryBinding(it) } }
        val bind = {
            if (switch == null) source.onBindViewHolder(holder, sourcePosition)
            else switch.bind(preference) { source.onBindViewHolder(holder, sourcePosition) }
        }
        if (summary != null && summaryBinding != null && summaryBinding.preference === preference &&
            summary.parent === summaryBinding.parent &&
            !android.text.TextUtils.equals(summary.text, preference.summary)) {
            summaryBinding.motion.change(summary, summary, update = bind)
        } else bind()
        summaryBinding?.preference = preference

        holder.itemView.apply {
            // AndroidX restores its original selector in resetState() on each bind.
            val start = paddingStart
            val top = paddingTop
            val end = paddingEnd
            val bottom = paddingBottom
            setBackgroundResource(R.drawable.pre26_preference_focus)
            setPaddingRelative(start, top, end, bottom)
            if (Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
        }
        holder.setDividerAllowedAbove(false)
        holder.setDividerAllowedBelow(false)
        val heading = preference is PreferenceCategory
        ViewCompat.setAccessibilityHeading(holder.itemView, heading)
        val icon = holder.findViewById(android.R.id.icon)
        if (heading) {
            if (preference.icon == null) icon?.visibility = View.GONE
        } else {
            val iconFrame = icon?.parent as? LinearLayout
            val row = iconFrame?.parent as? LinearLayout
            val title = holder.findViewById(android.R.id.title) as? TextView
            if (iconFrame != null && row != null && title != null && title.parent?.parent === row) {
                // AndroidX reserves 56dp for a standard 24dp icon. Halve the 32dp
                // clearance while retaining the full slot for rows reserving icon space.
                val inset = row.resources.getDimensionPixelSize(R.dimen.settings_card_heading_inset)
                val gap = row.resources.getDimensionPixelSize(R.dimen.settings_preference_icon_gap)
                val slot = (24 * row.resources.displayMetrics.density + 0.5f).toInt()
                iconFrame.minimumWidth = slot + gap
                iconFrame.setPaddingRelative(0, iconFrame.paddingTop, gap, iconFrame.paddingBottom)
                iconFrame.visibility = when {
                    preference.icon != null -> View.VISIBLE
                    index.reserveIconSlot[position] -> View.INVISIBLE
                    else -> View.GONE
                }
                row.setPaddingRelative(inset, row.paddingTop, inset, row.paddingBottom)
                title.apply {
                    setSingleLine(false)
                    ellipsize = null
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                }
            }
        }
    }

    override fun getPreferenceAdapterPosition(key: String): Int =
        mappedPosition(source.getPreferenceAdapterPosition(key))

    override fun getPreferenceAdapterPosition(preference: Preference): Int =
        mappedPosition(source.getPreferenceAdapterPosition(preference))

    private fun mappedPosition(sourcePosition: Int): Int {
        val position = index.sourceToPosition.getOrNull(sourcePosition) ?: return RecyclerView.NO_POSITION
        if (position != RecyclerView.NO_POSITION) return position
        val category = source.getItem(sourcePosition) as? PreferenceCategory ?: return position
        // scrollToPreference(untitledCategory) still lands on that category's first child.
        for (i in sourcePosition + 1 until source.itemCount) {
            var parent = source.getItem(i)?.parent
            while (parent != null && parent !== category) parent = parent.parent
            if (parent === category && index.sourceToPosition[i] != RecyclerView.NO_POSITION) {
                return index.sourceToPosition[i]
            }
        }
        return RecyclerView.NO_POSITION
    }

    private var previousAccessibility: androidx.recyclerview.widget.RecyclerViewAccessibilityDelegate? = null
    private var cardAccessibility: androidx.recyclerview.widget.RecyclerViewAccessibilityDelegate? = null

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        observe()
        index = buildIndex()
        decoration = SettingsCardDecoration(recyclerView.context, this).also {
            recyclerView.addItemDecoration(it)
        }
        previousAccessibility = recyclerView.compatAccessibilityDelegate
        cardAccessibility = SettingsCardAccessibility(recyclerView, this).also {
            recyclerView.setAccessibilityDelegateCompat(it)
        }
        source.onAttachedToRecyclerView(recyclerView)
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        decoration?.let { recyclerView.removeItemDecoration(it) }
        decoration = null
        if (recyclerView.compatAccessibilityDelegate === cardAccessibility) {
            recyclerView.setAccessibilityDelegateCompat(previousAccessibility)
        }
        previousAccessibility = null
        cardAccessibility = null
        source.unregisterAdapterDataObserver(changes)
        observing = false
        source.onDetachedFromRecyclerView(recyclerView)
        super.onDetachedFromRecyclerView(recyclerView)
    }

    override fun onViewRecycled(holder: PreferenceViewHolder) {
        summaries[holder]?.apply {
            motion.finish()
            preference = null
        }
        source.onViewRecycled(holder)
    }
    override fun onFailedToRecycleView(holder: PreferenceViewHolder): Boolean = source.onFailedToRecycleView(holder)
    override fun onViewAttachedToWindow(holder: PreferenceViewHolder) = source.onViewAttachedToWindow(holder)
    override fun onViewDetachedFromWindow(holder: PreferenceViewHolder) = source.onViewDetachedFromWindow(holder)
}

/** Stock preference accessibility only recognizes PreferenceGroupAdapter, so forward it here. */
@Suppress("DEPRECATION")
private class SettingsCardAccessibility(
    private val list: RecyclerView,
    private val adapter: SettingsCardAdapter,
) : androidx.recyclerview.widget.RecyclerViewAccessibilityDelegate(list) {
    private val defaultItemDelegate = super.getItemDelegate()
    private val preferenceItemDelegate = object : androidx.core.view.AccessibilityDelegateCompat() {
        override fun onInitializeAccessibilityNodeInfo(
            host: android.view.View,
            info: androidx.core.view.accessibility.AccessibilityNodeInfoCompat,
        ) {
            defaultItemDelegate.onInitializeAccessibilityNodeInfo(host, info)
            adapter.getItem(list.getChildAdapterPosition(host))?.onInitializeAccessibilityNodeInfo(info)
        }

        override fun performAccessibilityAction(host: android.view.View, action: Int, args: android.os.Bundle?): Boolean =
            defaultItemDelegate.performAccessibilityAction(host, action, args)
    }

    override fun getItemDelegate(): androidx.core.view.AccessibilityDelegateCompat = preferenceItemDelegate
}
