package com.openmind.harness
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(manifest=Config.NONE,sdk=[34])
class LocalWorkspaceMountedTest {
    private inline fun <reified T:View> pick(v:View,noinline predicate:(T)->Boolean):T? {
        if(v is T && predicate(v))return v
        if(v is ViewGroup)for(i in 0 until v.childCount) {
            val result=pickClass(v.getChildAt(i),T::class.java,predicate)
            if(result!=null)return result
        }
        return null
    }
    private fun <T:View> pickClass(v:View,cl:Class<T>,predicate:(T)->Boolean):T?{
        if(cl.isInstance(v)){val t=cl.cast(v);if(predicate(t))return t}
        if(v is ViewGroup)for(i in 0 until v.childCount){val found=pickClass(v.getChildAt(i),cl,predicate);if(found!=null)return found}
        return null
    }
    private fun press(a:Activity,title:String){val button=pick<Button>(a.window.decorView){it.text.toString()==title};assertNotNull(title,button);assertTrue(button!!.performClick());Shadows.shadowOf(Looper.getMainLooper()).idle()}
    private fun dialog()=ShadowAlertDialog.getLatestAlertDialog()
    private fun accept(){assertTrue(dialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick());Shadows.shadowOf(Looper.getMainLooper()).idle()}
    private fun reject(){assertTrue(dialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick());Shadows.shadowOf(Looper.getMainLooper()).idle()}
    private fun enter(value:String){val d=dialog();val e=pick<EditText>(d.window!!.decorView){true}!!;e.setText(value);accept()}
    private fun blocked(f:()->Unit){try{f();fail("Expected controlled rejection")}catch(_:java.io.IOException){}}
    @Test fun isolatedStorageAndStaleReview(){
        val base=Files.createTempDirectory("omh-local-check-").toFile()
        try{
            val store=LocalProjectStore(File(base,"data"));val a=store.newProject("A");val b=store.newProject("B")
            val first=store.create(a.id,"src/main.kt","first").revision
            store.create(b.id,"src/main.kt","different")
            assertEquals(listOf("src/main.kt"),store.paths(a.id))
            assertEquals("different",store.open(b.id,"src/main.kt").text)
            val applied=store.apply(a.id,first,"second")
            assertEquals("second",store.open(a.id,first.path).text)
            blocked{store.apply(a.id,first,"must not overwrite")}
            assertEquals("second",store.open(a.id,first.path).text)
            for(path in listOf("../escape.kt","/outside.kt","nested/../../escape.kt","hidden/.env","secrets.json","src/unknown.bin"))
                blocked{store.create(a.id,path,"x")}
            blocked{store.create(a.id,"large.txt","x".repeat(65537))}
            blocked{LocalProjectStore.decode(byteArrayOf(0xc3.toByte(),0x28))}
            val outside=File(base,"outside.txt").apply{writeText("unchanged")}
            val link=File(base,"data/"+a.id+"/files/link.txt").toPath()
            Files.createSymbolicLink(link,outside.toPath())
            blocked{store.open(a.id,"link.txt")}
            assertEquals("unchanged",outside.readText());Files.delete(link)
            assertTrue(applied.historySaved);assertTrue(store.history(a.id).any{it.contains("Applied src/main.kt")})
            assertEquals("second",LocalProjectStore(File(base,"data")).open(a.id,first.path).text)
        }finally{base.deleteRecursively()}
    }
    @Test fun boundedChecksAndDiff(){
        val diff=LocalWorkspaceReview.diff("old\r\n","new\n")
        assertTrue(diff.contains("- old⟨CR⟩"));assertTrue(diff.contains("+ new"))
        assertEquals("abc",LocalWorkspaceReview.snippet("xabc!",1,4))
        blocked{LocalWorkspaceReview.snippet("short",0,6)}
        assertTrue(LocalWorkspaceReview.checks("a.json","{\"x\":2}"){false}!!.passed)
        assertFalse(LocalWorkspaceReview.checks("a.json","{\"x\":}"){false}!!.passed)
        assertNull(LocalWorkspaceReview.checks("a.json","{\"x\":2}"){true})
    }
    @Test fun mountedEditorReviewPasteUndoAndStage(){
        Robolectric.buildActivity(LocalWorkspaceActivity::class.java,Intent().putExtra(LocalWorkspaceActivity.EXTRA_DESTINATION,"Fixture provider").putExtra(LocalWorkspaceActivity.EXTRA_SHARE_ALLOWED,true)).setup().use{ctl->
            val activity=ctl.get()
            press(activity,"+ Project");enter("Source fixture")
            press(activity,"+ File");enter("src/demo.txt")
            val editor=activity.findViewById<View>(android.R.id.content).findViewWithTag<EditText>(LocalWorkspaceActivity.EDITOR)
            editor.setText("first")
            press(activity,"Review & apply");reject()
            val store=LocalProjectStore(File(activity.noBackupFilesDir,"local-workspaces-v1"));val p=store.projects().first{it.name=="Source fixture"}
            assertEquals("",store.open(p.id,"src/demo.txt").text)
            press(activity,"Review & apply");accept();assertEquals("first",store.open(p.id,"src/demo.txt").text)
            activity.getSystemService(ClipboardManager::class.java)!!.setPrimaryClip(ClipData.newPlainText("fixture","second"))
            press(activity,"Paste replacement");accept();assertEquals("second",editor.text.toString());assertEquals("first",store.open(p.id,"src/demo.txt").text)
            press(activity,"Review & apply");accept();assertEquals("second",store.open(p.id,"src/demo.txt").text)
            press(activity,"Undo last revision");accept();assertEquals("first",store.open(p.id,"src/demo.txt").text)
            editor.setSelection(1,4);press(activity,"Stage selected text in chat");accept()
            assertEquals("irs",Shadows.shadowOf(activity).resultIntent.getStringExtra(LocalWorkspaceActivity.EXTRA_SNIPPET))
        }
    }
    @Test fun nativeMenuAndDraftAreExplicit(){
        Robolectric.buildActivity(Activity::class.java).setup().use{ctl->
            val a=ctl.get();val calls=mutableListOf<String>()
            val ui=NativeChatScreen(a){kind,_->calls.add(kind)}
            a.setContentView(ui.view())
            ui.render(JSONObject().put("providers",JSONArray().put("Fixture")).put("selected",0).put("activeModel","fixture-model"))
            val root=ui.view();root.measure(View.MeasureSpec.makeMeasureSpec(1200,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(850,View.MeasureSpec.EXACTLY));root.layout(0,0,1200,850)
            val link=pick<Button>(root){it.text.toString()=="Local coding workspace"};assertNotNull(link);link!!.performClick();assertEquals(listOf("localWorkspace"),calls)
            val draft=root.findViewWithTag<EditText>(NativeChatScreen.TAG_COMPOSER)
            draft.setText("Existing draft");assertFalse(ui.stageWorkspaceSelection("source"));assertEquals("Existing draft",draft.text.toString())
            draft.setText("");assertTrue(ui.stageWorkspaceSelection("selected fixture"));assertEquals("selected fixture",draft.text.toString())
            assertTrue(ui.hasWorkspaceSourceDraft());assertEquals(listOf("localWorkspace"),calls)
        }
    }

    @Test fun mainActivityHandoffRejectsChangedAccountAndRequiresSendReview() {
        Robolectric.buildActivity(MainActivity::class.java).setup().use { ctl ->
            val a=ctl.get()
            val provider=PersonalProviders.all.first()
            a.prefs.edit().putString(provider.prefix+"url",provider.configuredBase("https://fixture.invalid/v1"))
                .putString(provider.prefix+"model","fixture-model").putString(provider.prefix+"key","synthetic-sealed-marker").commit()
            a.handleNativeCommand("state",JSONObject())
            val shadow=Shadows.shadowOf(a)
            a.handleNativeCommand("localWorkspace",JSONObject())
            val first=shadow.nextStartedActivityForResult
            assertEquals(LocalWorkspaceActivity::class.java.name,first.intent.component!!.className)
            assertTrue(first.intent.getBooleanExtra(LocalWorkspaceActivity.EXTRA_SHARE_ALLOWED,false))
            assertTrue(first.intent.getStringExtra(LocalWorkspaceActivity.EXTRA_DESTINATION)!!.contains("https://"))
            a.prefs.edit().putString(provider.prefix+"key","different-synthetic-marker").commit()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            shadow.receiveResult(first.intent,Activity.RESULT_OK,Intent().putExtra(LocalWorkspaceActivity.EXTRA_SNIPPET,"stale source"))
            val draft=a.findViewById<View>(android.R.id.content).findViewWithTag<EditText>(NativeChatScreen.TAG_COMPOSER)
            assertEquals("",draft.text.toString())
            a.handleNativeCommand("localWorkspace",JSONObject())
            val second=shadow.nextStartedActivityForResult
            shadow.receiveResult(second.intent,Activity.RESULT_OK,Intent().putExtra(LocalWorkspaceActivity.EXTRA_SNIPPET," selected source "))
            assertEquals(" selected source ",draft.text.toString())
            assertFalse(a.busy);assertEquals(0,a.history.length())
            a.submit(draft.text.toString())
            assertEquals("Send selected workspace source?",dialog().findViewById<android.widget.TextView>(a.resources.getIdentifier("alertTitle","id","android"))?.text?.toString())
            reject()
            assertFalse(a.busy);assertEquals(0,a.history.length());assertEquals(" selected source ",draft.text.toString())
        }
    }

    @Test fun workspaceSourceAndDerivedOutputNeverPersist() {
        Robolectric.buildActivity(MainActivity::class.java).setup().use { ctl ->
            val a=ctl.get()
            a.prefs.edit().remove("history").remove("nativeChatThreads").commit()
            val restore=MainActivity::class.java.getDeclaredMethod("restoreChats").apply { isAccessible=true }
            restore.invoke(a)
            a.history.put(JSONObject().put("role","user").put("content","ordinary fixture"))
            a.history.put(JSONObject().put("role","user").put("content","synthetic private source").put("workspaceLocalOnly",true))
            a.history.put(JSONObject().put("role","assistant").put("content","synthetic derived reply").put("workspaceLocalOnly",true))
            a.history.put(JSONObject().put("role","assistant").put("content","synthetic partial").put("workspaceLocalOnly",true).put("incomplete",true))
            MainActivity::class.java.getDeclaredMethod("saveChats").apply { isAccessible=true }.invoke(a)
            for (key in listOf("history","nativeChatThreads")) {
                val persisted=a.prefs.getString(key,"").orEmpty()
                assertTrue(persisted.contains("ordinary fixture"))
                for (privateText in listOf("synthetic private source","synthetic derived reply","synthetic partial")) assertFalse(persisted.contains(privateText))
            }
            assertEquals(4,a.history.length())
        }
    }

    @Test fun completedCheckStatusInvalidatesAfterEditingAndSwitchingFile() {
        Robolectric.buildActivity(LocalWorkspaceActivity::class.java).setup().use { ctl ->
            val a=ctl.get()
            press(a,"+ Project");enter("Receipt fixture")
            press(a,"+ File");enter("a.json")
            val editor=a.findViewById<View>(android.R.id.content).findViewWithTag<EditText>(LocalWorkspaceActivity.EDITOR)
            val status=a.findViewById<View>(android.R.id.content).findViewWithTag<android.widget.TextView>(LocalWorkspaceActivity.STATUS)
            val valid="{\"value\":1}"
            editor.setText(valid);press(a,"Review & apply");accept()
            press(a,"+ File");enter("b.txt")
            press(a,"a.json")
            fun awaitPass() {
                val deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(6)
                do {
                    Shadows.shadowOf(Looper.getMainLooper()).idle()
                    if(status.text.toString().startsWith("Pass · Static check · a.json")) return
                    Thread.sleep(20)
                } while(System.nanoTime()<deadline)
                fail("Expected current receipt: "+status.text.toString())
            }
            press(a,"Run static checks");awaitPass()
            val hash=LocalProjectStore.receiptHash(valid)
            assertTrue(status.text.toString().contains("SHA-256 prefix "+hash))
            editor.setText("{\"value\":}")
            assertTrue(status.text.toString().contains("Current draft is unchecked"))
            assertFalse(status.text.toString().startsWith("Pass"))
            val store=LocalProjectStore(File(a.noBackupFilesDir,"local-workspaces-v1"))
            val p=store.projects().first{it.name=="Receipt fixture"}
            assertTrue(store.history(p.id).any{it.contains("Pass · Checks · a.json · SHA-256 prefix "+hash)})
            press(a,"Reset draft");accept()
            assertEquals(valid,editor.text.toString())
            press(a,"Run static checks");awaitPass()
            press(a,"b.txt")
            assertTrue(status.text.toString().contains("Current draft is unchecked"))
            assertFalse(status.text.toString().startsWith("Pass"))
            assertTrue(store.history(p.id).count{it.contains("Pass · Checks · a.json · SHA-256 prefix "+hash)}>=2)
        }
    }
}
