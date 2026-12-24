package com.openmind.harness

import android.content.Context
import android.os.Build
import android.util.Base64
import fi.iki.elonen.NanoHTTPD
import java.io.DataInputStream
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Session-scoped loopback MCP endpoint for explicitly connected local clients. */
class MobileMcpServer(context: Context) : NanoHTTPD("127.0.0.1", 0) {
    private val app = context.applicationContext
    @JvmField val token: String = ByteArray(32).let {
        SecureRandom().nextBytes(it)
        Base64.encodeToString(it, Base64.NO_WRAP or Base64.URL_SAFE)
    }

    fun endpoint() = "http://127.0.0.1:$listeningPort/mcp"

    override fun serve(session: IHTTPSession): Response {
        if (session.uri != "/mcp") return reply(Response.Status.NOT_FOUND)
        val headers = session.headers
        if (headers["host"] != "127.0.0.1:$listeningPort" || headers.containsKey("origin"))
            return reply(Response.Status.FORBIDDEN)
        if (session.method != Method.POST) return reply(Response.Status.METHOD_NOT_ALLOWED)
        val authorization = headers["authorization"]
        if (authorization == null || !MessageDigest.isEqual("Bearer $token".toByteArray(Charsets.UTF_8),
                authorization.toByteArray(Charsets.UTF_8))) return reply(Response.Status.UNAUTHORIZED)
        if (headers["content-type"]?.substringBefore(';')?.trim()?.equals("application/json", ignoreCase = true) != true)
            return reply(Response.Status.UNSUPPORTED_MEDIA_TYPE)
        val size = headers["content-length"]?.toIntOrNull() ?: return reply(Response.Status.BAD_REQUEST)
        if (size !in 1..MAX_BODY || headers.containsKey("transfer-encoding")) return reply(Response.Status.BAD_REQUEST)
        return try {
            val bytes = ByteArray(size)
            DataInputStream(session.inputStream).readFully(bytes)
            val result = dispatch(JSONObject(String(bytes, Charsets.UTF_8)))
            if (result == null) reply(Response.Status.ACCEPTED, "") else reply(Response.Status.OK, result.toString())
        } catch (_: IOException) { reply(Response.Status.BAD_REQUEST) }
          catch (_: JSONException) { reply(Response.Status.BAD_REQUEST) }
    }

    @Throws(JSONException::class)
    fun dispatch(request: JSONObject): JSONObject? {
        if (request.optString("jsonrpc") != "2.0" || request.opt("method") !is String) throw JSONException("Invalid JSON-RPC request")
        if (!request.has("id")) return null
        val id = request.get("id")
        if (id !is Number && id !is String) throw JSONException("Invalid request id")
        val envelope = JSONObject().put("jsonrpc", "2.0").put("id", id)
        val result = JSONObject()
        when (request.getString("method")) {
            "initialize" -> {
                val requested = request.optJSONObject("params")?.optString("protocolVersion")
                val version = if (requested in setOf("2024-11-05", "2025-03-26", "2025-06-18", "2025-11-25")) requested else "2025-11-25"
                result.put("protocolVersion",version).put("capabilities", JSONObject().put("tools",JSONObject()))
                    .put("serverInfo", JSONObject().put("name","omh-android").put("version",BuildConfig.VERSION_NAME))
            }
            "ping" -> Unit
            "tools/list" -> result.put("tools", JSONArray()
                .put(tool("omh_android_status","Read the app version and Android API level."))
                .put(tool("omh_android_providers","Read provider configuration status on this device.")))
            "tools/call" -> {
                val call = request.optJSONObject("params")
                val args = call?.opt("arguments")
                val (output, failed) = if (args != null && (args !is JSONObject || args.length() != 0)) {
                    "This tool accepts an empty object." to true
                } else when (call?.optString("name")) {
                    "omh_android_status" -> JSONObject().put("appVersion",BuildConfig.VERSION_NAME).put("androidApi",Build.VERSION.SDK_INT) to false
                    "omh_android_providers" -> {
                        val prefs = app.getSharedPreferences("omh", Context.MODE_PRIVATE)
                        val resultStatus = JSONObject()
                        for (provider in listOf("openai", "anthropic"))
                            resultStatus.put(provider, prefs.contains(provider+"key") && prefs.contains(provider+"model"))
                        resultStatus to false
                    }
                    else -> "Unknown tool." to true
                }
                result.put("content", JSONArray().put(JSONObject().put("type","text").put("text",output.toString())))
                    .put("isError",failed)
            }
            else -> return envelope.put("error", JSONObject().put("code",-32601).put("message","Method not found"))
        }
        return envelope.put("result", result)
    }

    companion object {
        private const val MAX_BODY = 65536

        private fun reply(status: Response.Status, json: String = "{}"): Response =
            newFixedLengthResponse(status, "application/json", json).apply {
                addHeader("Cache-Control", "no-store")
                closeConnection(true)
            }

        private fun tool(name: String, description: String) = JSONObject().put("name",name).put("description",description)
            .put("inputSchema", JSONObject().put("type","object").put("properties",JSONObject()).put("additionalProperties",false))
    }
}
