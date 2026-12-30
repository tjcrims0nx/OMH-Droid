package com.openmind.harness;

import java.io.*;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.cert.Certificate;
import java.util.*;
import javax.net.ssl.HttpsURLConnection;

/** Executes the production request builder/parser on a recording in-memory HTTPS fixture. No provider traffic. */
public final class NativeProviderModelsCheck {
    static final String KEY = "fixture-key-only-do-not-use";
    static final ProviderModels M = ProviderModels.INSTANCE;
    static int checks;
    static void ok(boolean value) { if (!value) throw new AssertionError("check " + (checks + 1)); ++checks; }
    interface Run { void go() throws Exception; }
    static void rejects(Run run) { try {run.go();} catch(Exception e) {checks++; return;} throw new AssertionError("expected rejection"); }
    static PersonalProvider provider(String id){return PersonalProviders.INSTANCE.getAll().stream().filter(p->p.getId().equals(id)).findFirst().orElseThrow();}
    static final class Recorded extends HttpsURLConnection {
        final String body; boolean disconnected=false, read=false; int code=200; String mime="application/json; charset=utf-8";
        Recorded(URL address,String b) {super(address); body=b;}
        @Override public InputStream getInputStream() { read=true; return new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)); }
        @Override public int getResponseCode() {return code;} @Override public long getContentLengthLong(){return -1;}
        @Override public String getContentType(){return mime;} @Override public void disconnect(){disconnected=true;}
        @Override public void connect(){} @Override public boolean usingProxy(){return false;}
        @Override public String getCipherSuite(){return "fixture";} @Override public Certificate[] getServerCertificates(){return null;}
        @Override public Certificate[] getLocalCertificates(){return null;}
    }
    static String row(String id) {return "{\"data\":[{\"id\":\"" + id + "\"}]}";}
    static final String GEM="{\"models\":[{\"name\":\"models/gemini-good\",\"supportedGenerationMethods\":[\"generateContent\"]},{\"name\":\"models/gemini-embed\",\"supportedGenerationMethods\":[\"embedContent\"]},{\"name\":\"models/../../bad\",\"supportedGenerationMethods\":[\"generateContent\"]}]}";
    static void run() throws Exception {
        var choices = WorkspaceChoices.INSTANCE;
        var available = List.of("alpha", "beta", "gamma", "delta");
        var favorites = Set.of("gamma", "wrong-account");
        var recent = List.of("beta", "other-account");
        ok(choices.models(available, favorites, recent, "").equals(List.of("gamma", "beta", "alpha", "delta")));
        ok(choices.models(available, favorites, recent, "BETA").equals(List.of("beta")));
        ok(choices.models(List.of("other"), favorites, recent, "wrong").isEmpty());
        ok(choices.recent(choices.select(List.of("a", "b", "c", "d", "e"), "c"))
                .equals(List.of("c", "a", "b", "d", "e")));
        ok(choices.recent("bad data").isEmpty());
        var chats = new org.json.JSONArray("[[{\"content\":\"First\"},{\"content\":\"find me\"}],[{\"content\":\"Other\"}],[{\"content\":\"Last\"}]]");
        ok(choices.chats(chats, Set.of("0"), "").equals(List.of(0, 2, 1)));
        ok(choices.chats(chats, Set.of("2"), "FIND ME").equals(List.of(0)));
        ok(choices.chats(chats, Set.of(), "unknown").isEmpty());
        for (ProviderModels.Site s:ProviderModels.Site.values()) {
            String id=s.name().toLowerCase(Locale.ROOT);
            PersonalProvider p=provider(id);
            ok(M.site(p,p.getDefaultBase())==s);
            ok(M.site(p,p.getDefaultBase()+"/")==s);
            for(String u:List.of(p.getDefaultBase()+"?other=1",p.getDefaultBase()+"#fragment", "http://localhost/",p.getDefaultBase()+"/models","https://different.invalid/v1"))ok(M.site(p,u)==null);
            for(ProviderModels.Site s2:ProviderModels.Site.values()) if(s!=s2)ok(M.site(p,s2.getBase())==null);
            ok(M.site(provider("custom-openai"),s.getBase())==((s==ProviderModels.Site.GEMINI||s==ProviderModels.Site.ANTHROPIC)?null:s));
            ok(M.site(provider("custom-anthropic"),s.getBase())==(s==ProviderModels.Site.ANTHROPIC?s:null));
            List<Recorded> requests=new ArrayList<>();
            ProviderModels.Call c=new ProviderModels.Call(u->{Recorded r=new Recorded(u,s==ProviderModels.Site.GEMINI?GEM:row("example/chat:free"));requests.add(r);return r;});
            ProviderModels.Result result=c.run(s,KEY); ok(requests.size()==1);
            var r=requests.get(0); ok(r.disconnected && r.read);ok(r.getRequestMethod().equals("GET")&&!r.getDoOutput());
            ok(!r.getInstanceFollowRedirects() && !r.getUseCaches()); ok(r.getReadTimeout()>0 && r.getConnectTimeout()>0);
            String header=s==ProviderModels.Site.GEMINI?"x-goog-api-key":s==ProviderModels.Site.ANTHROPIC?"x-api-key":"Authorization";
            ok(r.getRequestProperty(header).equals(header.equals("Authorization")?"Bearer "+KEY:KEY));ok(!r.getURL().toString().contains(KEY));
            ok((r.getRequestProperty("anthropic-version")!=null)==(s==ProviderModels.Site.ANTHROPIC));
            ok(result.getIds().equals(List.of(s==ProviderModels.Site.GEMINI?"gemini-good":"example/chat:free"))&&!result.getPartial());
        }
        for(String id:List.of("qwen","glm")) ok(M.site(provider(id),provider(id).getDefaultBase())!=null);
        for (String id: List.of("custom-openai","custom-anthropic")) {
            var custom=provider(id);
            var resolver=ProviderModels.Destination.Companion;
            for(String base:List.of("http://bad.invalid","https://user@host.invalid","https://host.invalid/?q=x","https://host.invalid/#f","https://host.invalid/../v1"))
                ok(resolver.resolve(custom,base)==null);
            String base="https://models.example:9443/team/v1";
            for(String address:List.of(base,base+"/",base+(custom.getAnthropic()?"/messages":"/chat/completions"))){
                var target=resolver.resolve(custom,address);
                List<Recorded> observations=new ArrayList<>();
                var result=new ProviderModels.Call(u->{var rec=new Recorded(u,row("team/model"));observations.add(rec);return rec;}).run(target,KEY);
                ok(result.getIds().equals(List.of("team/model")) && observations.size()==1);
                var req=observations.get(0);
                ok(req.getURL().toString().equals(base+"/models"));
                ok(custom.getAnthropic()?KEY.equals(req.getRequestProperty("x-api-key")):("Bearer "+KEY).equals(req.getRequestProperty("Authorization")));
                ok(!req.getInstanceFollowRedirects());
            }
        }
        for(String base:List.of("https://my.example/v1","https://api.openai.com.evil/v1","https://a@api.openai.com/v1","https://API.OPENAI.COM/v1"))ok(M.site(provider("custom-openai"),base)==null);
        var routed=new org.json.JSONObject().put("id","gemini-provider-route").put("model","gemini-picked-model");
        ok(M.runtimeCaption(routed).equals("gemini-picked-model"));
        ok(routed.getString("id").equals("gemini-provider-route"));
        ok(M.runtimeCaption(new org.json.JSONObject().put("id","internal-route-only")).isEmpty());
        ok(M.runtimeCaption(new org.json.JSONObject().put("id","internal-route-only").put("model",12)).isEmpty());
        var open=ProviderModels.Site.OPENAI;
        var gem=ProviderModels.Site.GEMINI;
        var router=ProviderModels.Site.OPENROUTER;
        ok(M.parse(ProviderModels.Site.TOGETHER,"[{\"id\":\"only-chat\",\"type\":\"chat\"},{\"id\":\"embed\",\"type\":\"embedding\"}]").getIds().equals(List.of("only-chat")));
        ok(M.parse(router,"{\"data\":[{\"id\":\"vision-only\",\"architecture\":{\"output_modalities\":[\"image\"]}}]}").getIds().isEmpty());
        ok(M.parse(open,"{\"data\":[{\"id\":null},{\"id\":2},{\"id\":\"b\"},{\"id\":\"a\"},{\"id\":\"b\"},{\"id\":\"<bad>\"},{\"id\":\"off\",\"active\":false}]}").getIds().equals(List.of("b","a")));
        rejects(()->M.parse(open,"{\"data\":42}"));rejects(()->M.parse(open,row("ok")+"x"));rejects(()->M.parse(open,"[".repeat(40)+"]".repeat(40)));
        rejects(()->M.parse(open,"{'data':[]}"));rejects(()->M.parse(open,"{/*junk*/\"data\":[]}"));
        List<Recorded> pages=new ArrayList<>();
        var paged=new ProviderModels.Call(u->{String b=pages.isEmpty()?GEM.replaceFirst("}$",",\"nextPageToken\":\"a+/=\"}"):GEM;var r=new Recorded(u,b);pages.add(r);return r;}).run(gem,KEY);
        ok(pages.size()==2&&pages.get(1).getURL().toString().endsWith("pageToken=a%2B%2F%3D"));
        ok(paged.getIds().equals(List.of("gemini-good"))&&!paged.getPartial());
        var repeated=new ProviderModels.Call(u->new Recorded(u,"{\"data\":[{\"id\":\"a\"}],\"has_more\":true,\"last_id\":\"repeat\"}")).run(open,KEY);
        ok(repeated.getPartial() && repeated.getIds().size()==1);
        ok(new ProviderModels.Call(u->new Recorded(u,row(KEY))).run(open,KEY).getIds().isEmpty());
        for(int status:List.of(301,302,307,308,401,403,404,405,429,503)){
            List<Recorded> calls=new ArrayList<>();
            var c=new ProviderModels.Call(u->{var r=new Recorded(u,KEY);r.code=status;calls.add(r);return r;});
            rejects(()->c.run(open,KEY));ok(calls.size()==1 && !calls.get(0).read && calls.get(0).disconnected);
        }
        for(String key:List.of("","has spaces","line\nbreak","x".repeat(4097))){
            var c=new ProviderModels.Call(u->{throw new AssertionError("unsafe key reached transport");});rejects(()->c.run(open,key));
        }
        var cancelled=new ProviderModels.Call(u->{throw new AssertionError("cancelled request opened");});cancelled.cancel();rejects(()->cancelled.run(open,KEY));
        var huge=new ProviderModels.Call(u->new Recorded(u," ".repeat(2*1024*1024+1)));rejects(()->huge.run(open,KEY));
        var wrongMime=new ProviderModels.Call(u->{var r=new Recorded(u,row("x"));r.mime="text/html";return r;});rejects(()->wrongMime.run(open,KEY));
        var large=new StringJoiner(",","{\"data\":[","]}");for(int i=0;i<530;i++)large.add("{\"id\":\"m"+i+"\"}");
        var limited=new ProviderModels.Call(u->new Recorded(u,large.toString())).run(open,KEY);ok(limited.getPartial()&&limited.getIds().size()==512);
    }
    public static void main(String[] args) throws Exception {run();System.out.println("PASS "+checks+" offline Android model-catalog assertions");}
}
