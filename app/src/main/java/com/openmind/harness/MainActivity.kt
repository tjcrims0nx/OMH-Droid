package com.openmind.harness

import android.content.SharedPreferences
import android.os.Bundle
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class ChatMessage(val role: String, val content: String)

/**
 * Native Compose entry point. The provider, credential and network logic
 * is ported behaviour-for-behaviour from the Java Views prototype:
 * same SharedPreferences keys (no dots: "openaiurl", "openaimodel",
 * "openaikey", ...), same Keystore alias "omh-key" (AES/GCM), same
 * endpoints, headers, timeouts (15s connect / 45s read), no redirects,
 * same request/response parsing and error handling, same history format
 * (JSONArray of {role, content} stored under "history"). Existing saved
 * credentials and history keep working across the rewrite.
 */
class MainActivity : ComponentActivity() {

    lateinit var prefs: SharedPreferences

    /** Source of truth for the conversation, persisted as JSON. */
    var history = JSONArray()

    /** Compose-observable mirror of [history] for the message list. */
    val messages = mutableStateListOf<ChatMessage>()

    /** Composer text (drives the floating composer TextField). */
    var composerText by mutableStateOf("")

    /** Selected provider index: 0 = OpenAI-compatible, 1 = Anthropic. */
    var selectedProvider by mutableStateOf(0)

    /** True while a provider request is in flight (disables Send). */
    var sending by mutableStateOf(false)

    /** Which screen is showing: chat, settings, or runtime. */
    var screen by mutableStateOf("chat")

    /** Sidebar open (inline pane on tablet, slide-over drawer on phone). */
    var sidebarOpen by mutableStateOf(false)

    /** Current wave phase (0..2*PI), reported by the wave composable.
     * Used by tests to verify the 12-second loop. */
    var wavePhase by mutableStateOf(0f)

    /** Whether the wave animates. True in normal use. Tests disable it
     * except in the wave tests: a continuously animating wave prevents
     * the UI from ever idling and saturates the TCG emulator, which
     * makes the rest of the suite extremely slow. */
    var waveAnimated by mutableStateOf(true)

    /** Focus handle for the composer TextField (keyboard test). */
    val composerFocusRequester = FocusRequester()

    @Volatile var active: HttpURLConnection? = null
    @Volatile var closed = false

    val providerNames = arrayOf("OpenAI-compatible", "Anthropic")

    fun prefix(): String = if (selectedProvider == 1) "anthropic" else "openai"

    fun defaultUrl(p: String): String =
        if (p == "anthropic") "https://api.anthropic.com/v1" else "https://api.openai.com/v1"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("omh", 0)
        selectedProvider = prefs.getInt("selected", 0)
        // Sidebar open by default on tablet (matches the iPad reference);
        // closed on phone so the chat is front and center.
        sidebarOpen = resources.configuration.smallestScreenWidthDp >= 600
        try {
            history = JSONArray(prefs.getString("history", "[]"))
        } catch (e: Exception) {
            history = JSONArray()
        }
        messages.clear()
        for (i in 0 until history.length()) {
            val m = history.optJSONObject(i) ?: continue
            messages.add(ChatMessage(m.optString("role"), m.optString("content")))
        }
        setContent {
            OmhTheme {
                OmhApp(activity = this)
            }
        }
    }

    @Throws(Exception::class)
    fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore")
        ks.load(null)
        if (!ks.containsAlias("omh-key")) {
            val kg = KeyGenerator.getInstance("AES", "AndroidKeyStore")
            kg.init(
                KeyGenParameterSpec.Builder(
                    "omh-key",
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build()
            )
            kg.generateKey()
        }
        return ks.getKey("omh-key", null) as SecretKey
    }

    @Throws(Exception::class)
    fun encrypt(s: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        return Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(c.doFinal(s.toByteArray(StandardCharsets.UTF_8)), Base64.NO_WRAP)
    }

    @Throws(Exception::class)
    fun decrypt(s: String): String {
        if (s.isEmpty()) return ""
        val a = s.split(":", limit = 2)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(a[0], Base64.NO_WRAP)))
        return String(c.doFinal(Base64.decode(a[1], Base64.NO_WRAP)), StandardCharsets.UTF_8)
    }

    fun add(role: String, content: String) {
        history.put(JSONObject().put("role", role).put("content", content))
        prefs.edit().putString("history", history.toString()).apply()
        messages.add(ChatMessage(role, content))
    }

    fun clearHistory() {
        history = JSONArray()
        prefs.edit().putString("history", "[]").apply()
        messages.clear()
    }

    fun submit() {
        val s = composerText.trim()
        val p = prefix()
        val url = prefs.getString(p + "url", "") ?: ""
        val model = prefs.getString(p + "model", "") ?: ""
        if (s.isEmpty()) return
        if (url.isEmpty() || model.isEmpty()) {
            screen = "settings"
            return
        }
        val token: String
        try {
            token = decrypt(prefs.getString(p + "key", "") ?: "")
            if (token.isEmpty()) {
                screen = "settings"
                return
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Unable to access saved credentials", Toast.LENGTH_LONG).show()
            return
        }
        add("user", s)
        composerText = ""
        sending = true
        val snapshot = history.toString()
        Thread {
            var answer: String? = null
            try {
                val anth = p == "anthropic"
                val c = URL(url.trimEnd('/') + if (anth) "/messages" else "/chat/completions")
                    .openConnection() as HttpURLConnection
                active = c
                if (closed) {
                    c.disconnect()
                    return@Thread
                }
                c.instanceFollowRedirects = false
                c.connectTimeout = 15000
                c.readTimeout = 45000
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                if (anth) {
                    c.setRequestProperty("x-api-key", token)
                    c.setRequestProperty("anthropic-version", "2023-06-01")
                } else {
                    c.setRequestProperty("Authorization", "Bearer $token")
                }
                val body = JSONObject().put("model", model).put("messages", JSONArray(snapshot))
                if (anth) body.put("max_tokens", 2048)
                c.outputStream.use { out ->
                    out.write(body.toString().toByteArray(StandardCharsets.UTF_8))
                }
                if (c.responseCode / 100 != 2) throw IOException()
                val bytes = ByteArrayOutputStream()
                c.inputStream.use { input ->
                    val buf = ByteArray(4096)
                    var n: Int
                    while (input.read(buf).also { n = it } != -1) {
                        if (bytes.size() + n > 2000000) throw IOException()
                        bytes.write(buf, 0, n)
                    }
                }
                val result = JSONObject(String(bytes.toByteArray(), StandardCharsets.UTF_8))
                answer = if (anth) {
                    result.getJSONArray("content").getJSONObject(0).getString("text")
                } else {
                    result.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
                }
            } catch (e: Exception) {
                // Ignored — a null answer is reported as a failed request below.
            } finally {
                active?.disconnect()
                active = null
            }
            val response = answer
            runOnUiThread {
                if (closed) return@runOnUiThread
                sending = false
                if (response == null) {
                    Toast.makeText(this, "Request failed. Check provider settings.", Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                add("assistant", response)
            }
        }.start()
    }

    override fun onDestroy() {
        closed = true
        active?.disconnect()
        super.onDestroy()
    }
}
