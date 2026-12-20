package com.openmind.harness;
import java.io.*;
import java.util.*;
import java.nio.charset.StandardCharsets;
import org.json.*;

final class ChatAttachment {
    final String name,type; final byte[] bytes;
    ChatAttachment(String name,String mime,byte[] bytes)throws IOException {
        if(name==null||name.trim().isEmpty()||name.length()>255||name.matches("(?s).*[\\p{Cntrl}/\\\\].*")||
           bytes.length==0||bytes.length>NativeChatTransport.MAX_BYTES)throw new IOException("Invalid attachment name or size.");
        this.name=name;this.bytes=bytes;
        if(starts(bytes,0x89,0x50,0x4e,0x47,0x0d,0x0a,0x1a,0x0a))type="image/png";
        else if(starts(bytes,0xff,0xd8,0xff))type="image/jpeg";
        else if(ascii(bytes,0,"GIF87a")||ascii(bytes,0,"GIF89a"))type="image/gif";
        else if(ascii(bytes,0,"RIFF")&&ascii(bytes,8,"WEBP"))type="image/webp";
        else if(ascii(bytes,0,"%PDF-"))type="application/pdf";
        else if(mime!=null&&mime.startsWith("text/")&&bytes.length<=262144){
            String text=NativeChatTransport.utf8(bytes);if(text.isEmpty()||text.indexOf(0)>=0)throw new IOException("Invalid UTF-8 document.");
            type="text/plain";
        }else throw new IOException("Choose a UTF-8 text file, PDF, PNG, JPEG, GIF or WebP.");
    }
    private static boolean ascii(byte[] bytes,int at,String value){
        return bytes.length>=at+value.length()&&new String(bytes,at,value.length(),StandardCharsets.US_ASCII).equals(value);
    }
    private static boolean starts(byte[] bytes,int... prefix){
        if(bytes.length<prefix.length)return false;for(int i=0;i<prefix.length;i++)if((bytes[i]&255)!=prefix[i])return false;return true;
    }
    boolean supports(String id) {return type.equals("text/plain")||id.equals("openai")||id.equals("anthropic")||id.equals("gemini");}
    JSONObject wire()throws JSONException {return new JSONObject().put("name",name).put("type",type).put("data",Base64.getEncoder().encodeToString(bytes));}
}
