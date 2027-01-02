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
import java.io.File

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

    private fun approx(pixel: Int, expected: Int, alpha: Int) {
        assertEquals("opacity", alpha.toDouble(), Color.alpha(pixel).toDouble(), 14.0)
        assertEquals(Color.red(expected).toDouble(), Color.red(pixel).toDouble(), 14.0)
        assertEquals(Color.green(expected).toDouble(), Color.green(pixel).toDouble(), 14.0)
        assertEquals(Color.blue(expected).toDouble(), Color.blue(pixel).toDouble(), 14.0)
    }
    private fun assertAttach(button: ImageButton, enabled: Boolean) {
        draw(button).useBitmap { bmp ->
            val cx=bmp.width/2; val cy=bmp.height/2
            val scale=button.drawable.intrinsicWidth/40f
            val alpha=if(enabled)255 else 115
            assertEquals("circle excludes corner",0,Color.alpha(bmp.getPixel(1,1)))
            assertEquals("hollow ring has no tile/interior fill",0,Color.alpha(bmp.getPixel(cx+(10*scale).toInt(),cy+(10*scale).toInt())))
            approx(bmp.getPixel(cx,cy),0xffd5a4ff.toInt(),alpha)
            approx(bmp.getPixel(cx+(17*scale).toInt(),cy),0xffd5a4ff.toInt(),alpha)
        }
    }
    private fun assertSend(button: ImageButton, enabled: Boolean, stop: Boolean=false) {
        draw(button).useBitmap { bmp ->
            val cx=bmp.width/2; val cy=bmp.height/2
            val scale=button.drawable.intrinsicWidth/40f
            val alpha=if(enabled)255 else 115
            assertEquals("circle excludes corner",0,Color.alpha(bmp.getPixel(1,1)))
            approx(bmp.getPixel(cx-(12*scale).toInt(),cy),0xff8b3ac4.toInt(),alpha)
            approx(bmp.getPixel(cx,cy),0xffffffff.toInt(),alpha)
            approx(bmp.getPixel(cx+(4*scale).toInt(),cy+(4*scale).toInt()),
                if(stop)0xffffffff.toInt() else 0xff8b3ac4.toInt(),alpha)
            if(!stop) approx(bmp.getPixel(cx,cy-(6*scale).toInt()),0xffffffff.toInt(),alpha)
        }
    }

    private fun capture(view: View, name: String) {
        System.getProperty("omh.stage.output")?.let { directory ->
            Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888).useBitmap { bitmap ->
                view.draw(Canvas(bitmap))
                File(directory,name+".png").outputStream().use {
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))
                }
            }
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
            assertAttach(attach,true)
            assertSend(send,false)
            tap(send)
            assertTrue(commands.isEmpty())
            tap(attach)
            assertEquals(listOf("pickAttachment"), commands.map { it.name })
            tap(model)
            assertEquals("chooseModel", commands.last().name)
            composer.setText("draft retains existing semantics")
            assertTrue(send.isEnabled)
            assertSend(send,true)
            // Robolectric's main-loop idle can reapply the default host decor size.
            // Explicitly restore the requested phone/tablet viewport for the capture
            // and prove its dimensions rather than merely naming the PNG.
            root.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY))
            root.layout(0,0,width,height)
            assertEquals(width,root.width)
            assertEquals(height,root.height)
            assertAttach(attach,true)
            assertSend(send,true)
            capture(root,"chat-native-host-enabled-"+width)
            capture(attach,"attach-native-vector-"+width)
            capture(send,"send-native-vector-"+width)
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
            assertAttach(attach,false)
            assertSend(send,true,stop=true)
            capture(send,"stop-native-vector-"+width)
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
