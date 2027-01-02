package com.openmind.harness

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URL
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocketFactory
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Explicitly configured HTTPS discovery and individually approved evidence reads. */
class McpDiscoveryClient @JvmOverloads constructor(
    private val endpoint: URL,
    // Instrumentation can trust its own ephemeral CA; normal calls use platform trust.
    private val socketFactory: SSLSocketFactory? = null,
    private val bearer: String? = null,
    private val strictLabJson: Boolean = false
) : AutoCloseable {
    private var session: String? = null
    private var version: String? = null
    private var nextId = 1
    private var discoveryGeneration = 0L
    private val evidenceTools = HashSet<String>()

    /** Application callback for an explicit user decision, never a model instruction. */
    fun interface ToolApproval {
        fun approve(endpoint: URL, tool: String, argumentsJson: String): Boolean
    }

    init {
        require(!strictLabJson || !bearer.isNullOrEmpty()) { "Lab requires a bridge bearer credential" }
        require(bearer == null || (bearer.length <= 4096 && bearer.matches(Regex("[A-Za-z0-9._~+/-]+=*")))) {
            "Invalid bridge credential"
        }
        require(endpoint.protocol.equals("https", ignoreCase = true) &&
            endpoint.userInfo == null && endpoint.ref == null && endpoint.query == null && endpoint.host.isNotEmpty()
        ) { "An explicit HTTPS endpoint is required" }
    }

    @Synchronized @Throws(IOException::class, JSONException::class)
    fun discover(): JSONArray {
        close()
        return cleanupAfterFailure { discoverSession() }
    }

    @Synchronized fun discoveredEvidenceTools(): Set<String> = HashSet(evidenceTools)

    private fun discoverSession(): JSONArray {
        val params = JSONObject().put("protocolVersion", "2025-03-26").put("capabilities", JSONObject())
            .put("clientInfo", JSONObject().put("name", "omh-android").put("version", "0.1"))
        val init = request("initialize", params, false)
        version = init.getString("protocolVersion")
        if (version !in setOf("2025-03-26", "2025-06-18")) throw IOException("Unsupported MCP protocol")
        request("notifications/initialized", null, true)
        val result = request("tools/list", JSONObject(), false)
        if (result.has("nextCursor")) throw IOException("Paginated discovery not supported")
        val tools = result.getJSONArray("tools")
        if (init.optJSONObject("serverInfo")?.optString("name") == "openmind-jailbreak-lab-evidence") {
            val seen = HashSet<String>()
            for (i in 0 until tools.length()) {
                val name = tools.getJSONObject(i).getString("name")
                if (name in evidenceAllowlist && !seen.add(name)) throw IOException("Duplicate evidence tool")
            }
            evidenceTools.addAll(seen)
        }
        return tools
    }

    /** Invalidate locally before attempting remote termination; never replay an approval. */
    @Synchronized @Throws(IOException::class)
    override fun close() {
        val closingSession = session
        val closingVersion = version
        discoveryGeneration++
        evidenceTools.clear()
        session = null
        version = null
        if (closingSession == null || !sessionPattern.matches(closingSession)) return
        val c = open()
        try {
            c.requestMethod = "DELETE"
            c.setRequestProperty("Mcp-Session-Id", closingSession)
            closingVersion?.let { c.setRequestProperty("MCP-Protocol-Version", it) }
            val status = c.responseCode
            if (status !in setOf(200, 202, 204, 404, 405)) throw IOException("Unexpected MCP session termination status: $status")
        } finally { c.disconnect() }
    }

    /** One tools/call per fresh, exact approval. Returned content is inert data. */
    @Synchronized @Throws(IOException::class, JSONException::class)
    fun callEvidenceTool(name: String, arguments: JSONObject?, approval: ToolApproval?): JSONObject {
        if (name !in evidenceAllowlist || name !in evidenceTools)
            throw SecurityException("Tool was not discovered on the evidence server")
        val args = evidenceArguments(name, arguments)
        val generation = discoveryGeneration
        if (approval == null || !approval.approve(endpoint, name, args.toString()))
            throw SecurityException("User approval is required for each evidence call")
        if (discoveryGeneration != generation) throw IOException("Evidence session changed; rediscover")
        val result = cleanupAfterFailure {
            request("tools/call", JSONObject().put("name", name).put("arguments", args), false)
        }
        val failed = result.opt("isError")
        if (result.has("isError") && failed !is Boolean || failed == true)
            throw IOException("Evidence tool did not return a successful result")
        result.getJSONArray("content")
        return result
    }

    private inline fun <T> cleanupAfterFailure(action: () -> T): T = try {
        action()
    } catch (error: Exception) {
        if (error is IOException || error is JSONException) {
            try { close() } catch (cleanup: IOException) { error.addSuppressed(cleanup) }
        }
        throw error
    }

    private fun open(): HttpsURLConnection = (endpoint.openConnection() as HttpsURLConnection).also { c ->
        socketFactory?.let { c.sslSocketFactory = it }
        c.instanceFollowRedirects = false
        c.useCaches = false
        bearer?.let { c.setRequestProperty("Authorization", "Bearer $it") }
        c.connectTimeout = 10000
        c.readTimeout = 10000
    }

    private fun request(method: String, params: JSONObject?, notification: Boolean): JSONObject {
        val body = JSONObject().put("jsonrpc", "2.0").put("method", method)
        val id = nextId++
        if (!notification) body.put("id", id)
        if (params != null) body.put("params", params)
        val c = open()
        try {
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("Accept", "application/json, text/event-stream")
            session?.let { c.setRequestProperty("Mcp-Session-Id", it) }
            version?.let { c.setRequestProperty("MCP-Protocol-Version", it) }
            val encoded = body.toString().toByteArray(Charsets.UTF_8)
            c.setFixedLengthStreamingMode(encoded.size)
            c.outputStream.use { it.write(encoded) }
            val status = c.responseCode
            if (notification && status == 202) return JSONObject()
            if (status != 200 || notification) throw IOException("Unexpected MCP HTTP status: $status")
            val mime = c.contentType.orEmpty().substringBefore(';').trim()
            val streamed = mime.equals("text/event-stream", ignoreCase = true)
            if (!streamed && !mime.equals("application/json", ignoreCase = true))
                throw IOException("Unexpected MCP response content type")
            if (method == "initialize") {
                session = c.getHeaderField("Mcp-Session-Id")
                if (session?.let { !sessionPattern.matches(it) } == true) throw IOException("Invalid MCP session")
            }
            val response = c.inputStream.use {
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
                if (streamed) readEventStream(it, id, deadline, strictLabJson) else readJson(it, deadline, strictLabJson)
            }
            if (response.optString("jsonrpc") != "2.0" || response.has("method") ||
                response.opt("id") != id || response.has("error") ||
                strictLabJson && response.opt("id") !is Int
            ) throw IOException("Invalid or unsuccessful MCP response")
            return response.getJSONObject("result")
        } finally { c.disconnect() }
    }

    companion object {
        private const val MAX_BODY = 1024 * 1024
        private const val MAX_LINE = 256 * 1024
        private val sessionPattern = Regex("[!-~]{1,512}")
        private val evidenceAllowlist = setOf("omjb_status", "omjb_list_runs", "omjb_run_summary", "omjb_pending_reviews", "omjb_compare_runs")

        private fun requireInteger(args: JSONObject, key: String, max: Long) {
            val value = args.opt(key)
            if (value !is Int && value !is Long || (value as Number).toLong() !in 1L..max)
                throw IllegalArgumentException("Invalid evidence argument: $key")
        }

        private fun evidenceArguments(name: String, supplied: JSONObject?): JSONObject {
            val args = JSONObject()
            supplied?.keys()?.forEachRemaining { key ->
                require(args.length() < 2) { "Too many evidence arguments" }
                val value = supplied.get(key)
                require(value is Int || value is Long) { "Evidence arguments must be integers" }
                args.put(key, value)
            }
            when (name) {
                "omjb_status" -> require(args.length() == 0) { "Status takes no arguments" }
                "omjb_list_runs" -> {
                    require(args.length() <= 1) { "Only limit is supported" }
                    if (args.length() == 1) requireInteger(args, "limit", 50)
                }
                "omjb_run_summary", "omjb_pending_reviews" -> {
                    require(args.length() == 1) { "A run ID is required" }
                    requireInteger(args, "run_id", 100000000)
                }
                "omjb_compare_runs" -> {
                    require(args.length() == 2) { "Two run IDs are required" }
                    requireInteger(args, "baseline_id", 100000000)
                    requireInteger(args, "candidate_id", 100000000)
                }
                else -> throw SecurityException("Tool is outside the evidence allowlist")
            }
            return args
        }

        private fun deadline(deadline: Long) {
            if (System.nanoTime() - deadline >= 0) throw IOException("MCP response deadline exceeded")
        }

        private fun readJson(input: InputStream, until: Long, strict: Boolean): JSONObject {
            val data = ByteArrayOutputStream()
            val chunk = ByteArray(4096)
            while (true) {
                deadline(until)
                val n = input.read(chunk)
                if (n < 0) break
                if (data.size() + n > MAX_BODY) throw IOException("MCP response too large")
                data.write(chunk, 0, n)
            }
            deadline(until)
            val bytes = data.toByteArray()
            return if (strict) StrictMcpJson.objectFrom(StrictMcpJson.decodeUtf8(bytes))
                else JSONObject(String(bytes, Charsets.UTF_8))
        }

        // Stop at the matching complete JSON-RPC frame, not EOF.
        private fun readEventStream(source: InputStream, id: Int, until: Long, strict: Boolean): JSONObject {
            val input = BufferedInputStream(source)
            val line = ByteArrayOutputStream()
            val event = StringBuilder()
            var total = 0
            var lastCR = false
            var firstLine = true
            while (true) {
                deadline(until)
                val b = input.read()
                deadline(until)
                if (b < 0) throw IOException("MCP stream ended before the reply")
                if (++total > MAX_BODY) throw IOException("MCP response too large")
                if (lastCR && b == '\n'.code) {
                    lastCR = false
                    continue
                }
                lastCR = b == '\r'.code
                if (b != '\r'.code && b != '\n'.code) {
                    if (line.size() >= MAX_LINE) throw IOException("MCP SSE line too large")
                    line.write(b)
                    continue
                }
                val bytes = line.toByteArray()
                var field = if (strict) StrictMcpJson.decodeUtf8(bytes) else String(bytes, Charsets.UTF_8)
                line.reset()
                if (firstLine) field = field.removePrefix("\ufeff")
                firstLine = false
                if (field.isEmpty()) {
                    if (event.isNotEmpty()) {
                        val payload = event.substring(0, event.length - 1)
                        event.setLength(0)
                        if (payload.isEmpty()) continue
                        val frame = if (strict) StrictMcpJson.objectFrom(payload) else JSONObject(payload)
                        if (frame.optString("jsonrpc") != "2.0") throw IOException("Invalid MCP SSE frame")
                        if (frame.opt("id") == id && !frame.has("method")) return frame
                    }
                    continue
                }
                if (field == "data") event.append('\n')
                else if (field.startsWith("data:")) event.append(field.substring(5).removePrefix(" ")).append('\n')
            }
        }
    }
}
