package com.openmind.harness

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URL
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.util.Timer
import java.util.TimerTask
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.HttpsURLConnection
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** Catalog reads use a registered preset or the exact configured custom base. */
internal object ProviderModels {
    enum class Site(val base: String, val path: String) {
        OPENAI("https://api.openai.com/v1", "/models?limit=100"),
        ANTHROPIC("https://api.anthropic.com/v1", "/models?limit=100"),
        GEMINI(GeminiWire.BASE, "/models?pageSize=100"),
        DEEPSEEK("https://api.deepseek.com", "/models"),
        GROQ("https://api.groq.com/openai/v1", "/models"),
        TOGETHER("https://api.together.ai/v1", "/models"),
        OPENROUTER("https://openrouter.ai/api/v1", "/models/user"),
        GLM("https://api.z.ai/api/paas/v4", "/models"),
        QWEN("https://dashscope-intl.aliyuncs.com/compatible-mode/v1", "/models"),
        KIMI("https://api.moonshot.ai/v1", "/models");

        fun target(cursor: String?): URL {
            if (cursor == null) return URL(base + path)
            require(cursor.length in 1..1024 && cursor.all { it.code in 33..126 })
            val param = when (this) { GEMINI -> "pageToken"; ANTHROPIC -> "after_id"; OPENAI -> "after"; else -> error("No pagination") }
            return URL(base + path + "&" + param + "=" + URLEncoder.encode(cursor, "UTF-8"))
        }
    }

    fun site(provider: PersonalProvider, uri: String): Site? {
        val canonical = uri.removeSuffix("/")
        val registered = PersonalProviders.all.firstOrNull { it == provider } ?: return null
        val route = Site.values().find { it.base == canonical } ?: return null
        return when (registered.id) {
            "custom-openai" -> route.takeUnless { it == Site.GEMINI || it == Site.ANTHROPIC }
            "custom-anthropic" -> route.takeIf { it == Site.ANTHROPIC }
            else -> route.takeIf { registered.fixedBase == it.base && registered.id == it.name.lowercase(java.util.Locale.ROOT) }
        }
    }

    class Destination private constructor(val protocol: Site, private val custom: String?) {
        fun target(cursor: String?): URL {
            if (custom == null) return protocol.target(cursor)
            val query = protocol.target(cursor).query
            return URL(custom + "/models" + if (cursor == null || query == null) "" else "?$query")
        }

        companion object {
            fun resolve(provider: PersonalProvider, input: String): Destination? {
                if (provider !in PersonalProviders.all) return null
                if (provider.fixedBase != null) return site(provider, input)?.let { Destination(it, null) }
                val suffix = if (provider.anthropic) "/messages" else "/chat/completions"
                val uri = try { NativeChatTransport.address(input, false, false) } catch (_: Exception) { return null }
                if (uri.rawPath.contains('%') || uri.rawPath.split("/").any { it == "." || it == ".." } ||
                    uri.normalize() != uri || uri.rawPath.contains("//")) return null
                val base = uri.toASCIIString().trimEnd('/').removeSuffix(suffix)
                if (base.endsWith("/models") || base.endsWith("/messages") || base.endsWith("/chat/completions")) return null
                site(provider, base)?.let { return Destination(it, null) }
                if (Site.values().any { it.base.equals(base, true) }) return null
                return Destination(if (provider.anthropic) Site.ANTHROPIC else Site.OPENAI, base)
            }
            fun preset(site: Site) = Destination(site, null)
        }
    }

    /** A paired runtime's route ID is not its model; never present a route as a model. */
    fun runtimeCaption(entry: JSONObject): String = (entry.opt("model") as? String).orEmpty()

    val modelId = Regex("[A-Za-z0-9][A-Za-z0-9._/:@+-]{0,255}")
    data class Page(val ids: List<String>, val next: String?, val truncated: Boolean)
    data class Result(val ids: List<String>, val partial: Boolean)
    class Status(val code: Int) : IOException()
    private val geminiID = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")
    private fun has(a: JSONArray?, value: String) = a != null && (0 until a.length()).any { a.opt(it) == value }

    // Bound nesting before the recursive platform JSON parser, also for malformed provider responses.
    private fun guard(text: String) {
        var level = 0; var quoted = false; var escaped = false
        for (c in text) {
            if (quoted) {
                if (escaped) escaped = false else if (c == '\\') escaped = true else if (c == '"') quoted = false
            } else when (c) {
                '"' -> quoted = true
                '\'' , '/', '#' -> throw IOException("Invalid JSON")
                '[', '{' -> if (++level > 32) throw IOException("Invalid JSON")
                ']', '}' -> if (--level < 0) throw IOException("Invalid JSON")
            }
        }
        if (quoted || level != 0) throw IOException("Invalid JSON")
    }

    fun parse(site: Site, body: String): Page {
        guard(body)
        val tok = JSONTokener(body)
        val root = tok.nextValue()
        require(tok.nextClean() == '\u0000')
        val obj = root as? JSONObject
        val rows = when {
            site == Site.TOGETHER && root is JSONArray -> root
            site == Site.GEMINI -> obj?.getJSONArray("models")
            else -> obj?.getJSONArray("data")
        } ?: throw IOException("Invalid catalog")
        val ids = linkedSetOf<String>()
        val cap = 4096
        var partial = rows.length() > cap
        for (i in 0 until minOf(rows.length(), cap)) {
            val row = rows.optJSONObject(i) ?: continue
            val candidate = if (site == Site.GEMINI) {
                if (!has(row.optJSONArray("supportedGenerationMethods"), "generateContent")) continue
                val resource = row.opt("name") as? String ?: continue
                if (!resource.startsWith("models/") || !geminiID.matches(resource.substring(7))) continue
                resource.substring(7)
            } else {
                if (row.opt("active") == false || row.opt("lifecycle") == "retired") continue
                if (site == Site.TOGETHER && row.has("type") && row.opt("type") != "chat") continue
                val arch = row.optJSONObject("architecture")
                if (arch?.has("output_modalities") == true && !has(arch.optJSONArray("output_modalities"), "text")) continue
                if (arch?.has("input_modalities") == true && !has(arch.optJSONArray("input_modalities"), "text")) continue
                row.opt("id") as? String ?: continue
            }
            if (modelId.matches(candidate)) ids.add(candidate)
        }
        val next = when (site) {
            Site.GEMINI -> obj?.opt("nextPageToken") as? String
            Site.OPENAI, Site.ANTHROPIC -> if (obj?.opt("has_more") == true) {
                (obj.opt("last_id") as? String).also { if (it.isNullOrEmpty()) partial = true }
            } else null
            else -> null
        }?.takeIf { it.isNotEmpty() }
        return Page(ids.toList(), next, partial)
    }

    internal class Call(private val open: (URL) -> HttpsURLConnection = { it.openConnection() as HttpsURLConnection }) {
        private val cancelled = AtomicBoolean()
        private val active = AtomicReference<HttpsURLConnection?>()
        fun cancel() {
            cancelled.set(true)
            // Android may block socket teardown. Invalidate immediately, but keep teardown off the UI thread.
            active.getAndSet(null)?.let { connection ->
                Thread({ try { connection.disconnect() } catch (_: RuntimeException) {} }, "omh-model-cancel").start()
            }
        }
        private fun checkActive() { if (cancelled.get()) throw IOException("Stopped") }
        fun run(site: Site, key: String) = run(Destination.preset(site), key)
        fun run(destination: Destination, key: String): Result {
            val site = destination.protocol
            require(key.length in 1..4096 && key.all { it.code in 33..126 })
            checkActive()
            val deadline = object : TimerTask() { override fun run() = cancelCall() }
            val ids = linkedSetOf<String>(); val cursors = hashSetOf<String>()
            var cursor: String? = null; var remaining = 2 * 1024 * 1024; var partial = false
            timer.schedule(deadline, 15000L)
            try {
                repeat(4) {
                    checkActive()
                    val c = open(destination.target(cursor))
                    active.set(c)
                    val page = try {
                        checkActive()
                        c.instanceFollowRedirects = false
                        c.requestMethod = "GET"; c.doOutput = false; c.useCaches = false
                        c.connectTimeout = 5000; c.readTimeout = 5000
                        c.setRequestProperty("Accept", "application/json")
                        c.setRequestProperty("Cache-Control", "no-store")
                        when (site) {
                            Site.GEMINI -> c.setRequestProperty("x-goog-api-key", key)
                            Site.ANTHROPIC -> { c.setRequestProperty("x-api-key", key); c.setRequestProperty("anthropic-version","2023-06-01") }
                            else -> c.setRequestProperty("Authorization", "Bearer " + key)
                        }
                        checkActive()
                        val code = c.responseCode
                        if (code != 200) throw Status(code)
                        require(c.contentType?.substringBefore(';')?.trim()?.equals("application/json", true) == true)
                        require(c.contentLengthLong <= remaining)
                        val b = ByteArrayOutputStream()
                        c.inputStream.use { stream ->
                            val buf = ByteArray(8192)
                            while (true) {
                                checkActive()
                                val n = stream.read(buf)
                                if (n == -1) break
                                if (n == 0 || n > remaining) throw IOException("Catalog too large")
                                remaining -= n
                                b.write(buf, 0, n)
                            }
                        }
                        parse(site, Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(b.toByteArray())).toString())
                    } finally { active.compareAndSet(c, null); c.disconnect() }
                    checkActive()
                    for (id in page.ids) {
                        if (id == key || key.length >= 8 && id.contains(key)) continue
                        if (ids.size >= 512 && id !in ids) { partial = true; break }
                        ids.add(id)
                    }
                    partial = partial || page.truncated
                    cursor = page.next
                    val next = cursor
                    if (next == null) return Result(ids.sorted(), partial)
                    if (ids.size >= 512 || remaining <= 0 || next.length > 1024 || !next.all { it.code in 33..126 } ||
                        next == key || key.length >= 8 && next.contains(key) || !cursors.add(next)) return Result(ids.sorted(), true)
                }
                return Result(ids.sorted(), true)
            } finally { deadline.cancel(); timer.purge() }
        }
        private fun cancelCall() = cancel()
        private companion object { val timer = Timer("omh-model-catalog-deadlines", true) }
    }
}
