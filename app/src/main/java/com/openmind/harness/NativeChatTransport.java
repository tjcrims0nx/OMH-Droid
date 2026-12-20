package com.openmind.harness;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.nio.*;
import java.nio.charset.*;
import java.util.*;

/** Network-only. One instance belongs to precisely one request (or pairing check). */
final class NativeChatTransport {
    interface Sink { void delta(String text); }
    static final int MAX_ANSWER=20_000, MAX_BYTES=8*1024*1024;
    private volatile boolean cancelled;
    private HttpURLConnection active;
    private long deadline=System.nanoTime()+190_000_000_000L;
    private static IOException invalid(){return new IOException("Invalid provider response.");}
    synchronized void cancel() { cancelled=true; if(active!=null) active.disconnect(); }
    private void live() throws IOException {
        if(cancelled) throw new InterruptedIOException("Request stopped.");
        if(System.nanoTime()>deadline) throw new InterruptedIOException("Request timed out.");
    }
    static URI address(String input, boolean runtime, boolean debugLocal) {
        URI u=URI.create(input.trim());
        boolean local=debugLocal&&!runtime&&"http".equals(u.getScheme())&&("localhost".equals(u.getHost())||"10.0.2.2".equals(u.getHost()));
        if((!"https".equalsIgnoreCase(u.getScheme())&&!local)||u.getHost()==null||u.getRawUserInfo()!=null||
            u.getRawQuery()!=null||u.getRawFragment()!=null||u.getPort()==0||u.getPort()>65535||
            input.contains("\\")||runtime&&!("".equals(u.getRawPath())||"/".equals(u.getRawPath()))) throw new IllegalArgumentException("Invalid HTTPS address.");
        if(runtime) {
            try {return new URI("https",null,u.getHost().toLowerCase(Locale.ROOT),u.getPort()==443?-1:u.getPort(),null,null,null);}
            catch(URISyntaxException e){throw new IllegalArgumentException("Invalid HTTPS origin.");}
        }
        return u;
    }
    private static String basic(String token) {
        if(!token.matches("[A-Za-z0-9_-]{32,128}")) throw new IllegalArgumentException("Invalid runtime access token.");
        return "Basic "+Base64.getEncoder().encodeToString(("omh:"+token).getBytes(StandardCharsets.UTF_8));
    }
    private synchronized HttpURLConnection open(URL url) throws IOException {
        live();
        HttpURLConnection c=(HttpURLConnection)url.openConnection();
        active=c; c.setUseCaches(false); c.setInstanceFollowRedirects(false); c.setConnectTimeout(15000);
        c.setReadTimeout(45000); c.setRequestProperty("Cache-Control","no-store");
        return c;
    }
    private synchronized void close(HttpURLConnection c) {if(c!=null){c.disconnect();if(active==c)active=null;}}
    private void ok(HttpURLConnection c) throws IOException {
        live(); int code=c.getResponseCode();
        if(code<200||code>=300) throw new IOException(code==401||code==403?"Access denied (HTTP "+code+").":"Endpoint returned HTTP "+code+".");
    }
    private static String mime(HttpURLConnection c) {
        String type=c.getContentType();return type==null?"":type.split(";",2)[0].trim().toLowerCase(Locale.ROOT);
    }
    static byte[] readBounded(InputStream in,int limit) throws IOException {
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();byte[] chunk=new byte[8192];int n;
        while((n=in.read(chunk))!=-1){if(n>limit-bytes.size())throw new IOException("Response or file too large.");bytes.write(chunk,0,n);}return bytes.toByteArray();
    }
    static String utf8(byte[] data) throws IOException {
        return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(data)).toString();
    }
    private JSONObject object(HttpURLConnection c,int limit) throws IOException,JSONException {
        ok(c); if(!"application/json".equals(mime(c))) throw invalid();
        try(InputStream in=c.getInputStream()){return new JSONObject(utf8(readBounded(in,limit)));}
    }
    private JSONObject runtimeGet(URI origin,String token,String path,int max) throws IOException,JSONException {
        HttpURLConnection c=open(origin.resolve(path).toURL());
        try {c.setRequestProperty("Authorization",basic(token));c.setRequestProperty("Accept","application/json");return object(c,max);}
        finally{close(c);}
    }
    JSONArray catalog(String origin,String token) throws IOException,JSONException {
        JSONArray entries=runtimeGet(address(origin,true,false),token,"/api/chat",65536).getJSONArray("providers");
        if(entries.length()>64)throw invalid(); JSONArray ids=new JSONArray();Set<String> seen=new HashSet<>();
        for(int i=0;i<entries.length();i++){
            JSONObject p=entries.getJSONObject(i);String id=str(p,"id"),label=str(p,"label"),model=str(p,"model");
            if(!id.matches("[a-z][a-z0-9-]{0,63}")||!seen.add(id)||label.trim().isEmpty()||label.length()>256||model.length()>256||
                 label.matches("(?s).*\\p{Cntrl}.*")||model.matches("(?s).*\\p{Cntrl}.*")||!(p.get("available") instanceof Boolean))throw invalid();
            if(p.getBoolean("available"))ids.put(new JSONObject().put("id",id).put("label",label).put("model",model));
        }
        return ids;
    }
    static String str(JSONObject o,String key) throws JSONException,IOException {
        Object value=o.get(key);if(!(value instanceof String))throw invalid();return (String)value;
    }
    private static void write(HttpURLConnection c,JSONObject body,int cap) throws IOException {
        byte[] bytes=body.toString().getBytes(StandardCharsets.UTF_8);
        if(bytes.length>cap)throw new IOException("Message exceeds the supported request size.");
        c.setRequestMethod("POST");c.setDoOutput(true);c.setFixedLengthStreamingMode(bytes.length);
        c.setRequestProperty("Content-Type","application/json");try(OutputStream out=c.getOutputStream()){out.write(bytes);}
    }
    String runtime(String root,String token,String provider,JSONArray messages, boolean files,Sink sink) throws Exception {
        URI origin=address(root,true,false);
        String csrf=str(runtimeGet(origin,token,"/api/session",4096),"csrf");
        if(!csrf.matches("[A-Za-z0-9_-]{16,128}"))throw invalid();
        if(!provider.matches("[a-z][a-z0-9-]{0,63}"))throw new IOException("Invalid runtime model.");
        HttpURLConnection c=open(origin.resolve("/api/chat").toURL());
        try{
            c.setReadTimeout(180000);c.setRequestProperty("Authorization",basic(token));c.setRequestProperty("Accept","application/x-ndjson");
            c.setRequestProperty("Origin",origin.toASCIIString());c.setRequestProperty("X-OMH-CSRF",csrf);
            if(files)c.setRequestProperty("X-OMH-Attachments","1");
            write(c,new JSONObject().put("provider",provider).put("messages",messages),files?11220000:22000);ok(c);
            if("application/json".equals(mime(c)))return finished(str(object(c,524288),"text"));
            if(!"application/x-ndjson".equals(mime(c)))throw invalid();
            try(InputStream in=c.getInputStream()){return stream(in,false,false,sink);}
        } finally {close(c);}
    }
    String personal(String root, boolean anthropic, String token,String model,JSONArray messages,boolean debugLocal,Sink sink) throws Exception {
        URI u=address(root,false,debugLocal);
        if(token==null||token.trim().isEmpty()||token.matches("(?s).*\\p{Cntrl}.*")||model.trim().isEmpty()||model.length()>256)throw new IOException("Provider configuration is incomplete.");
        HttpURLConnection c=open(new URL(u.toASCIIString().replaceAll("/+$","")+(anthropic?"/messages":"/chat/completions")));
        try{
            if(anthropic){c.setRequestProperty("x-api-key",token);c.setRequestProperty("anthropic-version","2023-06-01");}
            else c.setRequestProperty("Authorization","Bearer "+token);
            c.setRequestProperty("Accept","text/event-stream, application/json");
            JSONObject body=new JSONObject().put("model",model).put("messages",messages).put("stream",true);
            if(anthropic)body.put("max_tokens",2048);
            write(c,body,128000);ok(c);
            if("text/event-stream".equals(mime(c)))try(InputStream in=c.getInputStream()){return stream(in,true,anthropic,sink);}
            JSONObject obj=object(c,524288);
            if(!anthropic){JSONObject item=obj.getJSONArray("choices").getJSONObject(0);Object reason=item.opt("finish_reason");
                if(reason instanceof String&&!"stop".equals(reason))throw new IOException("The provider did not complete a text response.");
                return finished(str(item.getJSONObject("message"),"content"));}
            if("max_tokens".equals(obj.optString("stop_reason"))||"tool_use".equals(obj.optString("stop_reason")))throw new IOException("The provider did not complete a text response.");
            JSONArray blocks=obj.getJSONArray("content");StringBuilder response=new StringBuilder();
            for(int i=0;i<blocks.length();i++){JSONObject block=blocks.getJSONObject(i);if("text".equals(block.optString("type")))response.append(str(block,"text"));}
            return finished(response.toString());
        } finally {close(c);}
    }
    static String finished(String text)throws IOException {if(text.trim().isEmpty()||text.length()>MAX_ANSWER)throw invalid();return text;}
    /** Only authentic text deltas are emitted; hidden reasoning, tool payloads and usage are never rendered. */
    String stream(InputStream source, boolean sse,boolean anthropic,Sink sink) throws Exception {
        BufferedInputStream in=new BufferedInputStream(source);StringBuilder reply=new StringBuilder(), event=new StringBuilder();int total=0;
        while(true){
            live();ByteArrayOutputStream line=new ByteArrayOutputStream();int ch;
            while((ch=in.read())!=-1&&ch!='\n'){
                if(++total>2_000_000||line.size()>=131072)throw new IOException("Response too large.");
                line.write(ch);
            }
            if(ch<0)throw new IOException("Reply ended before completion.");
            if(++total>2_000_000)throw new IOException("Response too large.");
            String s=utf8(line.toByteArray());if(s.endsWith("\r"))s=s.substring(0,s.length()-1);
            if(sse){
                if(!s.isEmpty()){if(s.startsWith("data:")){String data=s.substring(5);if(data.startsWith(" "))data=data.substring(1);if(event.length()>0)event.append('\n');event.append(data);if(event.length()>131072)throw invalid();}continue;}
                if(event.length()==0)continue;s=event.toString();event.setLength(0);
                if(!anthropic&&"[DONE]".equals(s))return finished(reply.toString());
            }
            JSONObject frame=new JSONObject(s);if(frame.has("error")||"error".equals(frame.optString("type")))throw new IOException("The provider interrupted the reply.");
            String delta=null;
            if(!sse){
                if(frame.has("done")){
                    if(!Boolean.TRUE.equals(frame.get("done"))||frame.has("delta")||str(frame,"model").isEmpty())throw invalid();return finished(reply.toString());
                }
                if(frame.has("model")||frame.has("code"))throw invalid();delta=str(frame,"delta");
            } else if(anthropic){
                String kind=str(frame,"type");if("message_stop".equals(kind))return finished(reply.toString());
                if("content_block_delta".equals(kind)){JSONObject d=frame.getJSONObject("delta");if("text_delta".equals(d.optString("type")))delta=str(d,"text");}
                if("message_delta".equals(kind)){String reason=frame.getJSONObject("delta").optString("stop_reason");if("max_tokens".equals(reason)||"tool_use".equals(reason))throw new IOException("The provider did not complete a text response.");}
            } else {
                JSONArray choices=frame.getJSONArray("choices");if(choices.length()==0)continue;
                JSONObject item=choices.getJSONObject(0);if(item.optInt("index",0)!=0)continue;
                Object reason=item.opt("finish_reason");if(reason instanceof String&&!"stop".equals(reason))throw new IOException("The provider did not complete a text response.");
                JSONObject d=item.optJSONObject("delta");if(d!=null&&!d.isNull("content"))delta=str(d,"content");
            }
            if(delta!=null&&!delta.isEmpty()){if(reply.length()+delta.length()>MAX_ANSWER)throw invalid();reply.append(delta);sink.delta(delta);}
        }
    }
}
