package com.openmind.harness

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock
import java.io.File
import java.time.Duration
import kotlin.math.*

/** Actual Android Canvas/Skia output against an independent CSS geometric reference. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CanonicalStageHostCheck {
    private val base = intArrayOf(16,13,23)
    private fun draw(stage: PurpleStage, width: Int, height: Int): Bitmap =
        Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888).also {
            stage.setBounds(0,0,width,height)
            stage.draw(Canvas(it))
        }
    private fun field(stage: PurpleStage, name: String, value: Long) {
        stage.javaClass.getDeclaredField(name).apply { isAccessible = true }.setLong(stage,value)
    }
    private fun write(b: Bitmap, name: String) {
        System.getProperty("omh.stage.output")?.let {
            File(it,name+".png").outputStream().use { out -> assertTrue(b.compress(Bitmap.CompressFormat.PNG,100,out)) }
        }
    }
    private fun ease(x: Double): Double {
        var low=0.0
        var high=1.0
        repeat(32) {
            val t=(low+high)/2; val n=1-t
            val bx=3*n*n*t*.42+3*n*t*t*.58+t*t*t
            if(bx<x) low=t else high=t
        }
        val t=(low+high)/2
        return 3*(1-t)*t*t+t*t*t
    }
    private fun phase(ms: Long, leg: Long, lead: Long): Double {
        val cycle=(ms+lead)%(2*leg)
        return ease((if(cycle<=leg) cycle else 2*leg-cycle).toDouble()/leg)
    }
    private fun blend(c: DoubleArray, rgb: IntArray, alpha: Double) {
        for(i in 0..2) c[i]=rgb[i]*alpha+c[i]*(1-alpha)
    }
    private fun radius(x: Double,y: Double,cx: Double,cy: Double,rx: Double,ry: Double) =
        hypot((x-cx)/rx,(y-cy)/ry)
    private fun ring(d: Double, low: Double, peak: Double, end: Double): Double =
        when {
            d<low || d>end -> 0.0
            d<peak -> (d-low)/(peak-low)
            else -> (end-d)/(end-peak)
        }
    private fun layer(color: DoubleArray, x: Double,y: Double,w: Int,h: Int,before: Boolean, time: Long?) {
        val pw=w*1.24
        val ph=h*1.24
        val p=if(time==null) 0.0 else if(before) phase(time,11000,4000) else phase(time,15000,9000)
        val tx=if(time==null) 0.0 else if(before) -.04+.09*p else .04-.08*p
        val ty=if(time==null) 0.0 else if(before) -.04+.08*p else .03-.07*p
        val angle=if(time==null) 0.0 else Math.toRadians(if(before) -4+7*p else 2-6*p)
        val dx=x+.12*w-tx*pw-pw/2
        val dy=y+.12*h-ty*ph-ph/2
        val u=(cos(angle)*dx+sin(angle)*dy+pw/2)/pw
        val v=(-sin(angle)*dx+cos(angle)*dy+ph/2)/ph
        if(u !in 0.0..1.0 || v !in 0.0..1.0) return
        val cx=if(before) .15 else .92
        val cy=if(before) .75 else .26
        val d=radius(u,v,cx,cy,sqrt(2.0)*max(cx,1-cx),sqrt(2.0)*max(cy,1-cy))
        blend(color,if(before) intArrayOf(48,32,71) else intArrayOf(68,36,91),
            (1-d/(if(before) .58 else .54)).coerceIn(0.0,1.0)*153/255)
        val r=if(before) radius(u,v,.13,.66,.89,.32) else radius(u,v,.93,.25,.83,.36)
        blend(color,if(before) intArrayOf(126,66,196) else intArrayOf(170,97,223),
            (if(before) ring(r,.78,.79,.86)*41 else ring(r,.76,.77,.88)*53)/255)
    }
    private fun verify(width: Int,height: Int,inset: Int,time: Long?, name: String) {
        val stage=PurpleStage()
        stage.viewportLeft(inset)
        if(time!=null) { field(stage,"elapsed",time); field(stage,"start",SystemClock.uptimeMillis()) }
        val bmp=draw(stage,width,height)
        var worst=0
        var total=0L
        var count=0
        var dark=0; var illuminated=0
        try {
            for(y in 1 until height step 11) for(x in 1 until width step 13) {
                val c=DoubleArray(3){base[it].toDouble()}
                if(x>=inset) { layer(c,x+.5-inset,y+.5,width-inset,height,true,time); layer(c,x+.5-inset,y+.5,width-inset,height,false,time) }
                val actual=bmp.getPixel(x,y)
                assertEquals("opaque stage",255,Color.alpha(actual))
                val rgb=intArrayOf(Color.red(actual),Color.green(actual),Color.blue(actual))
                for(i in 0..2) { val error=abs(rgb[i]-c[i].roundToInt()); worst=max(worst,error); total+=error; count++ }
                if(rgb.contentEquals(base)) dark++
                if(rgb[2]>42) illuminated++
            }
            println("CANONICAL_STAGE $name samples=${count/3} max-channel-error=$worst mean-channel-error=${total.toDouble()/count} dark=$dark illuminated=$illuminated")
            assertTrue("expected shadow/highlight diversity",dark>0&&illuminated>0)
            assertTrue("CSS reference per-channel tolerance; worst=$worst",worst<=4)
            assertTrue("CSS reference mean tolerance",total.toDouble()/count<=1.0)
            write(bmp,name)
        } finally { bmp.recycle(); stage.motion(false) }
    }

    @Test fun canonicalStaticAndAnimatedPhoneAndTablet() {
        verify(473,808,0,null,"phone-reduced")
        verify(473,808,0,0,"phone-canonical-phase-0")
        verify(473,808,0,7200,"phone-canonical-phase-7200")
        verify(1280,800,240,null,"tablet-sidebar-reduced")
        verify(1280,800,240,0,"tablet-sidebar-phase-0")
        verify(1280,800,0,7200,"tablet-expanded-phase-7200")
    }

    private fun child(activity: Activity): View = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
    private fun layout(view: View, w: Int, h: Int) {
        view.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.EXACTLY))
        view.layout(0,0,w,h)
    }
    private fun capture(view: View, w: Int, h: Int, name: String) {
        layout(view,w,h)
        (view.background as? PurpleStage)?.motion(false)
        val bmp=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
        try { view.draw(Canvas(bmp)); write(bmp,name) } finally { bmp.recycle() }
    }
    private fun secure(activity: Activity) =
        assertTrue("secure window retained",activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE!=0)

    @Test fun actualChatLabMcpCodingAndSettingsRoots() {
        Robolectric.buildActivity(Activity::class.java).setup().use { ctl ->
            val a=ctl.get()
            Settings.Global.putFloat(a.contentResolver,Settings.Global.ANIMATOR_DURATION_SCALE,0f)
            val screen=NativeChatScreen(a) {_,_-> }
            a.setContentView(screen.view())
            screen.render(JSONObject().put("providers",JSONArray().put("Synthetic")).put("selected",0))
            for(w in intArrayOf(473,1280)) {
                layout(screen.view(),w,808)
                assertTrue(screen.view().background is PurpleStage)
                val inset=PurpleStage::class.java.getDeclaredField("stageInset").apply{isAccessible=true}.getInt(screen.view().background)
                assertEquals(if(w>=700*a.resources.displayMetrics.density) Math.round(240*a.resources.displayMetrics.density) else 0,inset)
                capture(screen.view(),w,808,"chat-actual-root-"+w)
            }
            val dialog=AlertDialog.Builder(a).setTitle("Synthetic settings").setMessage("No credentials or calls").setPositiveButton("Close",null).create()
            dialog.window!!.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            dialog.show()
            val content=dialog.window!!.findViewById<View>(android.R.id.content)
            val padding=listOf(content.paddingLeft,content.paddingTop,content.paddingRight,content.paddingBottom)
            val flags=dialog.window!!.attributes.flags
            dialog.withCanonicalStage()
            assertTrue(content.background is PurpleStage)
            assertEquals(flags,dialog.window!!.attributes.flags)
            assertEquals(padding,listOf(content.paddingLeft,content.paddingTop,content.paddingRight,content.paddingBottom))
            capture(content,440,250,"settings-actual-dialog-content")
            assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick())
            dialog.dismiss()
        }
        for(lab in listOf(true,false)) {
            val intent=Intent().putExtra(McpEvidenceActivity.EXTRA_LAB_ONLY,lab)
            Robolectric.buildActivity(McpEvidenceActivity::class.java,intent).setup().use { ctl ->
                assertTrue(child(ctl.get()).background is PurpleStage)
                secure(ctl.get())
                capture(child(ctl.get()),473,808,if(lab) "lab-actual-root" else "mcp-actual-root")
            }
        }
        Robolectric.buildActivity(LocalWorkspaceActivity::class.java).setup().use { ctl ->
            assertTrue(child(ctl.get()).background is PurpleStage)
            secure(ctl.get())
            capture(child(ctl.get()),473,808,"coding-actual-root")
        }
    }

    @Test fun nativeDrawableMotionPullAndReducedMotionRetention() {
        val live=PurpleStage()
        val control=PurpleStage()
        live.motion(true); control.motion(true)
        val w=540; val h=960
        draw(live,w,h).recycle()
        live.pullToward(.12f,.78f,true)
        ShadowSystemClock.advanceBy(Duration.ofMillis(100))
        val pulled=draw(live,w,h)
        val untouched=draw(control,w,h)
        var changed=0
        try {
            for(y in 0 until h step 8) for(x in 0 until w step 8) {
                if(pulled.getPixel(x,y)!=untouched.getPixel(x,y)) changed++
            }
            assertTrue("native pull moves existing layers",changed>100)
        } finally { pulled.recycle(); untouched.recycle() }
        live.releasePull()
        ShadowSystemClock.advanceBy(Duration.ofMillis(250))
        val released=draw(live,w,h); val idle=draw(control,w,h)
        try { assertTrue("released to same ambient path",released.sameAs(idle)) }
        finally { released.recycle();idle.recycle() }
        live.motion(false)
        assertFalse(live.acceptsPull)
        val a=draw(live,w,h)
        live.pullToward(.9f,.1f,true)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        val b=draw(live,w,h)
        try { assertTrue("reduced-motion render stable under touch",a.sameAs(b)) }
        finally { a.recycle();b.recycle();control.motion(false) }
    }
}
