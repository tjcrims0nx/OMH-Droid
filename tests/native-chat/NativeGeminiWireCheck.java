package com.openmind.harness;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

/** Exercise the production request and SSE reader in memory. No DNS, network, or real credentials. */
public final class NativeGeminiWireCheck {
    private static final String ROOT = GeminiWire.BASE, KEY = "inert-fixture-key";
    private static final String GOOD = event("{\"candidates\":[{\"content\":{\"parts\":[{\"thought\":true,\"text\":\"not public\"},{\"text\":\"one\"}]}}]}")
        + event("{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\" two\"}]},\"finishReason\":\"STOP\"}]}");
    private static int count;
    private static void check(boolean value,String name) { if(!value) throw new AssertionError(name); count++; }
    private static String event(String value) { return "data: "+value+"\r\n\r\n"; }
    private interface Attempt { void run() throws Exception; }
    private static void rejects(Attempt a,String name) throws Exception {
        try { a.run(); } catch (IOException|IllegalArgumentException|JSONException expected) { count++; return; }
        throw new AssertionError(name);
    }
    private static JSONArray messages() throws Exception {
        JSONArray a = new JSONArray();
        for(String[] row : new String[][]{{"user","first"},{"assistant","answer"},{"user","next"}})
            a.put(new JSONObject().put("role",row[0]).put("content",row[1]));
        return a;
    }
    private record Reply(int code,String sse,String retry) {}
    private static Reply reply(int code,String data,String retry) { return new Reply(code,data,retry); }
    private static final class Capture extends HttpURLConnection {
        final Reply response; final ByteArrayOutputStream sent = new ByteArrayOutputStream();
        int reads; private final CountDownLatch done;
        Capture(URL u,Reply r,CountDownLatch finished) { super(u);response=r;done=finished; }
        public void connect() {}
        public void disconnect() { done.countDown(); }
        public boolean usingProxy() {return false;}
        public OutputStream getOutputStream() {return sent;}
        public int getResponseCode(){return response.code();}
        public String getHeaderField(String name){return name.equalsIgnoreCase("Retry-After") ? response.retry() : null;}
        public String getContentType(){return "text/event-stream; charset=utf-8";}
        public InputStream getInputStream(){reads++;return new ByteArrayInputStream(response.sse().getBytes(StandardCharsets.UTF_8));}
    }
    private static final class Fake {
        final List<Capture> calls=new ArrayList<>(); final ArrayDeque<Reply> queue=new ArrayDeque<>();
        final CountDownLatch done=new CountDownLatch(1);
        final NativeChatTransport transport = new NativeChatTransport(u -> {
            if(queue.isEmpty()) throw new AssertionError("unexpected extra request");
            Capture capture=new Capture(u,queue.remove(),done); calls.add(capture); return capture;
        });
        Fake(Reply... replies) {queue.addAll(Arrays.asList(replies));}
        String run(boolean retry,List<String> chunks) throws Exception {
            return transport.gemini(ROOT,KEY,"",messages(),retry,chunks::add);
        }
    }
    public static void main(String[] args) throws Exception {
        Fake happy=new Fake(reply(200,GOOD,null)); List<String> chunks=new ArrayList<>();
        check("one two".equals(happy.run(false,chunks)),"native complete");
        check(chunks.equals(List.of("one"," two")),"public parts only, terminal frame text included");
        Capture c=happy.calls.get(0);
        check(c.getURL().toString().equals(ROOT+"/models/gemini-3.5-flash-lite:streamGenerateContent?alt=sse"),"default exact URL");
        check(c.getRequestMethod().equals("POST")&&!c.getInstanceFollowRedirects()&&!c.getUseCaches(),"POST no redirects or cache");
        check(KEY.equals(c.getRequestProperty("x-goog-api-key")) && c.getRequestProperty("Authorization")==null && c.getRequestProperty("x-api-key")==null,"native credential header only");
        String raw=c.sent.toString(StandardCharsets.UTF_8);
        check(!raw.contains(KEY)&&!c.getURL().toString().contains(KEY),"no key in body or URL");
        JSONObject b=new JSONObject(raw); JSONArray turns=b.getJSONArray("contents");
        check(b.length()==2&&b.getJSONObject("generationConfig").getInt("maxOutputTokens")==4096&&turns.length()==3,"native schema and no settings overrides");
        check(turns.getJSONObject(1).getString("role").equals("model")&&turns.getJSONObject(2).getJSONArray("parts").getJSONObject(0).getString("text").equals("next"),"ordered history/role");
        check(GeminiWire.INSTANCE.endpoint(ROOT," user-selected_1.5 ").getPath().endsWith("/user-selected_1.5:streamGenerateContent"),"explicit model never replaced");
        for(String value : List.of("../other","x/other","x%2Fother","x?key=q","x#other",".","..","x\nx","x".repeat(129)))
            rejects(()->GeminiWire.INSTANCE.endpoint(ROOT,value),"invalid model path");
        rejects(()->GeminiWire.INSTANCE.endpoint(ROOT+"/openai","x"),"no old destination reuse");
        rejects(()->GeminiWire.INSTANCE.endpoint("https://elsewhere.invalid","x"),"no cross origin");
        Fake retry=new Fake(reply(503,"","0"),reply(200,GOOD,null));
        check(retry.run(true,new ArrayList<>()).equals("one two")&&retry.calls.size()==2,"opt-in prestream retry works");
        check(retry.calls.get(0).reads==0&&retry.calls.get(1).reads==1&&Arrays.equals(retry.calls.get(0).sent.toByteArray(),retry.calls.get(1).sent.toByteArray()),"no reading 503, history unchanged");
        Fake limit=new Fake(reply(503,"","0"),reply(503,"","0")); rejects(()->limit.run(true,new ArrayList<>()),"retry capped");
        check(limit.calls.size()==2,"one additional attempt only");
        Fake manual=new Fake(reply(503,"","0")); rejects(()->manual.run(false,new ArrayList<>()),"default no auto resend");
        for(int code : new int[]{307,400,401,403,404,429,500}) {
            Fake f=new Fake(reply(code,"","0")); rejects(()->f.run(true,new ArrayList<>()),"no retry for HTTP "+code);
        }
        for(String after : List.of("6","18446744073709551615","invalid","Fri, 01 Jan 2100 00:00:00 GMT")) {
            Fake f=new Fake(reply(503,"",after));rejects(()->f.run(true,new ArrayList<>()),"do not violate Retry-After");
        }
        for(String s : List.of(event("{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"partial\"}]}}]}"),
            event("{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"partial\"}]}}]}")+event("{\"error\":{\"message\":\"fixture detail\"}}"),
            event("{\"promptFeedback\":{\"blockReason\":\"SAFETY\"}}"),event("{\"candidates\":[{\"finishReason\":\"MAX_TOKENS\"}]}"),
            event("{\"candidates\":[{\"content\":{\"parts\":[{\"thought\":true,\"text\":\"hidden\"}]},\"finishReason\":\"STOP\"}]}"),
            event("{\"candidates\":[{\"content\":{\"parts\":[{\"thought\":\"no\",\"text\":\"hidden\"}]},\"finishReason\":\"STOP\"}]}"),
            event("{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"partial\"}]}}]}")+event("{\"candidates\":[{\"finishReason\":\"SAFETY\"}]}"),
            event("{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"partial\"}]}}]}")+event("{\"candidates\":[{\"finishReason\":\"MAX_TOKENS\"}]}"),
            event("[DONE]"))) {
            Fake f=new Fake(reply(200,s,null)); List<String> deltas=new ArrayList<>();
            rejects(()->f.run(true,deltas),"no partial, blocked, or non-native success");
            check(f.calls.size()==1 && (s.contains("partial") ? deltas.equals(List.of("partial")) : deltas.isEmpty()),"partial preserved and no replay");
        }
        Fake afterDelta=new Fake(reply(200,GOOD,null)); List<String> seen=new ArrayList<>();
        rejects(()->afterDelta.transport.gemini(ROOT,KEY,"selected-model",messages(),true,v->{seen.add(v);afterDelta.transport.cancel();}),"Stop during stream");
        check(seen.equals(List.of("one"))&&afterDelta.calls.size()==1,"Stop never replays a partially delivered stream");
        Fake stopped=new Fake(reply(503,"","2"));
        ExecutorService pool=Executors.newSingleThreadExecutor();
        try {
            Future<?> task=pool.submit(()->{try {stopped.run(true,new ArrayList<>());throw new AssertionError("cancel completed");}
                catch(InterruptedIOException expected){}catch(Exception bad){throw new RuntimeException(bad);}});
            check(stopped.done.await(2,TimeUnit.SECONDS),"503 closed before backoff");
            stopped.transport.cancel(); task.get(1,TimeUnit.SECONDS);
            check(stopped.calls.size()==1,"Stop during delay suppressed retry");
        }finally{pool.shutdownNow();}
        System.out.println("PASS "+count+" offline Gemini wire assertions; 0 network and 0 provider requests.");
    }
}
