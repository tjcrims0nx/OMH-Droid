package com.openmind.harness

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.graphics.Typeface
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.text.InputFilter
import android.text.InputType
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.*
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/** Private local text editor, reviewed edits, selected-text chat handoff only. */
class LocalWorkspaceActivity:Activity(){
    companion object {
        const val EXTRA_SNIPPET="com.openmind.harness.LOCAL_WORKSPACE_SNIPPET"
        const val EXTRA_DESTINATION="com.openmind.harness.LOCAL_WORKSPACE_DESTINATION"
        const val EXTRA_SHARE_ALLOWED="com.openmind.harness.LOCAL_WORKSPACE_SHARE_ALLOWED"
        private const val PICK_FILE=9851
        const val EDITOR="omh.local.editor"
        const val REVIEW="omh.local.review"
        const val STATUS="omh.local.status"
    }
    private lateinit var store:LocalProjectStore
    private var project:LocalProjectStore.Project?=null
    private var opened:LocalProjectStore.Revision?=null
    private data class Undo(val project:String,val before:LocalProjectStore.Revision,val afterHash:String)
    private var undo:Undo?=null
    private lateinit var editor:EditText
    private lateinit var title:TextView
    private lateinit var file:TextView
    private lateinit var status:TextView
    private lateinit var root:LinearLayout
    private lateinit var header:LinearLayout
    private lateinit var workspaceTitle:TextView
    private lateinit var editControls:LinearLayout
    private lateinit var primaryActions:Array<View>
    private lateinit var secondaryActions:Array<View>
    private var singleControlRow:Boolean?=null
    private lateinit var body:LinearLayout
    private lateinit var tree:LinearLayout
    private var imeVisible=false
    private lateinit var scroller:ScrollView
    private lateinit var pane:LinearLayout
    private var checking:AtomicBoolean?=null
    private var currentCheckShown=false
    private var importing=false
    private var closed=false
    private val ink=0xfff3eff8.toInt()
    private val accent=0xffd5a4ff.toInt()
    override fun onCreate(state:Bundle?){
        super.onCreate(state);window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        try{store=LocalProjectStore(File(noBackupFilesDir,"local-workspaces-v1"))}catch(_:Exception){finish();return}
        build();safe{project=store.projects().firstOrNull();refresh()}
    }
    private fun dp(n:Int)=(resources.displayMetrics.density*n).toInt()
    private fun column()=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
    private fun label(s:String)=TextView(this).apply{text=s;textSize=15f;setTextColor(ink);setPadding(dp(8),dp(4),dp(8),dp(4))}
    private fun action(s:String,f:()->Unit)=Button(this).apply{text=s;isAllCaps=false;setTextColor(accent);setOnClickListener{safe(f)}}
    private fun row(vararg views:View)=HorizontalScrollView(this).apply{
        addView(LinearLayout(this@LocalWorkspaceActivity).apply{orientation=LinearLayout.HORIZONTAL;views.forEach{addView(it,LinearLayout.LayoutParams(-2,-2))}})
    }
    private fun build(){
        root=column().apply{setBackgroundColor(0xff100d17.toInt());setPadding(dp(8),dp(8),dp(8),dp(8))}
        header=column();workspaceTitle=label("Local coding workspace");header.addView(workspaceTitle);title=label("Projects");header.addView(title)
        header.addView(row(action("Projects"){projects()},action("+ Project"){newProject()},action("+ File"){newFile("")},action("Import local text"){pickFile()},action("History"){history()},action("Close"){leave{finish()}}))
        root.addView(header)
        body=LinearLayout(this);tree=column();scroller=ScrollView(this).apply{addView(tree)};pane=column()
        file=label("Choose a file");pane.addView(file)
        editor=EditText(this).apply{
            tag=EDITOR;contentDescription="Source editor";hint="Source text";inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setTextColor(ink);typeface=Typeface.MONOSPACE;gravity=Gravity.TOP or Gravity.START;setBackgroundColor(0xff191421.toInt())
            filters=arrayOf(InputFilter.LengthFilter(LocalProjectStore.MAX_BYTES));isSaveEnabled=false
            importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO
            imeOptions=EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        }
        pane.addView(editor,LinearLayout.LayoutParams(-1,0,1f))
        editControls=column()
        primaryActions=arrayOf(action("Review & apply"){review(editor.text.toString())}.apply{tag=REVIEW},action("Reset draft"){leave{setOpened(opened)}},action("Undo last revision"){undo()},action("Paste replacement"){paste()})
        secondaryActions=arrayOf(action("Run static checks"){check()},action("Cancel check"){checking?.let{it.set(true);notice("Cancelling…")}},action("Stage selected text in chat"){stage()})
        pane.addView(editControls)
        root.addView(body,LinearLayout.LayoutParams(-1,0,1f))
        status=label("On-device files only. No shell or program execution.").apply{tag=STATUS;accessibilityLiveRegion=View.ACCESSIBILITY_LIVE_REGION_POLITE};root.addView(status)
        editor.addTextChangedListener(object:TextWatcher{
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){invalidateCurrentCheck()}
            override fun afterTextChanged(s:Editable?){}
        })
        setContentView(root);arrange()
        editor.setOnFocusChangeListener{_,_->updateEditingSpace()}
        // The Activity already uses adjustResize. Do not add duplicate IME insets,
        // nor detach the focused editor while Android resizes the window.
        if(android.os.Build.VERSION.SDK_INT>=30){
            root.setOnApplyWindowInsetsListener{view,insets->
                imeVisible=insets.isVisible(android.view.WindowInsets.Type.ime())
                updateEditingSpace()
                view.onApplyWindowInsets(insets)
            }
            root.requestApplyInsets()
        }else{
            // API 26–29 expose the visible display frame rather than typed IME insets.
            root.viewTreeObserver.addOnGlobalLayoutListener{
                val visible=android.graphics.Rect();root.getWindowVisibleDisplayFrame(visible)
                imeVisible=visible.height()+dp(128)<dp(resources.configuration.screenHeightDp)
                updateEditingSpace()
            }
        }
        root.addOnLayoutChangeListener{_,_,_,_,_,_,_,_,_->updateEditingSpace()}
    }
    private fun arrange(){
        val cfg=resources.configuration
        // A short phone in landscape needs horizontal file navigation as well.
        val sideBySide=cfg.screenWidthDp>=720 ||
            (cfg.orientation==Configuration.ORIENTATION_LANDSCAPE && cfg.screenWidthDp>=480)
        body.orientation=if(sideBySide)LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        val treeParams=if(sideBySide)LinearLayout.LayoutParams(dp(minOf(240,cfg.screenWidthDp/3)),-1)else LinearLayout.LayoutParams(-1,dp(138))
        val paneParams=if(sideBySide)LinearLayout.LayoutParams(0,-1,1f)else LinearLayout.LayoutParams(-1,0,1f)
        if(scroller.parent==null)body.addView(scroller,treeParams)else scroller.layoutParams=treeParams
        if(pane.parent==null)body.addView(pane,paneParams)else pane.layoutParams=paneParams
        val shortLandscape=cfg.orientation==Configuration.ORIENTATION_LANDSCAPE &&
            cfg.screenWidthDp<720 && cfg.screenHeightDp<440
        workspaceTitle.visibility=if(shortLandscape)View.GONE else View.VISIBLE
        arrangeEditorActions(shortLandscape)
        updateEditingSpace()
    }
    private fun arrangeEditorActions(single:Boolean){
        if(singleControlRow==single)return
        // Keep every action available; compact landscape needs one scrollable
        // bar instead of two stacked bars. The focused editor never moves.
        (primaryActions+secondaryActions).forEach{(it.parent as? ViewGroup)?.removeView(it)}
        editControls.removeAllViews()
        if(single)editControls.addView(row(*(primaryActions+secondaryActions)))else{
            editControls.addView(row(*primaryActions));editControls.addView(row(*secondaryActions))
        }
        singleControlRow=single
    }
    private fun updateEditingSpace(){
        val compactIme=imeVisible && editor.hasFocus() && resources.configuration.screenWidthDp<720
        // A 360x640dp phone with the real keyboard open cannot fit the fixed
        // project tree, headers and all editor chrome. Keep the draft/file and
        // status mounted, and restore the navigation automatically on IME hide.
        header.visibility=if(compactIme)View.GONE else View.VISIBLE
        scroller.visibility=if(compactIme)View.GONE else View.VISIBLE
        editControls.visibility=if(compactIme && root.height in 1..dp(240))View.GONE else View.VISIBLE
    }
    override fun onConfigurationChanged(c:Configuration){super.onConfigurationChanged(c);arrange()}
    private fun notice(s:String){currentCheckShown=false;status.text=s}
    private fun invalidateCurrentCheck(){
        if(currentCheckShown)notice("Current draft is unchecked since it changed. Prior receipt remains in History.")
    }
    private fun safe(f:()->Unit){try{if(!closed)f()}catch(_:Exception){notice("Operation blocked. Check the selected text, path or storage limit.")}}
    private fun setOpened(r:LocalProjectStore.Revision?){invalidateCurrentCheck();opened=r;file.text=r?.path?:"Choose a file";editor.isEnabled=r!=null;editor.setText(r?.text.orEmpty())}
    private fun refresh(){
        title.text=project?.name?:"Create a project";tree.removeAllViews()
        project?.let{p->store.paths(p.id).forEach{path->tree.addView(action(path){leave{setOpened(store.open(p.id,path))}}.apply{gravity=Gravity.START or Gravity.CENTER_VERTICAL})}}
        if(tree.childCount==0)tree.addView(label("No source files"));setOpened(opened)
    }
    private fun dirty()=opened?.let{editor.text.toString()!=it.text}==true
    private fun leave(f:()->Unit){
        if(importing||checking!=null){notice("Finish import or cancel check first.");return}
        if(!dirty())safe(f)else AlertDialog.Builder(this).setTitle("Discard unsaved draft?").setMessage("Only reviewed and applied edits are stored.")
            .setNegativeButton("Keep editing",null).setPositiveButton("Discard"){_,_->safe(f)}.show()
    }
    override fun onBackPressed(){leave{finish()}}
    private fun input(title:String,hint:String,initial:String="",verb:String,apply:(String)->Unit){
        val value=EditText(this).apply{this.hint=hint;setText(initial);isSingleLine=true;isSaveEnabled=false;importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO}
        AlertDialog.Builder(this).setTitle(title).setView(value).setNegativeButton("Cancel",null).setPositiveButton(verb){_,_->safe{apply(value.text.toString().trim())}}.show()
    }
    private fun projects()=leave{
        val all=store.projects();if(all.isEmpty()){newProject();return@leave}
        AlertDialog.Builder(this).setTitle("Choose local project").setItems(all.map{it.name}.toTypedArray()){_,i->safe{project=all[i];opened=null;undo=null;refresh()}}.setNegativeButton("Cancel",null).show()
    }
    private fun newProject()=leave{input("New local project","Project name",verb="Create"){name->project=store.newProject(name);opened=null;undo=null;refresh()}}
    private fun newFile(content:String,name:String="")=leave{
        val p=project?:run{notice("Create a project first.");return@leave}
        input(if(name.isBlank())"New source file"else"Import local source copy","Relative path, e.g. src/main.kt",name,"Create copy"){path->
            val saved=store.create(p.id,path,content);opened=saved.revision;undo=null;refresh()
            notice(if(saved.historySaved)"Local source created."else"Source created; history update failed.")
        }
    }
    private fun preview(s:String)=ScrollView(this).apply{setBackgroundColor(0xff191421.toInt());addView(label(s).apply{typeface=Typeface.MONOSPACE})}
    private fun review(proposal:String,reverting:Boolean=false){
        if(checking!=null||importing)return
        val p=project?:return;val prior=opened?:return
        if(prior.text==proposal){notice("No change to apply.");return}
        AlertDialog.Builder(this).setTitle(if(reverting)"Review undo"else"Review before applying").setView(preview(LocalWorkspaceReview.diff(prior.text,proposal)))
            .setNegativeButton("Reject",null).setPositiveButton("Apply"){_,_->safe{
                if(project?.id!=p.id||opened!=prior)return@safe
                val saved=store.apply(p.id,prior,proposal)
                undo=if(reverting)null else Undo(p.id,prior,saved.revision.hash);setOpened(saved.revision)
                notice(if(saved.historySaved)"Revision applied locally."else"Applied; history update failed.")
            }}.show()
    }
    private fun undo(){
        val previous=undo?:run{notice("No session revision to undo.");return}
        if(dirty()||previous.project!=project?.id||previous.before.path!=opened?.path||previous.afterHash!=opened?.hash){notice("Open the unchanged applied file.");return}
        review(previous.before.text,true)
    }
    private fun paste(){
        if(opened==null||checking!=null||importing)return
        val clip=getSystemService(ClipboardManager::class.java)?.primaryClip
        if(clip==null||clip.itemCount!=1||!clip.description.hasMimeType("text/plain")){notice("Copy plain replacement text first.");return}
        val item=clip.getItemAt(0);val value=item.text?.toString()
        if(item.uri!=null||item.intent!=null||value==null){notice("Only plain text can be staged.");return}
        LocalProjectStore.encode(value)
        AlertDialog.Builder(this).setTitle("Replace the draft?").setMessage("Review & apply to save. No file is changed yet.").setNegativeButton("Cancel",null)
            .setPositiveButton("Stage draft"){_,_->editor.setText(value)}.show()
    }
    private fun history(){
        val p=project?:return
        AlertDialog.Builder(this).setTitle("Local revision and task history").setView(preview(store.history(p.id).asReversed().joinToString("\n").ifBlank{"No revisions or checks."})).setPositiveButton("Close",null).show()
    }
    private fun check(){
        if(checking!=null||importing)return
        val p=project?:return;val path=opened?.path?:return;val draft=editor.text.toString()
        val token=AtomicBoolean(false);checking=token;notice("Checking selected draft…")
        Thread({
            val result=LocalWorkspaceReview.checks(path,draft){token.get()}
            runOnUiThread{
                if(closed||checking!==token)return@runOnUiThread
                checking=null;val cancelled=token.get()||result==null
                val outcome=if(cancelled)"Cancelled"else if(result!!.passed)"Pass"else"Fail"
                val saved=try{store.recordCheck(p.id,path,outcome,draft)}catch(_:Exception){false}
                val receipt="$outcome · Static check · $path · SHA-256 prefix "+LocalProjectStore.receiptHash(draft)
                val detail=receipt+"\n"+(if(cancelled)"Check cancelled."else result!!.details)+(if(saved)""else" History update failed.")
                val current=project?.id==p.id&&opened?.path==path&&editor.text.toString()==draft
                if(!current)notice("Previous draft: "+detail+"\nCurrent draft is unchecked.")
                else {
                    notice(detail)
                    currentCheckShown=!cancelled
                }
            }
        },"omh-local-check").start()
    }
    private fun stage(){
        val r=opened?:return
        if(!intent.getBooleanExtra(EXTRA_SHARE_ALLOWED,false)){notice("Configure a personal HTTPS model in chat before sharing source.");return}
        if(dirty()||checking!=null||importing){notice("Apply or discard your draft before staging source.");return}
        val snippet=LocalWorkspaceReview.snippet(r.text,minOf(editor.selectionStart,editor.selectionEnd),maxOf(editor.selectionStart,editor.selectionEnd))
        AlertDialog.Builder(this).setTitle("Stage selected text in chat?").setView(preview("Review for private information. Proposed chat recipient: "+intent.getStringExtra(EXTRA_DESTINATION).orEmpty()+"\nOnly this text enters a draft. Sending requires a separate confirmation.\n\n"+snippet))
            .setNegativeButton("Cancel",null).setPositiveButton("Stage selection"){_,_->setResult(RESULT_OK,Intent().putExtra(EXTRA_SNIPPET,snippet));finish()}.show()
    }
    private fun pickFile()=leave{
        if(project==null){notice("Create a project first.");return@leave}
        val i=Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_LOCAL_ONLY,true).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        importing=true;try{startActivityForResult(i,PICK_FILE)}catch(_:Exception){importing=false;notice("Local file picker unavailable.")}
    }
    @Deprecated("Existing platform document picker")
    override fun onActivityResult(code:Int,result:Int,data:Intent?){
        super.onActivityResult(code,result,data)
        if(code!=PICK_FILE||!importing)return
        if(result!=RESULT_OK){importing=false;return}
        val uri=data?.data;val id=project?.id
        if(uri==null||id==null||uri.scheme!="content"||uri.authority !in setOf("com.android.externalstorage.documents","com.android.providers.downloads.documents")){importing=false;notice("Choose a local Android Files document, not a cloud provider.");return}
        val provider=packageManager.resolveContentProvider(uri.authority!!,0)
        if(provider==null||(provider.applicationInfo.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP))==0||!DocumentsContract.isDocumentUri(this,uri)){importing=false;notice("Unverified local document provider.");return}
        Thread({
            try{
                val name=contentResolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use{c->if(c.moveToFirst())c.getString(0)else null}?:throw IOException()
                LocalProjectStore.segments(name)
                val source=contentResolver.openInputStream(uri)?.use{LocalProjectStore.importText(it)}?:throw IOException()
                runOnUiThread{importing=false;if(!closed&&project?.id==id)newFile(source,name)}
            }catch(_:Exception){runOnUiThread{importing=false;if(!closed)notice("Cannot import that bounded local UTF-8 document.")}}
        },"omh-local-import").start()
    }
    override fun onDestroy(){closed=true;checking?.set(true);super.onDestroy()}
}
