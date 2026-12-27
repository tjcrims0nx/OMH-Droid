package com.openmind.harness

import java.io.IOException
import java.net.URL
import org.json.JSONArray
import org.json.JSONObject

/** Named Gemini BYOK only. Custom OpenAI-compatible endpoints keep their original protocol. */
object GeminiWire {
    const val BASE = "https://generativelanguage.googleapis.com/v1beta"
    const val DEFAULT_MODEL = "gemini-3.5-flash-lite"
    private val modelId = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")

    fun model(value: String): String = value.trim().ifEmpty { DEFAULT_MODEL }.also {
        require(modelId.matches(it)) { "Invalid Gemini model ID." }
    }

    fun endpoint(base: String, selected: String): URL {
        require(base == BASE) { "Invalid Gemini destination." }
        return URL("$BASE/models/${model(selected)}:streamGenerateContent?alt=sse")
    }

    fun body(messages: JSONArray): JSONObject {
        require(messages.length() in 1..16)
        val contents = JSONArray()
        for (i in 0 until messages.length()) {
            val message = messages.getJSONObject(i)
            val role = when (message.getString("role")) {
                "user" -> "user"
                "assistant" -> "model"
                else -> throw IOException("Invalid conversation role.")
            }
            val text = NativeChatTransport.str(message, "content")
            contents.put(JSONObject().put("role", role).put("parts", JSONArray().put(JSONObject().put("text", text))))
        }
        return JSONObject().put("contents", contents).put("generationConfig", JSONObject().put("maxOutputTokens", 4096))
    }

    /** Propagate only candidate zero's public text, never thought parts or function calls. */
    fun chunk(frame: JSONObject): Pair<String, Boolean> {
        if (!frame.optJSONObject("promptFeedback")?.optString("blockReason").isNullOrEmpty())
            throw IOException("The provider did not complete a text response.")
        val candidates = frame.optJSONArray("candidates")
        if (candidates == null || candidates.length() == 0) {
            if (frame.has("usageMetadata")) return "" to false
            throw IOException("Invalid provider response.")
        }
        val candidate = candidates.getJSONObject(0)
        if (candidate.optInt("index", 0) != 0) throw IOException("Invalid provider response.")
        val finish = candidate.optString("finishReason")
        if (finish !in setOf("", "FINISH_REASON_UNSPECIFIED", "STOP"))
            throw IOException("The provider did not complete a text response.")
        val parts = candidate.optJSONObject("content")?.optJSONArray("parts")
        val text = StringBuilder()
        if (parts != null) for (i in 0 until parts.length()) {
            val part = parts.getJSONObject(i)
            if (part.has("thought") && part.opt("thought") !is Boolean) throw IOException("Invalid provider response.")
            if (!part.optBoolean("thought") && !part.isNull("text")) text.append(NativeChatTransport.str(part, "text"))
        }
        return text.toString() to (finish == "STOP")
    }
}
