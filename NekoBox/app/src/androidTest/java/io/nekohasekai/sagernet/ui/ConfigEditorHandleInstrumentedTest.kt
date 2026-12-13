package io.nekohasekai.sagernet.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.rosemoe.sora.widget.component.Magnifier
import io.github.rosemoe.sora.widget.style.SelectionHandleStyle
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ConfigEditorHandleInstrumentedTest {
    @Test fun insertionAndBothSelectionEndsUseTheSameOpaqueCenteredDrop() {
        val bitmap = Bitmap.createBitmap(80, 100, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            val style = ConfigEditorHandleStyle(1f)
            val anchor = 40f
            val types = intArrayOf(
                SelectionHandleStyle.HANDLE_TYPE_INSERT,
                SelectionHandleStyle.HANDLE_TYPE_LEFT,
                SelectionHandleStyle.HANDLE_TYPE_RIGHT,
            )
            types.forEachIndexed { index, type ->
                val top = 4 + index * 30
                val descriptor = SelectionHandleStyle.HandleDescriptor()
                style.draw(canvas, type, anchor, top.toFloat(), 16, Color.BLUE, descriptor)
                assertEquals(SelectionHandleStyle.ALIGN_CENTER, descriptor.alignment)
                assertEquals(anchor - 9f, descriptor.position.left, 0f)
                assertEquals(anchor + 9f, descriptor.position.right, 0f)
                assertEquals(top.toFloat(), descriptor.position.top, 0f)
                assertEquals(top + 22f, descriptor.position.bottom, 0f)
                assertEquals(Color.BLUE, bitmap.getPixel(34, top + 13))
                assertEquals(Color.BLUE, bitmap.getPixel(46, top + 13))
            }
        } finally {
            bitmap.recycle()
        }
    }

    @Test fun configEditorShowsMagnifierOnlyWhileDraggingInsertionOrMultilineSelection() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val previousId = DataStore.editingId
        val previousConfig = DataStore.serverConfig
        val fixture = """
            {
              "one": "abcdefghijklmnopqrstuvwxyz",
              "two": "abcdefghijklmnopqrstuvwxyz",
              "three": "abcdefghijklmnopqrstuvwxyz"
            }
        """.trimIndent()
        try {
            DataStore.editingId = 0L
            DataStore.serverConfig = fixture
            ActivityScenario.launch<SubscriptionConfigActivity>(
                SubscriptionConfigActivity.jsonProfileIntent(instrumentation.targetContext, 0L),
            ).use { scenario ->
                val deadline = SystemClock.uptimeMillis() + 5_000
                var ready: Boolean
                do {
                    instrumentation.waitForIdleSync()
                    ready = false
                    scenario.onActivity { activity ->
                        val editor = activity.findViewById<ConfigCodeEditor>(R.id.editor)
                        ready = editor.width > 0 && editor.height > 0 && editor.isEditable &&
                            !editor.isRebuildingLayout && editor.text.toString() == fixture
                    }
                    if (!ready) SystemClock.sleep(16)
                } while (!ready && SystemClock.uptimeMillis() < deadline)
                assertTrue("Editor draft and layout should be ready", ready)
                scenario.onActivity { activity ->
                    val editor = activity.findViewById<ConfigCodeEditor>(R.id.editor)
                    val magnifier = editor.getComponent(Magnifier::class.java)
                    assertEquals(1.5f * editor.dpUnit, editor.insertSelectionWidth, 0f)
                    assertFalse(editor.isCursorAnimationEnabled)
                    assertFalse(editor.isStickyTextSelection)
                    assertTrue(magnifier.isEnabled)
                    assertFalse(magnifier.isShowing)
                    assertTrue(editor.requestFocus())

                    // Grab the near-top insertion handle; MG.4 does not impose a minimum popup-space gate.
                    editor.setSelection(1, 13, false)
                    editor.eventHandler.notifyLater()
                    editor.drawForHandles()
                    editor.drag(editor.insertHandleDescriptor, 1, 17, MotionEvent.ACTION_UP) {
                        assertEquals(1, editor.cursor.leftLine)
                        assertEquals(17, editor.cursor.leftColumn)
                    }

                    // A distant opposite endpoint used to prevent the popup for multi-row selection.
                    editor.setSelectionRegion(1, 13, 3, 15, false)
                    editor.drawForHandles()
                    assertFalse(editor.leftHandleDescriptor.position.isEmpty)
                    editor.drag(editor.rightHandleDescriptor, 3, 19, MotionEvent.ACTION_CANCEL) {
                        assertEquals(1, editor.cursor.leftLine)
                        assertEquals(13, editor.cursor.leftColumn)
                        assertEquals(3, editor.cursor.rightLine)
                        assertEquals(19, editor.cursor.rightColumn)
                    }
                }
            }
        } finally {
            DataStore.serverConfig = previousConfig
            DataStore.editingId = previousId
        }
    }

    private fun ConfigCodeEditor.drawForHandles() {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            draw(Canvas(bitmap))
        } finally {
            bitmap.recycle()
        }
    }

    private fun ConfigCodeEditor.drag(
        start: SelectionHandleStyle.HandleDescriptor,
        line: Int,
        column: Int,
        finishAction: Int,
        checkSelection: () -> Unit,
    ) {
        assertFalse(start.position.isEmpty)
        val magnifier = getComponent(Magnifier::class.java)
        val downTime = SystemClock.uptimeMillis()
        val startX = start.position.centerX()
        // The native hit target subtracts the full handle height, so land inside the current row.
        val y = start.position.bottom - start.position.height() / 4f
        val endX = getCharOffsetX(line, column)
        fun touch(action: Int, x: Float) {
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0)
            try {
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                onTouchEvent(event)
            } finally {
                event.recycle()
            }
        }
        touch(MotionEvent.ACTION_DOWN, startX)
        try {
            assertFalse(magnifier.isShowing)
            touch(MotionEvent.ACTION_MOVE, endX)
            assertTrue("Dragging a handle should automatically open the magnifier", magnifier.isShowing)
            checkSelection()
        } finally {
            touch(finishAction, endX)
        }
        assertFalse(magnifier.isShowing)
    }
}
