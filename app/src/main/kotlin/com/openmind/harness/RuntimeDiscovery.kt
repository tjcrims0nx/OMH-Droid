package com.openmind.harness

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import org.json.JSONException
import org.json.JSONObject

/** Read-only v1 discovery. Provider credentials are never used here. */
object RuntimeDiscovery {
    @JvmStatic @Throws(IOException::class, JSONException::class)
    fun check(address: String, token: String): String {
        val base = URI.create(address.trim())
        val local = BuildConfig.DEBUG && base.scheme.equals("http", ignoreCase = true) &&
            base.host in setOf("localhost", "10.0.2.2")
        require((local || base.scheme.equals("https", ignoreCase = true)) && base.host != null &&
            base.rawUserInfo == null && base.rawQuery == null && base.rawFragment == null
        ) { "Enter an HTTPS runtime address." }
        require(token.isNotEmpty() && '\r' !in token && '\n' !in token) { "Enter a discovery token." }
        val prefix = base.toASCIIString().trimEnd('/') + "/api/v1/"
        val ready = get(URL(prefix + "ready"), token)
        val service = ready.getString("service")
        if (ready.get("ready") != true || service !in setOf("gateway", "dashboard"))
            throw IOException("Runtime is not ready or has an unsupported identity.")
        val ops = get(URL(prefix + "capabilities"), token).getJSONArray("operations")
        val supported = (0 until ops.length()).map { ops.get(it) }.toSet()
        if ("ready" !in supported || "capabilities" !in supported) throw IOException("Missing discovery capabilities.")
        return "Connected to $service · readiness and capabilities verified"
    }

    private fun get(url: URL, token: String): JSONObject {
        val connection = url.openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 5000
            connection.readTimeout = 5000
            connection.setRequestProperty("Authorization", "Bearer $token")
            connection.setRequestProperty("Accept", "application/json")
            val status = connection.responseCode
            if (status !in setOf(200, 401, 403)) throw IOException("Discovery failed (HTTP $status).")
            val stream = (if (status == 200) connection.inputStream else connection.errorStream)
                ?: throw IOException("Empty discovery response.")
            val body = stream.use { JSONObject(String(NativeChatTransport.readBounded(it, 16384), Charsets.UTF_8)) }
            if (status != 200) {
                if (status == 401 && body.optJSONObject("error")?.optString("code") == "unauthorized")
                    throw IOException("Discovery token rejected.")
                throw IOException("Discovery access denied.")
            }
            if (body.get("version") != 1) throw IOException("Unsupported discovery version.")
            return body
        } finally { connection.disconnect() }
    }
}
