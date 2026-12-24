package com.openmind.harness

import java.io.IOException
import java.util.Base64
import org.json.JSONException
import org.json.JSONObject

class ChatAttachment @Throws(IOException::class) constructor(name: String?, mime: String?, @JvmField val bytes: ByteArray) {
    @JvmField val name: String
    @JvmField val type: String

    init {
        if (name.isNullOrBlank() || name.length > 255 || name.any { it.code < 32 || it.code == 127 || it == '/' || it == '\\' } ||
            bytes.isEmpty() || bytes.size > NativeChatTransport.MAX_BYTES
        ) throw IOException("Invalid attachment name or size.")
        this.name = name
        type = when {
            starts(0x89,0x50,0x4e,0x47,0x0d,0x0a,0x1a,0x0a) -> "image/png"
            starts(0xff,0xd8,0xff) -> "image/jpeg"
            ascii(0,"GIF87a") || ascii(0,"GIF89a") -> "image/gif"
            ascii(0,"RIFF") && ascii(8,"WEBP") -> "image/webp"
            ascii(0,"%PDF-") -> "application/pdf"
            mime?.startsWith("text/") == true && bytes.size <= 262144 -> {
                val text = NativeChatTransport.utf8(bytes)
                if (text.isEmpty() || '\u0000' in text) throw IOException("Invalid UTF-8 document.")
                "text/plain"
            }
            else -> throw IOException("Choose a UTF-8 text file, PDF, PNG, JPEG, GIF or WebP.")
        }
    }

    private fun ascii(offset: Int, text: String) =
        bytes.size >= offset + text.length && String(bytes, offset, text.length, Charsets.US_ASCII) == text

    private fun starts(vararg prefix: Int) =
        bytes.size >= prefix.size && prefix.indices.all { (bytes[it].toInt() and 255) == prefix[it] }

    fun supports(id: String) = type == "text/plain" || id in setOf("openai", "anthropic", "gemini")

    @Throws(JSONException::class)
    fun wire(): JSONObject = JSONObject().put("name",name).put("type",type)
        .put("data",Base64.getEncoder().encodeToString(bytes))
}
