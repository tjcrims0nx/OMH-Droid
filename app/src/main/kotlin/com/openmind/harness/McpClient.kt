package com.openmind.harness

import java.io.IOException
import java.net.HttpURLConnection
import org.json.JSONObject

/** Client for the stateless JSON transport used by the Harness MCP endpoint. */
class McpClient(endpoint: String, private val credential: String) {
    private val target = LiveDashboardActivity.address(endpoint)

    init {
        require(credential.isNotEmpty() && '\r' !in credential && '\n' !in credential) { "Enter the MCP token." }
    }

    @Throws(Exception::class)
    fun request(method: String, params: JSONObject): JSONObject = exchange(method, params, false)

    @Throws(Exception::class)
    fun initialized() { exchange("notifications/initialized", JSONObject(), true) }

    private fun exchange(method: String, params: JSONObject, notification: Boolean): JSONObject {
        val connection = target.toURL().openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 5000
            connection.readTimeout = 15000
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Accept", "application/json, text/event-stream")
            connection.setRequestProperty("Authorization", "Bearer $credential")
            val message = JSONObject().put("jsonrpc", "2.0").put("method", method).put("params", params)
            if (!notification) message.put("id", 1)
            val bytes = message.toString().toByteArray(Charsets.UTF_8)
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { it.write(bytes) }
            val status = connection.responseCode
            if (notification && status == 202) return JSONObject()
            if (status != 200) throw IOException("HTTP $status")
            val reply = connection.inputStream.use {
                JSONObject(String(NativeChatTransport.readBounded(it, 1024 * 1024), Charsets.UTF_8))
            }
            if (reply.optString("jsonrpc") != "2.0" || reply.opt("id") != 1) throw IOException("Invalid reply.")
            return reply.getJSONObject("result")
        } finally { connection.disconnect() }
    }
}
