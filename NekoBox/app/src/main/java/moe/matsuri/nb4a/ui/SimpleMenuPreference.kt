/*
 * Copyright (C) 2020 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package moe.matsuri.nb4a.ui

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Spinner
import android.widget.TextView
import androidx.preference.DropDownPreference
import androidx.preference.PreferenceViewHolder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.widget.ChoiceMenuPopup
import io.nekohasekai.sagernet.widget.ThemedChoiceAdapter

/**
 * Bend [DropDownPreference] to support
 * [Simple Menus](https://material.google.com/components/menus.html#menus-behavior).
 */


open class SimpleMenuPreference
@JvmOverloads constructor(
    context: Context?,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.preference.R.attr.dropdownPreferenceStyle,
    defStyleRes: Int = 0
) : DropDownPreference(context!!, attrs, defStyleAttr, defStyleRes) {

    private lateinit var mAdapter: ThemedChoiceAdapter
    private var anchor: View? = null
    private var choicePopup: ChoiceMenuPopup? = null

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        choicePopup?.cancelImmediately()
        super.onBindViewHolder(holder)
        anchor = holder.itemView
        holder.itemView.findViewById<Spinner>(R.id.spinner).apply {
            onItemSelectedListener = null // Layout is not a user selection.
            layoutParams.width = ViewGroup.LayoutParams.WRAP_CONTENT
            isClickable = false
        }
    }

    protected open fun allowReselect(value: String): Boolean = false

    override fun onClick() {
        val target = anchor ?: return
        if (choicePopup != null || !target.isAttachedToWindow || !isEnabled) return
        val values = entryValues?.map { it.toString() } ?: return
        val previous = value
        val title = target.findViewById<TextView>(android.R.id.title)
        lateinit var popup: ChoiceMenuPopup
        popup = ChoiceMenuPopup(target, title, mAdapter, findIndexOfValue(value)) { selected ->
            if (choicePopup === popup) choicePopup = null
            if (selected != null && anchor === target && target.isAttachedToWindow &&
                isEnabled && value == previous && entryValues?.map { it.toString() } == values) {
                values.getOrNull(selected)?.let { next ->
                    if ((next != value || allowReselect(next)) && callChangeListener(next)) value = next
                }
            }
        }
        choicePopup = popup
        popup.show()
    }

    override fun onDetached() {
        anchor = null
        choicePopup?.cancelImmediately()
        choicePopup = null
        super.onDetached()
    }

    override fun createAdapter(): ArrayAdapter<CharSequence?> {
        mAdapter = ThemedChoiceAdapter(context) { findIndexOfValue(value) }
        return mAdapter
    }

    override fun setValue(value: String?) {
        super.setValue(value)
        if (::mAdapter.isInitialized) mAdapter.notifyDataSetChanged()
    }
}
