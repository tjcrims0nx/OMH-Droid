package com.openmind.harness
import android.util.JsonReader
import android.util.JsonToken
import java.io.IOException
import java.io.StringReader
internal object LocalWorkspaceReview {
    fun diff(before:String,after:String):String{
        LocalProjectStore.encode(before);LocalProjectStore.encode(after)
        val a=before.split('\n');val b=after.split('\n');var first=0;var last=0
        while(first<minOf(a.size,b.size)&&a[first]==b[first])first++
        while(last<minOf(a.size,b.size)-first&&a[a.lastIndex-last]==b[b.lastIndex-last])last++
        fun visible(s:String)=buildString{
            for(c in s)append(when{c=='\r'->"⟨CR⟩";c=='\t'->"⟨TAB⟩";c.isISOControl()||Character.getType(c)==Character.FORMAT.toInt()->"\\u%04x".format(c.code);else->c.toString()})
            append("⟨EOL⟩")
        }
        return buildString{
            append("Unchanged prefix: $first lines · suffix: $last lines\n")
            append("Before "+before.toByteArray(Charsets.UTF_8).size+" bytes; after "+after.toByteArray(Charsets.UTF_8).size+" bytes.\n")
            append("Final newline: "+before.endsWith('\n')+" → "+after.endsWith('\n')+"\n\n")
            for(line in a.subList(first,a.size-last))append("- ").append(visible(line)).append('\n')
            for(line in b.subList(first,b.size-last))append("+ ").append(visible(line)).append('\n')
        }
    }
    data class Check(val passed:Boolean,val details:String)
    fun checks(path:String,text:String,cancel:()->Boolean):Check?{
        if(cancel())return null
        try{LocalProjectStore.segments(path);LocalProjectStore.encode(text)}catch(_:IOException){return Check(false,"Invalid relative path, UTF-8 or 64 KiB limit.")}
        if(cancel())return null
        if(!path.endsWith(".json",true))return Check(true,"UTF-8 and size checks passed. Compilation and program tests not run.")
        try{JsonReader(StringReader(text)).use{r->
            r.isLenient=false
            if(r.peek()==JsonToken.END_DOCUMENT)return Check(false,"Empty JSON.")
            var depth=0
            while(true){
                if(cancel())return null
                when(r.peek()){
                    JsonToken.BEGIN_OBJECT->{if(++depth>64)return Check(false,"JSON nesting limit.");r.beginObject()}
                    JsonToken.BEGIN_ARRAY->{if(++depth>64)return Check(false,"JSON nesting limit.");r.beginArray()}
                    JsonToken.END_OBJECT->{r.endObject();depth--}
                    JsonToken.END_ARRAY->{r.endArray();depth--}
                    JsonToken.NAME->r.nextName()
                    JsonToken.STRING,JsonToken.NUMBER->r.nextString()
                    JsonToken.BOOLEAN->r.nextBoolean()
                    JsonToken.NULL->r.nextNull()
                    JsonToken.END_DOCUMENT->break
                }
            }
        }}catch(_:Exception){return Check(false,"Invalid JSON syntax. No program was executed.")}
        return Check(true,"UTF-8, size and bounded JSON syntax passed. No program tests were run.")
    }
    fun validateShareText(text:String) {
        LocalProjectStore.encode(text)
        if (text.isBlank() || text.length > 8000 || text.any { c ->
            (c.isISOControl() && c !in listOf('\r','\n','\t')) || Character.getType(c) == Character.FORMAT.toInt()
        }) throw IOException("Ambiguous control text cannot be shared.")
    }
    fun snippet(text:String,start:Int,end:Int):String{
        LocalProjectStore.encode(text)
        if(start<0||end<=start||end>text.length||end-start>5000)throw IOException("Select up to 5,000 characters.")
        return text.substring(start,end).also(::validateShareText)
    }
}
