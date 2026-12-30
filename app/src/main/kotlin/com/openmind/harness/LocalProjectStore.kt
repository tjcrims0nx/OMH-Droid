package com.openmind.harness

import java.io.*
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.CodingErrorAction
import java.nio.file.*
import java.security.MessageDigest
import java.util.UUID

/** App-owned text project storage. No execution or network access. */
internal class LocalProjectStore(root: File) {
    data class Project(val id: String,val name: String)
    data class Revision(val path: String,val text: String,val hash: String)
    data class Applied(val revision: Revision,val historySaved: Boolean)
    private val base=root.toPath().toAbsolutePath().normalize()
    init { synchronized(lock){if(!exists(base))Files.createDirectory(base);dir(base)} }

    fun projects():List<Project> = synchronized(lock){
        Files.newDirectoryStream(dir(base)).use{entries->
            entries.mapNotNull{p->
                val id=p.fileName.toString()
                if(!ids.matches(id)||!Files.isDirectory(p,LinkOption.NOFOLLOW_LINKS))null
                else try{dir(p.resolve("files"));Project(id,decode(read(p.resolve("name.txt"),400)))}catch(_:IOException){null}
            }.sortedBy{it.name.lowercase()}.take(12)
        }
    }
    fun newProject(name:String):Project = synchronized(lock){
        if(name.isBlank()||name.length>80||name.any{it.isISOControl()}||projects().size>=12)throw IOException("Invalid name or project limit.")
        val id=UUID.randomUUID().toString();val p=base.resolve(id);Files.createDirectory(p);Files.createDirectory(p.resolve("files"))
        write(p.resolve("name.txt"),encode(name));Project(id,name)
    }
    private fun project(id:String):Path {
        if(!ids.matches(id))throw IOException("Invalid project.")
        return dir(dir(base).resolve(id))
    }
    private fun root(id:String)=dir(project(id).resolve("files"))
    fun paths(id:String):List<String> = synchronized(lock){
        val base=root(id);val result=mutableListOf<String>();var dirs=0
        fun visit(d:Path,depth:Int){
            if(depth>8||++dirs>1024)throw IOException("Folder limit.")
            Files.newDirectoryStream(dir(d)).use{entries->
                for(p in entries){
                    if(p.fileName.toString().startsWith(".omh-edit-"))continue
                    val rel=base.relativize(p).joinToString("/"){it.toString()}
                    val directory=Files.isDirectory(p,LinkOption.NOFOLLOW_LINKS)
                    segments(rel,!directory)
                    if(directory)visit(p,depth+1)
                    else{regular(p);result.add(rel);if(result.size>128)throw IOException("File limit.")}
                }
            }
        }
        visit(base,0);result.sorted()
    }
    private fun location(id:String,path:String,make:Boolean=false):Path{
        val parts=segments(path);var d=root(id)
        for(part in parts.dropLast(1)){val p=d.resolve(part);if(make&&!exists(p))Files.createDirectory(p);d=dir(p)}
        return d.resolve(parts.last())
    }
    fun open(id:String,path:String):Revision=synchronized(lock){
        val b=read(location(id,path),MAX_BYTES);Revision(path,decode(b),hash(b))
    }
    fun create(id:String,path:String,text:String):Applied=synchronized(lock){
        segments(path);val b=encode(text);val all=paths(id)
        if(all.size>=128||total(id,all)+b.size>4194304L)throw IOException("Project storage limit.")
        val p=location(id,path,true);if(exists(p))throw IOException("File exists.")
        write(p,b);val rev=Revision(path,text,hash(b));Applied(rev,record(id,"Created $path · "+rev.hash.take(12)))
    }
    fun apply(id:String,old:Revision,text:String):Applied=synchronized(lock){
        val current=open(id,old.path)
        if(current.hash!=old.hash||current.text!=old.text)throw IOException("Stale review. Reopen file.")
        val b=encode(text)
        if(total(id,paths(id))-encode(current.text).size+b.size>4194304L)throw IOException("Project storage limit.")
        write(location(id,old.path),b);val rev=Revision(old.path,text,hash(b))
        Applied(rev,record(id,"Applied "+old.path+" · "+rev.hash.take(12)))
    }
    private fun total(id:String,all:List<String>)=all.sumOf{Files.size(regular(location(id,it)))}
    fun history(id:String):List<String> = synchronized(lock){
        val p=project(id).resolve("history.txt")
        if(!exists(p))emptyList()else decode(read(p,16384)).lines().filter{it.isNotBlank()}.takeLast(30)
    }
    fun recordCheck(id:String,path:String,result:String,draft:String):Boolean=synchronized(lock){
        segments(path);if(result !in setOf("Pass","Fail","Cancelled"))throw IOException("Invalid result.")
        record(id,"$result · Checks · $path · SHA-256 prefix "+receiptHash(draft))
    }
    private fun record(id:String,line:String):Boolean=try{
        val events=(history(id)+(System.currentTimeMillis().toString()+" · "+line)).takeLast(30).joinToString("\n")
        write(project(id).resolve("history.txt"),encode(events));true
    }catch(_:IOException){false}
    private fun dir(p:Path):Path{if(!Files.isDirectory(p,LinkOption.NOFOLLOW_LINKS))throw IOException("Invalid private folder.");return p}
    private fun regular(p:Path):Path{if(!Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS))throw IOException("Only ordinary files.");return p}
    private fun exists(p:Path)=Files.exists(p,LinkOption.NOFOLLOW_LINKS)
    private fun read(p:Path,limit:Int):ByteArray=
        FileChannel.open(regular(p),StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS).use{c->
            if(c.size()>limit)throw IOException("File too large.")
            val out=ByteArrayOutputStream();val b=ByteBuffer.allocate(4096)
            while(true){val n=c.read(b);if(n<0)break;if(n>limit-out.size())throw IOException("File too large.");out.write(b.array(),0,n);b.clear()}
            out.toByteArray()
        }
    private fun write(p:Path,bytes:ByteArray){
        if(exists(p))regular(p)
        val tmp=Files.createTempFile(dir(p.parent),".omh-edit-",".tmp")
        try{
            FileChannel.open(tmp,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS).use{c->
                val b=ByteBuffer.wrap(bytes);while(b.hasRemaining())c.write(b);c.force(true)
            }
            Files.move(tmp,p,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
        }finally{Files.deleteIfExists(tmp)}
    }
    companion object{
        const val MAX_BYTES=65536
        fun receiptHash(draft:String)=hash(draft.toByteArray(Charsets.UTF_8)).take(12)
        private val lock=Any()
        private val ids=Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        private val segment=Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")
        private val extensions=setOf("kt","kts","java","swift","py","js","jsx","ts","tsx","json","md","txt","css","html","xml","yaml","yml","sql","toml","gradle","rs","go","c","h","cpp","hpp")
        fun segments(path:String,file:Boolean=true):List<String>{
            val parts=path.split('/')
            if(path.length>240||parts.size>8||parts.any{p->!segment.matches(p)||p.endsWith('.')||p.lowercase().let{s->
                s.contains("credential")||s.contains("secret")||s.contains("password")||s.contains("keystore")||s.startsWith("id_rsa")||s.startsWith("id_ed25519")||s=="env"||s.startsWith("env.")||s.startsWith("token")
            }})throw IOException("Safe relative source paths only.")
            if(file&&parts.last().substringAfterLast('.',"").lowercase() !in extensions)throw IOException("Unsupported text file.")
            return parts
        }
        fun encode(text:String):ByteArray{
            if(text.length>MAX_BYTES||'\u0000' in text)throw IOException("Invalid text or 64 KiB limit.")
            val b=try{Charsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).encode(java.nio.CharBuffer.wrap(text))}
            catch(_:java.nio.charset.CharacterCodingException){throw IOException("Invalid UTF-8.")}
            if(b.remaining()>MAX_BYTES)throw IOException("64 KiB limit.")
            return ByteArray(b.remaining()).also{b.get(it)}
        }
        fun decode(b:ByteArray):String{
            if(b.size>MAX_BYTES)throw IOException("64 KiB limit.")
            val s=try{Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(b)).toString()}
            catch(_:java.nio.charset.CharacterCodingException){throw IOException("Invalid UTF-8.")}
            if('\u0000' in s)throw IOException("Binary unsupported.");return s
        }
        fun importText(input:InputStream):String{
            val out=ByteArrayOutputStream();val b=ByteArray(4096)
            while(true){val n=input.read(b);if(n<0)break;if(n==0||n>MAX_BYTES-out.size())throw IOException("64 KiB limit.");out.write(b,0,n)}
            return decode(out.toByteArray())
        }
        private fun hash(b:ByteArray)=MessageDigest.getInstance("SHA-256").digest(b).joinToString(""){"%02x".format(it.toInt()and 255)}
    }
}
