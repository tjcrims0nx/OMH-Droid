package com.openmind.harness

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Local native Android view interaction and pixel checks. No provider or network calls. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeComposerControlsHostCheck {
    private data class Command(val name: String, val payload: JSONObject)

    private fun state(busy: Boolean = false, canAttach: Boolean = true, withAttachment: Boolean = false): JSONObject =
        JSONObject().put("providers", JSONArray().put("First")).put("selected", 0)
            .put("activeModel", "fake-model").put("busy", busy).put("attachmentsAllowed", canAttach)
            .put("attachments", if (withAttachment) JSONArray().put(JSONObject().put("name", "test.txt")) else JSONArray())

    private fun colorNear(actual: Int, expected: Int, tolerance: Int = 13) =
        Color.alpha(actual) > 220 && kotlin.math.abs(Color.red(actual) - Color.red(expected)) <= tolerance &&
            kotlin.math.abs(Color.green(actual) - Color.green(expected)) <= tolerance &&
            kotlin.math.abs(Color.blue(actual) - Color.blue(expected)) <= tolerance

    private fun draw(button: ImageButton): Bitmap =
        Bitmap.createBitmap(button.width, button.height, Bitmap.Config.ARGB_8888).also { button.draw(Canvas(it)) }

    private fun assertCircle(button: ImageButton, expectedFill: Int, expectedIcon: Int) {
        draw(button).useBitmap { bmp ->
            assertEquals("circle excludes corner", 0, Color.alpha(bmp.getPixel(1, 1)))
            assertTrue("solid/gradient circular fill", colorNear(bmp.getPixel(bmp.width / 4, bmp.height / 2), expectedFill))
            assertTrue("center glyph", colorNear(bmp.getPixel(bmp.width / 2, bmp.height / 2), expectedIcon))
        }
    }

    private inline fun Bitmap.useBitmap(action: (Bitmap) -> Unit) {
        try { action(this) } finally { recycle() }
    }

    private fun tap(view: View) {
        for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val e = MotionEvent.obtain(100, 110, action, view.width / 2f, view.height / 2f, 0)
            try { view.dispatchTouchEvent(e) } finally { e.recycle() }
        }
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    private fun exercise(width: Int, height: Int) {
        Robolectric.buildActivity(Activity::class.java).setup().use { ctl ->
            val activity = ctl.get()
            val commands = mutableListOf<Command>()
            val screen = NativeChatScreen(activity) { kind, payload -> commands.add(Command(kind, payload)) }
            val root = screen.view()
            activity.setContentView(root)
            screen.render(state())
            root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, width, height)
            val attach = root.findViewWithTag<ImageButton>(NativeChatScreen.TAG_ATTACHMENT)
            val send = root.findViewWithTag<ImageButton>(NativeChatScreen.TAG_SEND)
            val model = root.findViewWithTag<Button>(NativeChatScreen.TAG_MODEL_PICKER)
            val composer = root.findViewWithTag<EditText>(NativeChatScreen.TAG_COMPOSER)
            val side = Math.round(activity.resources.displayMetrics.density * 48)
            for (button in listOf(attach, send)) {
                assertEquals(side, button.width)
                assertEquals(side, button.height)
                assertEquals("android.widget.ImageButton", button.accessibilityClassName.toString())
                assertTrue(button.isClickable)
            }
            assertSame(attach.parent, model.parent)
            assertSame(model.parent, send.parent)
            assertTrue(model.width > 0)
            assertEquals("Attach a file", attach.contentDescription.toString())
            assertEquals("Send", send.contentDescription.toString())
            assertTrue(attach.isEnabled)
            assertFalse(send.isEnabled)
            assertCircle(attach, 0xff251d2d.toInt(), 0xfff3e9ff.toInt())
            assertCircle(send, 0xff624878.toInt(), 0xffe6d7f4.toInt())
            tap(send)
            assertTrue(commands.isEmpty())
            tap(attach)
            assertEquals(listOf("pickAttachment"), commands.map { it.name })
            tap(model)
            assertEquals("chooseModel", commands.last().name)
            composer.setText("draft retains existing semantics")
            assertTrue(send.isEnabled)
            assertCircle(send, 0xffbd91e8.toInt(), 0xff211329.toInt())
            draw(send).useBitmap { bitmap ->
                val x = bitmap.width / 2 + bitmap.width / 12
                val y = bitmap.height / 2 + bitmap.height / 12
                assertTrue("arrow has empty lower-right quadrant", colorNear(bitmap.getPixel(x, y), 0xffbd91e8.toInt()))
            }
            tap(send)
            assertEquals("send", commands.last().name)
            assertEquals("draft retains existing semantics", commands.last().payload.getString("text"))
            screen.render(state(busy = true))
            assertEquals("Stop", send.contentDescription.toString())
            assertEquals("Stop", send.tooltipText.toString())
            assertTrue(send.isEnabled)
            assertFalse(attach.isEnabled)
            assertFalse(model.isEnabled)
            val beforeDenied = commands.size
            tap(attach)
            assertEquals(beforeDenied, commands.size)
            assertCircle(attach, 0xff201a27.toInt(), 0xffbcb2c8.toInt())
            draw(send).useBitmap { bitmap ->
                val x = bitmap.width / 2 + bitmap.width / 12
                val y = bitmap.height / 2 + bitmap.height / 12
                assertTrue("Stop has filled square instead of arrow", colorNear(bitmap.getPixel(x, y), 0xff211329.toInt()))
            }
            tap(send)
            assertEquals("stop", commands.last().name)
            screen.render(state())
            assertEquals("Send", send.contentDescription.toString())
            assertTrue(send.isEnabled)
            assertTrue(attach.isEnabled)
            assertTrue(model.isEnabled)
            assertEquals("draft retains existing semantics", composer.text.toString())
            composer.setText("   ")
            assertFalse(send.isEnabled)
            screen.render(state(canAttach = false))
            assertFalse(attach.isEnabled)
            assertEquals("Attachments unavailable for the current workspace state", attach.contentDescription.toString())
            screen.render(state(withAttachment = true))
            assertTrue("attachment-only submission is preserved", send.isEnabled)
            tap(send)
            assertEquals("send", commands.last().name)
            assertEquals("   ", commands.last().payload.getString("text"))
        }
    }

    @Test fun phoneButtonsAndInteractions() = exercise(390, 844)
    @Test fun tabletButtonsAndInteractions() = exercise(1024, 780)
}
