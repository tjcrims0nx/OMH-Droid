package com.openmind.harness

import android.util.JsonReader
import android.util.JsonToken
import java.io.IOException
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import org.json.JSONObject

/** Lab-only JSON-RPC validation before Android JSONObject can collapse duplicate keys. */
internal object StrictMcpJson {
    private const val MAX_NODES = 16_384
    private const val MAX_DEPTH = 32
    private val number = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")

    fun decodeUtf8(bytes: ByteArray): String = try {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: Exception) { throw IOException("Invalid MCP JSON encoding") }

    fun objectFrom(source: String): JSONObject = try {
        JsonReader(StringReader(source)).use { reader ->
            reader.isLenient = false
            require(reader.peek() == JsonToken.BEGIN_OBJECT)
            Decoder(reader).value(0)
            require(reader.peek() == JsonToken.END_DOCUMENT)
        }
        JSONObject(source)
    } catch (_: Exception) { throw IOException("Invalid or ambiguous MCP JSON") }

    private class Decoder(private val reader: JsonReader) {
        private var nodes = 0

        fun value(depth: Int) {
            require(depth <= MAX_DEPTH && ++nodes <= MAX_NODES)
            when (reader.peek()) {
                JsonToken.BEGIN_OBJECT -> {
                    reader.beginObject()
                    val names = HashSet<String>()
                    while (reader.hasNext()) {
                        require(names.add(reader.nextName()))
                        value(depth + 1)
                    }
                    reader.endObject()
                }
                JsonToken.BEGIN_ARRAY -> {
                    reader.beginArray()
                    while (reader.hasNext()) value(depth + 1)
                    reader.endArray()
                }
                JsonToken.STRING -> { reader.nextString() }
                JsonToken.NUMBER -> require(number.matches(reader.nextString()))
                JsonToken.BOOLEAN -> { reader.nextBoolean() }
                JsonToken.NULL -> reader.nextNull()
                else -> throw IllegalArgumentException("Invalid JSON token")
            }
        }
    }
}
