package com.openmind.harness;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

public final class NativeChatWireCheck {
 static int count;
 static void yes(boolean expected,String label){if(!expected)throw new AssertionError(label);count++;}
 interface Throws {void run()throws Exception;}
 static void reject(Throws op,String label)throws Exception {try{op.run();}catch(IOException|IllegalArgumentException|JSONException expected){count++;return;}throw new AssertionError(label);}
 static ByteArrayInputStream stream(String wire){return new ByteArrayInputStream(wire.getBytes(StandardCharsets.UTF_8));}
 static JSONArray prompt(String s)throws JSONException{return new JSONArray().put(new JSONObject().put("role","user").put("content",s));}
 public static void main(String[] args)throws Exception{
  String runtime=args[0],personal=args[1],token=Files.readString(Path.of(args[2])).trim(),key="local-wire-test-not-a-real-key";
  NativeChatTransport t=new NativeChatTransport();
  yes(t.catalog(runtime,token).toString().contains("openai"),"actual Harness catalog");
  reject(()->t.catalog(runtime,token.substring(0,31)+"x"),"unauthorized");
  ArrayList<String> observed=new ArrayList<>();
  String output=t.runtime(runtime,token,"openai",prompt("canonical"),false,observed::add);
  yes(observed.size()==2,"two real provider frames forwarded over TLS");
  yes(output.equals("root = Stack([hello])\nhello = TextContent(\"Hello\", \"large-heavy\")")&&output.equals(String.join("",observed)),"OpenUI source preserved verbatim");
  JSONArray withFile=prompt("read this file");withFile.getJSONObject(0).put("attachments",new JSONArray().put(new ChatAttachment("memo.txt","text/plain","document one".getBytes(StandardCharsets.UTF_8)).wire()));
  yes(t.runtime(runtime,token,"openai",withFile,true,v->{}).equals("file received"),"actual Harness file request and adapter");
  observed.clear();
  String text=t.personal(personal,false,key,"wire-model",prompt("normal"),false,observed::add);
  yes("aβ".equals(text)&&observed.equals(Arrays.asList("a","β")),"OpenAI SSE incremental, reasoning excluded");
  observed.clear();yes(t.personal(personal,true,key,"wire-model",prompt("normal"),false,observed::add).equals("public")
    &&observed.equals(Collections.singletonList("public")),"Anthropic SSE public text only");
  observed.clear();yes(t.personal(personal,false,key,"wire-model",prompt("plain"),false,observed::add).equals("all at once")&&observed.isEmpty(),"JSON is a final answer not a stream");
  reject(()->t.personal(personal,false,key,"wire-model",prompt("plain-truncated"),false,x->{}),"truncated OpenAI JSON");
  reject(()->t.personal(personal,true,key,"wire-model",prompt("plain-truncated"),false,x->{}),"truncated Anthropic JSON");
  reject(()->t.personal(personal,false,key,"wire-model",prompt("redirect"),false,x->{}),"redirect");
  reject(()->t.personal(personal,false,key,"wire-model",prompt("incomplete"),false,x->{}),"EOF without done");
  reject(()->t.stream(stream("{\"error\":\"private detail\",\"code\":\"transport\"}\n"),false,false,x->{}),"error frame");
  reject(()->t.stream(stream("{\"delta\":\"a\",\"done\":true}\n"),false,false,x->{}),"ambiguous frame");
  reject(()->t.stream(stream("{\"done\":true,\"model\":\"m\"}\n"),false,false,x->{}),"empty answer");
  reject(()->t.stream(stream("data: {\"choices\":[{\"finish_reason\":\"length\"}]}\n\ndata: [DONE]\n\n"),true,false,x->{}),"truncation");
  reject(()->t.stream(stream("{\"delta\":\""+"x".repeat(20001)+"\"}\n"),false,false,x->{}),"reply bounds");
  reject(()->NativeChatTransport.address("https://user@runtime.example/",true,false),"userinfo");
  reject(()->NativeChatTransport.address("https://runtime.example/?token=x",true,false),"query");
  reject(()->NativeChatTransport.address("https://runtime.example/#fragment",true,false),"fragment");
  reject(()->NativeChatTransport.address("http://localhost:3333",true,true),"no insecure runtime even in debug");
  reject(()->NativeChatTransport.address("http://example.com/v1",false,true),"no HTTP external provider in debug");
  reject(()->NativeChatTransport.address("http://localhost:3333",false,false),"no production HTTP personal");
  reject(()->new ChatAttachment("../memo.txt","text/plain",new byte[]{33}),"invalid filename");
  reject(()->new ChatAttachment("spoof.pdf","application/pdf","no".getBytes(StandardCharsets.UTF_8)),"wrong magic");
  reject(()->new ChatAttachment("bad.txt","text/plain",new byte[]{(byte)0xc3}),"malformed UTF8");
  reject(()->new ChatAttachment("bad.txt","text/plain",new byte[262145]),"oversized text");
  yes(new ChatAttachment("f.pdf","application/pdf","%PDF-1.7".getBytes(StandardCharsets.US_ASCII)).supports("openai"),"supported PDF provider");
  yes(!new ChatAttachment("f.pdf","application/pdf","%PDF-1.7".getBytes(StandardCharsets.US_ASCII)).supports("ollama"),"PDF capability gate");
  NativeChatTransport cancelled=new NativeChatTransport();
  CountDownLatch first=new CountDownLatch(1);ExecutorService executor=Executors.newSingleThreadExecutor();
  try {Future<?> f=executor.submit(()->{try{cancelled.personal(personal,false,key,"wire-model",prompt("stop"),false,v->first.countDown());throw new AssertionError("cancel completed");}catch(IOException expected){}catch(Exception bad){throw new RuntimeException(bad);}});
   yes(first.await(8,TimeUnit.SECONDS),"public delta arrived before completion");cancelled.cancel();f.get(8,TimeUnit.SECONDS);yes(true,"in-flight stop");
  }finally{executor.shutdownNow();}
  System.out.println("PASS "+count+" native transport and attachment checks; real Harness + companion, deterministic provider endpoints.");
 }
}
