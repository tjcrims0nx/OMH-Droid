package com.openmind.harness;
import android.app.*; import android.os.*; import android.content.*; import android.graphics.Color; import android.view.*; import android.widget.*; import android.security.keystore.*; import android.text.InputType; import android.util.Base64; import javax.crypto.*; import javax.crypto.spec.GCMParameterSpec; import java.security.KeyStore; import java.net.*; import java.io.*; import java.nio.charset.StandardCharsets; import org.json.*;
public class MainActivity extends Activity {
 final int purple=0xffb77aff, bg=0xff100d16; SharedPreferences prefs; int selectedProvider; boolean busy; JSONArray history=new JSONArray(); volatile HttpURLConnection active; volatile boolean closed; final String[] names={"OpenAI-compatible", "Anthropic"};
 OpenUiHome openUi;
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
  selectedProvider = Math.max(0, Math.min(names.length - 1, prefs.getInt("selected", 0)));
  restoreChats();
  showOpenUi();
 }
 void selectProvider(int index) {
  if (busy || index < 0 || index >= names.length) return;
  selectedProvider = index;
  prefs.edit().putInt("selected", index).apply();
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
   openUi = new OpenUiHome(this);
   host.addView(openUi, new android.widget.FrameLayout.LayoutParams(-1, -1));
   setContentView(host);
   host.requestApplyInsets();
   openUi.start();
  } catch (RuntimeException unavailable) {
   showOpenUiFailure();
  }
 }

 void showOpenUiFailure() {
  if (closed) return;
  if (openUi != null) {
   openUi.dispose();
   openUi = null;
  }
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
      .setItems(new String[]{"Provider settings", "MCP evidence", "Open paired workspace"}, (dialog, item) -> {
       if (item == 0) configure();
       else if (item == 1) startActivity(new Intent(this, McpEvidenceActivity.class));
       else if (item == 2) openLiveDashboard();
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
  status = "";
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
  status = "";
  publish(true);
 }

 void handleHomeMessage(String value) {
  if (closed || value == null || value.length() > 65000) return;
  try {
   JSONObject request = new JSONObject(value);
   int index = request.optInt("index", -1);
   switch (request.optString("type")) {
    case "state": publish(false); break;
    case "settings": showSettings(); break;
    case "runtime": checkRuntime(); break;
    case "newChat": newChat(); break;
    case "chat": selectChat(index); break;
    case "provider": selectProvider(index); break;
    case "send": submit(request.optString("text", "")); break;
    default: break;
   }
  } catch (JSONException ignored) { /* Ignore invalid messages. */ }
 }

 private void publish(boolean clearDraft) {
  if (openUi == null) return;
  try {
   JSONArray titles = new JSONArray();
   for (int i = 0; i < chats.length(); i++) {
    JSONArray thread = chats.optJSONArray(i);
    JSONObject first = thread == null ? null : thread.optJSONObject(0);
    String title = first == null ? "" : first.optString("content", "").trim();
    titles.put(title.length() > 54 ? title.substring(0, 54) + "…" : title);
   }
   openUi.publish(new JSONObject()
       .put("providers", new JSONArray(java.util.Arrays.asList(names)))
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
 void configure(){String p=prefix();LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);l.setPadding(dp(20),0,dp(20),0);EditText url=field(l,"HTTPS base URL",prefs.getString(p+"url",p.equals("anthropic")?"https://api.anthropic.com/v1":"https://api.openai.com/v1"));EditText model=field(l,"Model ID",prefs.getString(p+"model",""));EditText token=field(l,prefs.contains(p+"key")?"API key (saved)":"API key","");token.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);AlertDialog d=new AlertDialog.Builder(this).setTitle("Provider settings").setView(l).setNegativeButton("Cancel",null).setNeutralButton("Remove",(a,b)->prefs.edit().remove(p+"url").remove(p+"model").remove(p+"key").apply()).setPositiveButton("Save",null).create();d.setOnShowListener(a->d.getButton(-1).setOnClickListener(v->{try{URI u=URI.create(url.getText().toString().trim());boolean isHttps="https".equalsIgnoreCase(u.getScheme());boolean isDebugMockHttp=BuildConfig.DEBUG&&"http".equalsIgnoreCase(u.getScheme())&&("10.0.2.2".equals(u.getHost())||"localhost".equals(u.getHost()));if((!isHttps&&!isDebugMockHttp)||u.getHost()==null||u.getUserInfo()!=null||u.getQuery()!=null||u.getFragment()!=null||model.getText().toString().trim().isEmpty())throw new Exception();SharedPreferences.Editor ed=prefs.edit().putString(p+"url",u.toString()).putString(p+"model",model.getText().toString().trim());if(token.length()>0)ed.putString(p+"key",encrypt(token.getText().toString()));if(!ed.commit())throw new Exception();d.dismiss();}catch(Exception e){url.setError("Valid HTTPS URL and model required; storage must be available");}}));d.show();}
 void add(String role,String content)throws JSONException{history.put(new JSONObject().put("role",role).put("content",content));saveChats();publish(false);}
 void submit(String message){String s=message.trim(),p=prefix(),url=prefs.getString(p+"url",""),model=prefs.getString(p+"model","");if(s.isEmpty()||busy)return;if(url.isEmpty()||model.isEmpty()){configure();return;}try{String token=decrypt(prefs.getString(p+"key",""));if(token.isEmpty()){configure();return;}status="";busy=true;add("user",s);publish(true);String snapshot=history.toString();new Thread(()->{String answer=null;try{boolean anth=p.equals("anthropic");HttpURLConnection c=(HttpURLConnection)new URL(url.replaceAll("/+$","")+(anth?"/messages":"/chat/completions")).openConnection();active=c;if(closed){c.disconnect();return;}c.setInstanceFollowRedirects(false);c.setConnectTimeout(15000);c.setReadTimeout(45000);c.setRequestMethod("POST");c.setDoOutput(true);c.setRequestProperty("Content-Type","application/json");if(anth){c.setRequestProperty("x-api-key",token);c.setRequestProperty("anthropic-version","2023-06-01");}else c.setRequestProperty("Authorization","Bearer "+token);JSONObject body=new JSONObject().put("model",model).put("messages",new JSONArray(snapshot));if(anth)body.put("max_tokens",2048);try(OutputStream out=c.getOutputStream()){out.write(body.toString().getBytes(StandardCharsets.UTF_8));}if(c.getResponseCode()/100!=2)throw new IOException();ByteArrayOutputStream bytes=new ByteArrayOutputStream();try(InputStream in=c.getInputStream()){byte[] buf=new byte[4096];int n;while((n=in.read(buf))!=-1){if(bytes.size()+n>2000000)throw new IOException();bytes.write(buf,0,n);}}JSONObject result=new JSONObject(bytes.toString("UTF-8"));answer=anth?result.getJSONArray("content").getJSONObject(0).getString("text"):result.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content");}catch(Exception ignored){}finally{if(active!=null)active.disconnect();active=null;}final String response=answer;runOnUiThread(()->{if(closed)return;busy=false;if(response==null){status="Request failed. Check provider settings.";publish(false);Toast.makeText(this,status,Toast.LENGTH_LONG).show();return;}try{add("assistant",response);}catch(Exception ignored){}});}).start();}catch(Exception e){busy=false;status="Unable to access saved credentials";publish(false);Toast.makeText(this,status,Toast.LENGTH_LONG).show();}}
 protected void onDestroy(){closed=true;if(openUi!=null){openUi.dispose();openUi=null;}if(active!=null)active.disconnect();super.onDestroy();}
}
