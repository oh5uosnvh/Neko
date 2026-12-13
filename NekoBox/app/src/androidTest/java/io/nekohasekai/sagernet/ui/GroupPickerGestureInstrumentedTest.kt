package io.nekohasekai.sagernet.ui

import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.ProxyGroup
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GroupPickerGestureInstrumentedTest {
    @Test fun onlyTheInitialHandlePressGrabsEvenDuringRecovery() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val context = ContextThemeWrapper(instrumentation.targetContext, R.style.Theme_SagerNet)
            val list = GroupPickerRecyclerView(context)
            val adapter = GroupPickerAdapter(context, (1L..8L).map { ProxyGroup(id = it, name = "Group $it") },
                { 1L }, { ColorDrawable(if (it) Color.BLUE else Color.GRAY) }, Color.BLACK, Color.GRAY) { }
            list.layoutManager = LinearLayoutManager(context)
            list.adapter = adapter
            val drag = GroupPickerDragCallback(adapter, {}, {}, {})
            val helper = ItemTouchHelper(drag)
            list.attachDragHelper(helper)
            list.onHandleDown = { if (!drag.isSelected) helper.startDrag(it) }
            fun dp(v: Int) = (v * context.resources.displayMetrics.density).toInt()
            val width = dp(250)
            val height = dp(200)
            FrameLayout(context).addView(list) // RecyclerView can ask its parent not to intercept a scroll.
            list.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            list.layout(0, 0, width, height)
            val holder = list.findViewHolderForAdapterPosition(0) as GroupPickerAdapter.Holder
            val other = list.findViewHolderForAdapterPosition(1) as GroupPickerAdapter.Holder
            assertTrue(holder.row.isSelected)
            assertFalse(other.row.isSelected)
            assertEquals(Color.BLUE, (holder.nameCard.background as ColorDrawable).color)
            assertEquals(Color.GRAY, (other.nameCard.background as ColorDrawable).color)
            val marks = ArrayList<View>()
            holder.row.findViewsWithText(marks, "✓", View.FIND_VIEWS_WITH_TEXT)
            assertTrue("The themed card alone marks selection", marks.isEmpty())

            val grip = Rect(0, 0, holder.handle.width, holder.handle.height)
            list.offsetDescendantRectToMyCoords(holder.handle, grip)
            val x = grip.centerX().toFloat()
            val y = grip.centerY().toFloat()
            val outside = grip.left - 1f
            assertTrue(grip.width() < dp(48) && grip.height() < holder.row.height)
            var down = 0L
            fun touch(action: Int, atX: Float, atY: Float = y) {
                val now = SystemClock.uptimeMillis()
                if (action == MotionEvent.ACTION_DOWN) down = now
                val event = MotionEvent.obtain(down, now, action, atX, atY, 0)
                try { list.dispatchTouchEvent(event) } finally { event.recycle() }
            }
            try {
                touch(MotionEvent.ACTION_DOWN, x, grip.top - 1f)
                assertFalse("Blank space above the grip is not a drag handle", drag.isSelected)
                touch(MotionEvent.ACTION_CANCEL, x, grip.top - 1f)
                touch(MotionEvent.ACTION_DOWN, outside)
                touch(MotionEvent.ACTION_MOVE, x)
                assertFalse("Sliding onto the grip cannot start a drag", drag.isSelected)
                touch(MotionEvent.ACTION_CANCEL, x)
                touch(MotionEvent.ACTION_DOWN, x)
                assertTrue("A grip DOWN starts dragging immediately", drag.isSelected)
                touch(MotionEvent.ACTION_MOVE, x, y + dp(2))
                touch(MotionEvent.ACTION_UP, x, y + dp(2))
                assertFalse(drag.isSelected)
                // No frame is pumped between release and the next DOWN. The helper would
                // normally re-select its RecoverAnimation when the body is touched here.
                touch(MotionEvent.ACTION_DOWN, outside)
                assertFalse("Touching the recovering row cannot re-grab it", drag.isSelected)
                touch(MotionEvent.ACTION_MOVE, x, y - dp(30))
                touch(MotionEvent.ACTION_MOVE, x, y - dp(80))
                assertFalse(drag.isSelected)
                assertTrue("Body swipes still scroll the list", list.computeVerticalScrollOffset() > 0)
                assertEquals((1L..8L).toList(), adapter.ids)
                touch(MotionEvent.ACTION_CANCEL, x, y - dp(80))
            } finally {
                drag.close()
                helper.attachToRecyclerView(null)
            }
        }
    }
}
