package com.openmind.harness

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URISyntaxException
import java.net.URL
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Base64
import java.util.Locale
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Network-only. One instance belongs to precisely one request (or pairing check). */
class NativeChatTransport internal constructor(private val connectTo: (URL) -> HttpURLConnection) {
    // Production never rewrites destinations. Tests inject a loopback or memory connection.
    constructor() : this({ url -> url.openConnection() as HttpURLConnection })
    fun interface Sink { fun delta(text: String) }

    @Volatile private var cancelled = false
    private var active: HttpURLConnection? = null
    private val deadline = System.nanoTime() + 190_000_000_000L

    @Synchronized fun cancel() {
        cancelled = true
        active?.disconnect()
    }

    private fun live() {
        if (cancelled) throw InterruptedIOException("Request stopped.")
        if (System.nanoTime() > deadline) throw InterruptedIOException("Request timed out.")
    }

    @Synchronized private fun open(url: URL): HttpURLConnection {
        live()
        return connectTo(url).also {
            active = it
            it.useCaches = false
            it.instanceFollowRedirects = false
            it.connectTimeout = 15000
            it.readTimeout = 45000
            it.setRequestProperty("Cache-Control", "no-store")
        }
    }

    @Synchronized private fun close(connection: HttpURLConnection) {
        connection.disconnect()
        if (active === connection) active = null
    }

    private fun ok(connection: HttpURLConnection) {
        live()
        val code = connection.responseCode
        if (code !in 200..299) throw IOException(
            if (code == 401 || code == 403) "Access denied (HTTP $code)." else "Endpoint returned HTTP $code."
        )
    }

    private fun responseObject(c: HttpURLConnection, limit: Int): JSONObject {
        ok(c)
        if (mime(c) != "application/json") throw invalid()
        return c.inputStream.use { JSONObject(utf8(readBounded(it, limit))) }
    }

    private fun runtimeGet(origin: URI, token: String, path: String, max: Int): JSONObject {
        val c = open(origin.resolve(path).toURL())
        try {
            c.setRequestProperty("Authorization", basic(token))
            c.setRequestProperty("Accept", "application/json")
            return responseObject(c, max)
        } finally { close(c) }
    }

    @Throws(IOException::class, JSONException::class)
    fun catalog(origin: String, token: String): JSONArray {
        val entries = runtimeGet(address(origin, true, false), token, "/api/chat", 65536).getJSONArray("providers")
        if (entries.length() > 64) throw invalid()
        val ids = JSONArray()
        val seen = HashSet<String>()
        for (i in 0 until entries.length()) {
            val entry = entries.getJSONObject(i)
            val id = str(entry, "id")
            val label = str(entry, "label")
            val model = str(entry, "model")
            if (!providerId.matches(id) || !seen.add(id) || label.trim().isEmpty() || label.length > 256 ||
                model.length > 256 || control.containsMatchIn(label) || control.containsMatchIn(model) ||
                entry.get("available") !is Boolean
            ) throw invalid()
            if (entry.getBoolean("available")) ids.put(JSONObject().put("id", id).put("label", label).put("model", model))
        }
        return ids
    }

    @Throws(Exception::class)
    fun runtime(root: String, token: String, provider: String, messages: JSONArray, files: Boolean, sink: Sink): String {
        val origin = address(root, true, false)
        val csrf = str(runtimeGet(origin, token, "/api/session", 4096), "csrf")
        if (!csrfPattern.matches(csrf)) throw invalid()
        if (!providerId.matches(provider)) throw IOException("Invalid runtime model.")
        val c = open(origin.resolve("/api/chat").toURL())
        try {
            c.readTimeout = 180000
            c.setRequestProperty("Authorization", basic(token))
            c.setRequestProperty("Accept", "application/x-ndjson")
            c.setRequestProperty("Origin", origin.toASCIIString())
            c.setRequestProperty("X-OMH-CSRF", csrf)
            if (files) c.setRequestProperty("X-OMH-Attachments", "1")
            write(c, JSONObject().put("provider", provider).put("messages", messages), if (files) 11220000 else 22000)
            ok(c)
            return when (mime(c)) {
                "application/json" -> finished(str(responseObject(c, 524288), "text"))
                "application/x-ndjson" -> c.inputStream.use { stream(it, false, false, sink) }
                else -> throw invalid()
            }
        } finally { close(c) }
    }

    @Throws(Exception::class)
    fun personal(root: String, anthropic: Boolean, token: String?, model: String, messages: JSONArray, debugLocal: Boolean, sink: Sink): String {
        val endpoint = personalEndpoint(root, anthropic, debugLocal)
        if (token.isNullOrBlank() || control.containsMatchIn(token) || model.trim().isEmpty() || model.length > 256)
            throw IOException("Provider configuration is incomplete.")
        val c = open(endpoint)
        try {
            if (anthropic) {
                c.setRequestProperty("x-api-key", token)
                c.setRequestProperty("anthropic-version", "2023-06-01")
            } else c.setRequestProperty("Authorization", "Bearer $token")
            c.setRequestProperty("Accept", "text/event-stream, application/json")
            val body = JSONObject().put("model", model).put("messages", messages).put("stream", true)
            if (anthropic) body.put("max_tokens", 2048)
            write(c, body, 128000)
            ok(c)
            if (mime(c) == "text/event-stream") return c.inputStream.use { stream(it, true, anthropic, sink) }
            val obj = responseObject(c, 524288)
            if (!anthropic) {
                val item = obj.getJSONArray("choices").getJSONObject(0)
                val reason = item.opt("finish_reason")
                if (reason is String && reason != "stop") throw unfinished()
                return finished(str(item.getJSONObject("message"), "content"))
            }
            if (obj.optString("stop_reason") in setOf("max_tokens", "tool_use")) throw unfinished()
            val blocks = obj.getJSONArray("content")
            val reply = StringBuilder()
            for (i in 0 until blocks.length()) {
                val block = blocks.getJSONObject(i)
                if (block.optString("type") == "text") reply.append(str(block, "text"))
            }
            return finished(reply.toString())
        } finally { close(c) }
    }

    /** One opt-in replay only after an explicit HTTP 503 before reading any response frames.
     * Never retries a stream, redirects, auth errors, or ambiguous transport/timeout failures. */
    @Throws(Exception::class)
    fun gemini(root: String, token: String, model: String, messages: JSONArray, retry503: Boolean, sink: Sink): String {
        val endpoint = GeminiWire.endpoint(root, model)
        require(token.isNotBlank() && !control.containsMatchIn(token)) { "Provider configuration is incomplete." }
        val body = GeminiWire.body(messages)
        var retried = false
        while (true) {
            val c = open(endpoint)
            val wait: Long
            try {
                c.setRequestProperty("x-goog-api-key", token)
                c.setRequestProperty("Accept", "text/event-stream")
                write(c, body, 128000)
                live()
                if (c.responseCode != 503 || !retry503 || retried) {
                    ok(c)
                    if (mime(c) != "text/event-stream") throw invalid()
                    return c.inputStream.use { streamImpl(it, true, false, sink, true) }
                }
                val header = c.getHeaderField("Retry-After")?.trim()
                wait = when {
                    header == null -> 600L
                    header.matches(Regex("[0-9]+")) -> header.toLongOrNull()?.takeIf { it <= 5 }?.times(1000) ?: 5001L
                    else -> c.getHeaderFieldDate("Retry-After", -1L).let {
                        if (it < 0) 5001L else (it - System.currentTimeMillis()).coerceAtLeast(0)
                    }
                }
                if (wait > 5000 || System.nanoTime() + wait * 1_000_000 >= deadline) throw IOException("Endpoint returned HTTP 503.")
            } finally { close(c) }
            retried = true
            val until = System.nanoTime() + wait * 1_000_000
            while (true) {
                live()
                val remaining = until - System.nanoTime()
                if (remaining <= 0) break
                Thread.sleep(((remaining + 999_999) / 1_000_000).coerceAtMost(50))
            }
        }
    }

    /** Only authentic text deltas are emitted; hidden reasoning and tool payloads remain private. */
    @Throws(Exception::class)
    fun stream(source: InputStream, sse: Boolean, anthropic: Boolean, sink: Sink): String =
        streamImpl(source, sse, anthropic, sink, false)

    private fun streamImpl(source: InputStream, sse: Boolean, anthropic: Boolean, sink: Sink, gemini: Boolean): String {
        val input = BufferedInputStream(source)
        val reply = StringBuilder()
        val event = StringBuilder()
        var total = 0
        while (true) {
            live()
            val line = ByteArrayOutputStream()
            while (true) {
                val ch = input.read()
                if (ch < 0) throw IOException("Reply ended before completion.")
                if (++total > 2_000_000) throw IOException("Response too large.")
                if (ch == '\n'.code) break
                if (line.size() >= 131072) throw IOException("Response too large.")
                line.write(ch)
            }
            var text = utf8(line.toByteArray()).removeSuffix("\r")
            if (sse) {
                if (text.isNotEmpty()) {
                    if (text.startsWith("data:")) {
                        if (event.isNotEmpty()) event.append('\n')
                        event.append(text.substring(5).removePrefix(" "))
                        if (event.length > 131072) throw invalid()
                    }
                    continue
                }
                if (event.isEmpty()) continue
                text = event.toString()
                event.setLength(0)
                if (!gemini && !anthropic && text == "[DONE]") return finished(reply.toString())
            }
            val frame = JSONObject(text)
            if (frame.has("error") || frame.optString("type") == "error") throw IOException("The provider interrupted the reply.")
            var complete = false
            val delta = when {
                gemini -> GeminiWire.chunk(frame).let { complete = it.second; it.first }
                !sse -> {
                    if (frame.has("done")) {
                        if (frame.get("done") != true || frame.has("delta") || str(frame, "model").isEmpty()) throw invalid()
                        return finished(reply.toString())
                    }
                    if (frame.has("model") || frame.has("code")) throw invalid()
                    str(frame, "delta")
                }
                anthropic -> when (str(frame, "type")) {
                    "message_stop" -> return finished(reply.toString())
                    "content_block_delta" -> frame.getJSONObject("delta").let {
                        if (it.optString("type") == "text_delta") str(it, "text") else null
                    }
                    "message_delta" -> {
                        if (frame.getJSONObject("delta").optString("stop_reason") in setOf("max_tokens", "tool_use")) throw unfinished()
                        null
                    }
                    else -> null
                }
                else -> {
                    val choices = frame.getJSONArray("choices")
                    if (choices.length() == 0) continue
                    val item = choices.getJSONObject(0)
                    if (item.optInt("index", 0) != 0) continue
                    val reason = item.opt("finish_reason")
                    if (reason is String && reason != "stop") throw unfinished()
                    item.optJSONObject("delta")?.let { if (it.isNull("content")) null else str(it, "content") }
                }
            }
            if (!delta.isNullOrEmpty()) {
                if (reply.length + delta.length > MAX_ANSWER) throw invalid()
                reply.append(delta)
                live()
                sink.delta(delta)
            }
            if (complete) {
                live()
                return finished(reply.toString())
            }
        }
    }

    companion object {
        const val MAX_ANSWER = 20_000
        const val MAX_BYTES = 8 * 1024 * 1024
        private val providerId = Regex("[a-z][a-z0-9-]{0,63}")
        private val control = Regex("\\p{Cntrl}")
        private val csrfPattern = Regex("[A-Za-z0-9_-]{16,128}")
        private val authPattern = Regex("[A-Za-z0-9_-]{32,128}")

        /** Keep the exact chosen origin/path; accept either a base or its completed operation URL. */
        @JvmStatic fun personalEndpoint(root: String, anthropic: Boolean, debugLocal: Boolean): URL {
            val uri = address(root, false, debugLocal)
            val suffix = if (anthropic) "/messages" else "/chat/completions"
            val base = uri.toASCIIString().trimEnd('/')
            return URL(if (uri.rawPath.orEmpty().trimEnd('/').endsWith(suffix)) base else base + suffix)
        }

        @JvmStatic fun address(input: String, runtime: Boolean, debugLocal: Boolean): URI {
            val uri = URI.create(input.trim())
            val local = debugLocal && !runtime && uri.scheme == "http" && uri.host in setOf("localhost", "10.0.2.2")
            if ((!uri.scheme.equals("https", ignoreCase = true) && !local) || uri.host == null ||
                uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null || uri.port == 0 ||
                uri.port > 65535 || '\\' in input || runtime && uri.rawPath !in setOf("", "/")
            ) throw IllegalArgumentException("Invalid HTTPS address.")
            if (!runtime) return uri
            return try {
                URI("https", null, uri.host.lowercase(Locale.ROOT), if (uri.port == 443) -1 else uri.port, null, null, null)
            } catch (e: URISyntaxException) { throw IllegalArgumentException("Invalid HTTPS origin.", e) }
        }

        @JvmStatic @Throws(IOException::class)
        fun readBounded(input: InputStream, limit: Int): ByteArray {
            val bytes = ByteArrayOutputStream()
            val chunk = ByteArray(8192)
            while (true) {
                val n = input.read(chunk)
                if (n < 0) return bytes.toByteArray()
                if (n > limit - bytes.size()) throw IOException("Response or file too large.")
                bytes.write(chunk, 0, n)
            }
        }

        @JvmStatic @Throws(IOException::class)
        fun utf8(data: ByteArray): String = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(data)).toString()

        @JvmStatic @Throws(JSONException::class, IOException::class)
        fun str(obj: JSONObject, key: String): String = obj.get(key) as? String ?: throw invalid()

        @JvmStatic @Throws(IOException::class)
        fun finished(value: String): String {
            if (value.trim().isEmpty() || value.length > MAX_ANSWER) throw invalid()
            return value
        }

        private fun write(c: HttpURLConnection, body: JSONObject, cap: Int) {
            val bytes = body.toString().toByteArray(Charsets.UTF_8)
            if (bytes.size > cap) throw IOException("Message exceeds the supported request size.")
            c.requestMethod = "POST"
            c.doOutput = true
            c.setFixedLengthStreamingMode(bytes.size)
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(bytes) }
        }

        private fun basic(token: String): String {
            require(authPattern.matches(token)) { "Invalid runtime access token." }
            return "Basic " + Base64.getEncoder().encodeToString("omh:$token".toByteArray(Charsets.UTF_8))
        }

        private fun invalid() = IOException("Invalid provider response.")
        private fun unfinished() = IOException("The provider did not complete a text response.")
        private fun mime(c: HttpURLConnection) = c.contentType.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)
    }
}
