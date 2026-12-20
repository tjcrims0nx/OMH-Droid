package com.openmind.harness;
import android.app.*; import android.os.*; import android.content.*; import android.graphics.Color; import android.view.*; import android.widget.*; import android.security.keystore.*; import android.text.InputType; import android.util.Base64; import javax.crypto.*; import javax.crypto.spec.GCMParameterSpec; import java.security.KeyStore; import java.net.*; import java.io.*; import java.nio.charset.StandardCharsets; import org.json.*;
public class MainActivity extends Activity {
 final int purple=0xffb77aff, bg=0xff100d16; SharedPreferences prefs; int selectedProvider; boolean busy; JSONArray history=new JSONArray(); volatile boolean closed; final String[] names={"OpenAI-compatible", "Anthropic"};
 NativeChatScreen screen;
 NativeChatTransport request, pairing;
 JSONArray runtimeProviders = new JSONArray();
 String phase = "idle", partial = "";
 int generation, pickerGeneration=-1, attachmentGeneration;
 boolean readingAttachment, restored;
 StringBuilder currentDeltas;
 final java.util.List<ChatAttachment> attachments = new java.util.ArrayList<>();
 private JSONArray chats = new JSONArray();
 private int currentChat;
 private String status = "";

 int dp(int x){return (int)(x*getResources().getDisplayMetrics().density);}
 TextView text(String s,int size){TextView t=new TextView(this);t.setText(s);t.setTextSize(size);t.setTextColor(Color.WHITE);return t;}
 Button button(String s){Button b=new Button(this);b.setText(s);b.setTextColor(purple);return b;}
 String prefix(){return selectedProvider==1?"anthropic":"openai";}
 public void onCreate(Bundle b) {
  super.onCreate(b);
  prefs = getSharedPreferences("omh", 0);
  showOpenUi();
 }
 private void restoreWorkspace() {
  selectedProvider = Math.max(0, Math.min(names.length - 1, prefs.getInt("selected", 0)));
  restoreChats();
  try {
   runtimeProviders = new JSONArray(prefs.getString("pairedCatalog","[]"));
   String saved=prefs.getString("selectedRuntimeId", "");
   for(int i=0;i<runtimeProviders.length();i++) if(saved.equals(runtimeProviders.getJSONObject(i).getString("id")))selectedProvider=i+names.length;
  } catch(JSONException invalid){runtimeProviders=new JSONArray();}
 }
 void selectProvider(int index) {
  if (busy || index < 0 || index >= names.length+runtimeProviders.length()) return;
  if(index!=selectedProvider)clearAttachments();
  selectedProvider = index;
  prefs.edit().putInt("selected", index<names.length?index:0)
    .putString("selectedRuntimeId",isRuntime()?runtimeProvider().optString("id"):"").apply();
  publish(false);
 }
 private void showOpenUi() {
  android.widget.FrameLayout host = new android.widget.FrameLayout(this);
  host.setBackgroundColor(0xff100d17);
  host.setOnApplyWindowInsetsListener((view, insets) -> {
   if (Build.VERSION.SDK_INT >= 30) {
    android.graphics.Insets padding = insets.getInsets(
        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
    view.setPadding(padding.left, padding.top, padding.right, padding.bottom);
   }
   return insets;
  });
  try {
   screen = new NativeChatScreen(this,this::handleNativeCommand);
   host.addView(screen.view(), new android.widget.FrameLayout.LayoutParams(-1, -1));
   setContentView(host);
   host.requestApplyInsets();
   final NativeChatScreen opening=screen;
   if(restored){publish(false);return;}
   // Render the terminal view, then read real saved state; do not simulate boot progress.
   host.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener(){
    public boolean onPreDraw(){
     if(host.getViewTreeObserver().isAlive())host.getViewTreeObserver().removeOnPreDrawListener(this);
     host.post(()->{if(!closed&&screen==opening){restoreWorkspace();restored=true;publish(false);}});
     return true;
    }
   });
  } catch (RuntimeException unavailable) {
   showOpenUiFailure();
  }
 }

 void showOpenUiFailure() {
  if (closed) return;
  screen = null;
  LinearLayout error = new LinearLayout(this);
  error.setOrientation(LinearLayout.VERTICAL);
  error.setGravity(Gravity.CENTER);
  error.setPadding(dp(24), dp(24), dp(24), dp(24));
  error.setBackgroundColor(bg);
  error.addView(text("OpenUI unavailable. Your saved chats are unchanged.", 18));
  Button retry = button("Retry OpenUI");
  retry.setOnClickListener(v -> showOpenUi());
  error.addView(retry);
  setContentView(error);
 }

 private void showSettings() {
  new AlertDialog.Builder(this).setTitle("Settings")
      .setItems(new String[]{"Provider settings", "MCP evidence", "Open paired workspace", "Pair native chat runtime", "Runtime discovery"}, (dialog, item) -> {
       if (item == 0) {if(isRuntime())pairRuntime();else configure();}
       else if (item == 1) startActivity(new Intent(this, McpEvidenceActivity.class));
       else if (item == 2) openLiveDashboard();
       else if(item==3)pairRuntime();else checkRuntime();
      }).show();
 }

 private void restoreChats() {
  try { chats = new JSONArray(prefs.getString("nativeChatThreads", "[]")); }
  catch (JSONException ignored) { chats = new JSONArray(); }
  currentChat = Math.max(0, Math.min(prefs.getInt("nativeActiveChat", 0), chats.length() - 1));
  history = chats.optJSONArray(currentChat);
  if (history == null) {
   try { history = new JSONArray(prefs.getString("history", "[]")); }
   catch (JSONException ignored) { history = new JSONArray(); }
   chats = new JSONArray().put(history);
   currentChat = 0;
  }
 }

 private void saveChats() {
  prefs.edit().putString("history", history.toString()).putString("nativeChatThreads", chats.toString())
      .putInt("nativeActiveChat", currentChat).apply();
 }

 private void selectChat(int index) {
  JSONArray target = chats.optJSONArray(index);
  if (busy || target == null || index == currentChat) return;
  currentChat = index;
  history = target;
  status = ""; partial=""; phase="idle"; clearAttachments();
  saveChats();
  publish(true);
 }

 private void newChat() {
  if (busy) return;
  if (history.length() > 0) {
   history = new JSONArray();
   currentChat = chats.length();
   chats.put(history);
   saveChats();
   }
  status = ""; partial=""; phase="idle"; clearAttachments();
  publish(true);
 }

 private boolean isRuntime(){return selectedProvider>=names.length&&selectedProvider-names.length<runtimeProviders.length();}
 private JSONObject runtimeProvider(){return runtimeProviders.optJSONObject(selectedProvider-names.length);}
 void handleNativeCommand(String type, JSONObject payload){
  if(closed||type==null)return;
  int index=payload==null?-1:payload.optInt("index",-1);
  switch(type){
   case "state":publish(false);break;
   case "settings":showSettings();break;
   case "runtime":checkRuntime();break;
   case "pair":pairRuntime();break;
   case "newChat":newChat();break;
   case "chat":selectChat(index);break;
   case "provider":selectProvider(index);break;
   case "send":if(payload!=null)submit(payload.optString("text",""));break;
   case "stop":cancelRequest();break;
   case "pickAttachment":pickAttachment();break;
   case "removeAttachment":if(!busy&&index>=0&&index<attachments.size()){attachments.remove(index);publish(false);}break;
   default:break;
  }
 }
 private void publish(boolean clearDraft) {
  if (screen == null) return;
  try {
   JSONArray titles = new JSONArray();
   for (int i = 0; i < chats.length(); i++) {
    JSONArray thread = chats.optJSONArray(i);
    JSONObject first = thread == null ? null : thread.optJSONObject(0);
    String title = first == null ? "" : first.optString("content", "").trim();
    titles.put(title.length() > 54 ? title.substring(0, 54) + "…" : title);
   }
   JSONArray providerNames = new JSONArray(java.util.Arrays.asList(names));
   for(int i=0;i<runtimeProviders.length();i++)providerNames.put("Harness · "+runtimeProviders.getJSONObject(i).getString("label"));
   JSONArray files=new JSONArray(); for(ChatAttachment f:attachments)files.put(f.name);
   screen.render(new JSONObject()
       .put("providers",providerNames).put("attachments",files).put("attachmentsAllowed",isRuntime()&&!readingAttachment&&!busy)
       .put("partial",partial).put("phase",phase)
       .put("selected", Math.max(0, selectedProvider))
       .put("messages", history).put("chats", titles).put("activeChat", currentChat)
       .put("busy", busy).put("status", status).put("clearDraft", clearDraft));
  } catch (JSONException ignored) { /* Outbound values are local primitives. */ }
 }

 void openLiveDashboard() {
  LinearLayout form=new LinearLayout(this);
  form.setPadding(dp(20),0,dp(20),0);
  EditText address=field(form,"Dashboard URL",prefs.getString("liveDashboardUrl",""));
  address.setSingleLine(true);
  address.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);
  AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Connect to live dashboard").setView(form)
      .setNegativeButton("Cancel",null).setPositiveButton("Open",null).create();
  dialog.setOnShowListener(ignored->dialog.getButton(-1).setOnClickListener(v->{
   try {
    URI url=LiveDashboardActivity.address(address.getText().toString());
    prefs.edit().putString("liveDashboardUrl",url.toASCIIString()).apply();
    dialog.dismiss();
    startActivity(new Intent(this,LiveDashboardActivity.class).putExtra("address",url.toASCIIString()));
   } catch (IllegalArgumentException e) { address.setError("Enter a local loopback or HTTPS dashboard URL."); }
  }));
  dialog.show();
 }
 void checkRuntime() {
  LinearLayout form=new LinearLayout(this);
  form.setOrientation(LinearLayout.VERTICAL);
  form.setPadding(dp(20),0,dp(20),0);
  EditText address=field(form,"HTTPS runtime address","");
  EditText credential=field(form,"Discovery token","");
  credential.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
  credential.setSaveEnabled(false);
  TextView result=text("",14);
  form.addView(result);
  AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Runtime discovery").setView(form)
      .setNegativeButton("Close",null).setPositiveButton("Check",null).create();
  dialog.setOnShowListener(ignored->dialog.getButton(-1).setOnClickListener(view->{
   final String base=address.getText().toString(), token=credential.getText().toString();
   dialog.getButton(-1).setEnabled(false);
   result.setText("Checking runtime…");
   new Thread(()->{
    String message;
    try {message=RuntimeDiscovery.check(base,token);}
    catch(Exception e){message="Discovery check failed. Verify the address, discovery token and runtime availability.";}
    final String outcome=message;
    runOnUiThread(()->{
     if(closed || !dialog.isShowing())return;
     result.setText(outcome);
     dialog.getButton(-1).setEnabled(true);
    });
   }).start();
  }));
  dialog.show();
 }
 javax.crypto.SecretKey key() throws Exception{KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);if(!ks.containsAlias("omh-key")){KeyGenerator kg=KeyGenerator.getInstance("AES","AndroidKeyStore");kg.init(new KeyGenParameterSpec.Builder("omh-key",KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());kg.generateKey();}return (javax.crypto.SecretKey)ks.getKey("omh-key",null);}
 String encrypt(String s)throws Exception{Cipher c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.ENCRYPT_MODE,key());return Base64.encodeToString(c.getIV(),2)+":"+Base64.encodeToString(c.doFinal(s.getBytes(StandardCharsets.UTF_8)),2);}
 String decrypt(String s)throws Exception{if(s.isEmpty())return "";String[] a=s.split(":",2);Cipher c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,Base64.decode(a[0],2)));return new String(c.doFinal(Base64.decode(a[1],2)),StandardCharsets.UTF_8);}
 EditText field(LinearLayout l,String hint,String val){EditText e=new EditText(this);e.setHint(hint);e.setText(val);l.addView(e);return e;}
 AlertDialog configure(){if(busy)return null;String p=prefix();LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);l.setPadding(dp(20),0,dp(20),0);EditText url=field(l,"HTTPS base URL",prefs.getString(p+"url",p.equals("anthropic")?"https://api.anthropic.com/v1":"https://api.openai.com/v1"));EditText model=field(l,"Model ID",prefs.getString(p+"model",""));EditText token=field(l,prefs.contains(p+"key")?"API key (saved)":"API key","");token.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);token.setSaveEnabled(false);AlertDialog d=new AlertDialog.Builder(this).setTitle("Provider settings").setView(l).setNegativeButton("Cancel",null).setNeutralButton("Remove",(a,b)->prefs.edit().remove(p+"url").remove(p+"model").remove(p+"key").apply()).setPositiveButton("Save",null).create();d.setOnShowListener(a->d.getButton(-1).setOnClickListener(v->{try{URI u=NativeChatTransport.address(url.getText().toString(),false,BuildConfig.DEBUG);if(model.getText().toString().trim().isEmpty()||model.length()>256)throw new Exception();String previous=prefs.getString(p+"url","");if(token.length()==0&&(!prefs.contains(p+"key")||!previous.equals(u.toString())))throw new Exception();SharedPreferences.Editor ed=prefs.edit().putString(p+"url",u.toString()).putString(p+"model",model.getText().toString().trim());if(token.length()>0)ed.putString(p+"key",encrypt(token.getText().toString()));if(!ed.commit())throw new Exception();d.dismiss();}catch(Exception e){url.setError("Enter a valid HTTPS URL and model; re-enter the key when changing the URL");}}));d.show();return d;}
 void add(String role,String content)throws JSONException{history.put(new JSONObject().put("role",role).put("content",content));saveChats();publish(false);}
 void pairRuntime(){
  if(busy||closed)return;
  LinearLayout form=new LinearLayout(this);form.setOrientation(LinearLayout.VERTICAL);form.setPadding(dp(20),0,dp(20),0);
  String previous=prefs.getString("pairedOrigin","");
  EditText address=field(form,"Trusted HTTPS origin",previous);address.setSingleLine();address.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);
  EditText credential=field(form,previous.isEmpty()?"Runtime access token":"Runtime access token (saved)","");credential.setSingleLine();
  credential.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);credential.setSaveEnabled(false);
  TextView result=text("Connect only to your own trusted Harness. Provider keys stay separate.",14);form.addView(result);
  AlertDialog d=new AlertDialog.Builder(this).setTitle("Pair native chat runtime").setView(form).setNegativeButton("Cancel",null)
   .setNeutralButton("Disconnect",(dialog,w)->{prefs.edit().remove("pairedOrigin").remove("pairedSecret").remove("pairedCatalog").remove("selectedRuntimeId").apply();runtimeProviders=new JSONArray();clearAttachments();selectProvider(0);}).setPositiveButton("Connect",null).create();
  d.setOnDismissListener(x->{if(pairing!=null){pairing.cancel();pairing=null;}});
  d.setOnShowListener(x->d.getButton(-1).setOnClickListener(v->{
   final String root,token,cipher;
   try{
    root=NativeChatTransport.address(address.getText().toString(),true,false).toASCIIString();
    token=credential.length()>0?credential.getText().toString():root.equals(previous)?decrypt(prefs.getString("pairedSecret","")):"";
    if(!token.matches("[A-Za-z0-9_-]{32,128}"))throw new IllegalArgumentException();cipher=encrypt(token);
   }catch(Exception e){result.setText("Enter the root HTTPS address and its runtime token. Changing hosts requires a new token.");return;}
   final NativeChatTransport run=new NativeChatTransport();pairing=run;d.getButton(-1).setEnabled(false);result.setText("Checking available models…");
   new Thread(()->{try{
    JSONArray catalog=run.catalog(root,token);
    runOnUiThread(()->{if(closed||pairing!=run||!d.isShowing())return;
     if(catalog.length()==0){result.setText("No models are configured on this runtime.");d.getButton(-1).setEnabled(true);return;}
     if(!prefs.edit().putString("pairedOrigin",root).putString("pairedSecret",cipher).putString("pairedCatalog",catalog.toString()).commit()){
      result.setText("Could not save this pairing.");d.getButton(-1).setEnabled(true);return;}
     clearAttachments();runtimeProviders=catalog;pairing=null;selectProvider(names.length);d.dismiss();
    });
   }catch(Exception e){runOnUiThread(()->{if(!closed&&pairing==run&&d.isShowing()){result.setText("Could not verify the HTTPS runtime and its catalog.");d.getButton(-1).setEnabled(true);}});}},"omh-pair").start();
  }));d.show();
 }
 private void clearAttachments(){attachments.clear();attachmentGeneration++;readingAttachment=false;}
 private void pickAttachment(){
  if(busy||readingAttachment)return;
  if(!isRuntime()){status="Files require a paired Harness runtime. Personal model endpoints are text-only.";publish(false);return;}
  if(attachments.size()>=8){status="Maximum 8 files per message.";publish(false);return;}
  pickerGeneration=attachmentGeneration;
  Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
   .putExtra(Intent.EXTRA_MIME_TYPES,new String[]{"text/*","application/pdf","image/png","image/jpeg","image/gif","image/webp"});
  try{startActivityForResult(i,9841);}catch(ActivityNotFoundException e){status="No document picker is available.";publish(false);}
 }
 @Override protected void onActivityResult(int code,int result,Intent data){
  super.onActivityResult(code,result,data);
  if(code!=9841||result!=RESULT_OK||data==null||data.getData()==null||pickerGeneration!=attachmentGeneration||!isRuntime()||busy)return;
  final android.net.Uri uri=data.getData();if(!"content".equals(uri.getScheme()))return;
  final int gen=attachmentGeneration;readingAttachment=true;publish(false);
  int used=0;for(ChatAttachment f:attachments)used+=f.bytes.length;final int remaining=NativeChatTransport.MAX_BYTES-used;
  final String provider=runtimeProvider().optString("id");
  new Thread(()->{try{
   ContentResolver resolver=getContentResolver();String name=null;
   try(android.database.Cursor c=resolver.query(uri,new String[]{android.provider.OpenableColumns.DISPLAY_NAME},null,null,null)){
    if(c!=null&&c.moveToFirst())name=c.getString(0);
   }
   String type=resolver.getType(uri);ChatAttachment entry;
   try(InputStream in=resolver.openInputStream(uri)){if(in==null)throw new IOException();
    entry=new ChatAttachment(name,type,NativeChatTransport.readBounded(in,remaining));}
   if(!entry.supports(provider))throw new IOException();
   runOnUiThread(()->{if(closed||attachmentGeneration!=gen)return;readingAttachment=false;attachments.add(entry);status="File staged locally. Nothing is sent until you confirm Send.";publish(false);});
  }catch(Exception e){runOnUiThread(()->{if(closed||attachmentGeneration!=gen)return;readingAttachment=false;status="Cannot attach this file. Check its type, size and selected model.";publish(false);});}},"omh-file").start();
 }
 private static JSONArray messagesFor(JSONArray history,String prompt,java.util.List<ChatAttachment> files,boolean runtime)throws Exception{
  if(prompt.length()>8000||prompt.isEmpty()&&files.isEmpty())throw new IOException("Enter a prompt of at most 8,000 characters.");
  java.util.ArrayList<JSONObject> selected=new java.util.ArrayList<>();int chars=prompt.length();
  for(int i=history.length()-1;i>=0&&selected.size()<15;i--){
   JSONObject m=history.optJSONObject(i);if(m==null||m.optBoolean("incomplete")||m.optBoolean("omittedFiles"))continue;
   String role=m.optString("role"),v=m.optString("content");
   if(!("user".equals(role)||"assistant".equals(role))||v.trim().isEmpty())continue;
   if(v.length()>8000||chars+v.length()>18000)break;
   chars+=v.length();selected.add(0,new JSONObject().put("role",role).put("content",v));
  }
  JSONObject last=new JSONObject().put("role","user").put("content",prompt);
  if(!files.isEmpty()){JSONArray arr=new JSONArray();for(ChatAttachment f:files)arr.put(f.wire());last.put("attachments",arr);}
  for(;;){
   while(!selected.isEmpty()&&!"user".equals(selected.get(0).optString("role")))selected.remove(0);
   JSONArray out=new JSONArray();for(JSONObject m:selected)out.put(m);out.put(last);
   if(!runtime||!files.isEmpty()||out.toString().getBytes(StandardCharsets.UTF_8).length<=21800)return out;
   if(selected.isEmpty())throw new IOException("Request is too large.");selected.remove(0);
  }
 }
 void submit(String message){
  final String prompt=message.trim();if(busy||readingAttachment||prompt.isEmpty()&&attachments.isEmpty())return;
  if(!attachments.isEmpty()){
   if(!isRuntime())return;
   StringBuilder note=new StringBuilder("Send the following files to ").append(prefs.getString("pairedOrigin","")).append(" and its ").append(runtimeProvider().optString("label")).append(" model?\n");
   for(ChatAttachment file:attachments)note.append("\n").append(file.name);
   new AlertDialog.Builder(this).setTitle("Send attached files?").setMessage(note).setNegativeButton("Cancel",null)
    .setPositiveButton("Send",(d,w)->startRequest(prompt)).show();
  }else startRequest(prompt);
 }
 private void startRequest(String prompt){
  if(busy||closed||readingAttachment)return;
  final boolean runtime=isRuntime(),anth=!runtime&&selectedProvider==1;
  final String p=prefix(),root=prefs.getString(runtime?"pairedOrigin":p+"url",""),model=runtime?runtimeProvider().optString("id"):prefs.getString(p+"model","");
  final String token;
  try{token=decrypt(prefs.getString(runtime?"pairedSecret":p+"key",""));}catch(Exception badKey){status="Unable to access saved credentials.";publish(false);return;}
  if(root.isEmpty()||model.isEmpty()||token.isEmpty()){if(runtime)pairRuntime();else configure();return;}
  final boolean files=!attachments.isEmpty();
  final JSONArray body;
  try{if(files&&!runtime)throw new IOException();body=messagesFor(history,prompt,attachments,runtime);
   JSONObject turn=new JSONObject().put("role","user").put("content",prompt);
   if(files){JSONArray labels=new JSONArray();for(ChatAttachment f:attachments)labels.put(f.name);turn.put("fileNames",labels).put("omittedFiles",true);}
   history.put(turn);saveChats();
  }catch(Exception invalid){status="Message or attachments exceed the selected model's supported limits.";publish(false);return;}
  final int id=++generation;final NativeChatTransport run=new NativeChatTransport();request=run;busy=true;phase="waiting";status="";partial="";clearAttachments();publish(true);
  android.os.Handler ui=new android.os.Handler(android.os.Looper.getMainLooper());
  // Coalesce real network deltas to avoid one allocation/layout per token. Never synthesize a delta.
  final StringBuilder text=new StringBuilder();currentDeltas=text;
  final java.util.concurrent.atomic.AtomicBoolean scheduled=new java.util.concurrent.atomic.AtomicBoolean();
  NativeChatTransport.Sink sink=delta->{synchronized(text){text.append(delta);}if(scheduled.compareAndSet(false,true))ui.postDelayed(()->{
    scheduled.set(false);if(closed||id!=generation)return;synchronized(text){partial=text.toString();}phase="responding";publish(false);
  },26);};
  new Thread(()->{try{
   String answer=runtime?run.runtime(root,token,model,body,files,sink):run.personal(root,anth,token,model,body,BuildConfig.DEBUG,sink);
   ui.post(()->{if(closed||id!=generation)return;generation++;request=null;currentDeltas=null;busy=false;partial="";phase="completed";status="";
    try{add("assistant",answer);}catch(JSONException bad){status="Could not save the reply.";phase="failed";publish(false);}
   });
  }catch(Exception failure){
   ui.post(()->{if(closed||id!=generation)return;generation++;request=null;currentDeltas=null;busy=false;synchronized(text){partial=text.toString();}
    phase="failed";String error=failure.getMessage();
    status=(failure instanceof IOException&&error!=null&&error.matches("(Endpoint returned HTTP [1-5][0-9]{2}\\.|Access denied \\(HTTP [1-5][0-9]{2}\\)\\.|Reply ended before completion\\.|The provider interrupted the reply\\.|The provider did not complete a text response\\.)"))?error:"Request failed. Check the HTTPS address, model and credentials.";
    retainIncomplete();publish(false);
   });
  }},"omh-native-chat").start();
 }
 private void retainIncomplete(){
  if(!partial.isEmpty()){try{history.put(new JSONObject().put("role","assistant").put("content",partial).put("incomplete",true));saveChats();}catch(JSONException ignored){}}
  partial="";
 }
 private void cancelRequest(){if(!busy)return;generation++;NativeChatTransport run=request;request=null;busy=false;phase="stopped";status="Reply stopped.";if(currentDeltas!=null){synchronized(currentDeltas){partial=currentDeltas.toString();}currentDeltas=null;}retainIncomplete();publish(false);
  if(run!=null)new Thread(run::cancel,"omh-cancel").start();}
 @Override protected void onDestroy(){closed=true;generation++;attachmentGeneration++;screen=null;NativeChatTransport r=request,q=pairing;request=null;pairing=null;
  if(r!=null||q!=null)new Thread(()->{if(r!=null)r.cancel();if(q!=null)q.cancel();},"omh-close").start();super.onDestroy();}
}
