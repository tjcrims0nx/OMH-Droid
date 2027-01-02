package com.openmind.harness

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.text.InputType
import android.util.Base64
import android.view.Gravity
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.io.IOException
import java.security.KeyStore
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

class MainActivity : Activity() {
    private val purple = 0xffb77aff.toInt()
    private val bg = 0xff100d16.toInt()
    lateinit var prefs: SharedPreferences
    private var selectedProvider = 0
    @JvmField var busy = false
    @JvmField var history = JSONArray()
    @JvmField var phase = "idle"

    @Volatile private var closed = false
    private val names = PersonalProviders.all.map { it.label }
    private var screen: NativeChatScreen? = null
    private var request: NativeChatTransport? = null
    private var composerCatalog: AlertDialog? = null
    private var modelPicker: ProviderModelPicker? = null
    private var pairing: NativeChatTransport? = null
    private var runtimeProviders = JSONArray()
    private var partial = ""
    private var generation = 0
    private var pickerGeneration = -1
    private var attachmentGeneration = 0
    private var readingAttachment = false
    private var restored = false
    private var currentDeltas: StringBuilder? = null
    private val attachments = mutableListOf<ChatAttachment>()
    private var chats = JSONArray()
    private var currentChat = 0
    private var status = ""
    private data class WorkspaceRoute(val chat: Int, val selected: Int, val recipient: String, val generation: Int, val attachments: Int, val accountRevision: Long)
    private var workspaceLaunch: WorkspaceRoute? = null
    private var accountRevision = 0L
    private var activeWorkspaceSource = false
    private val accountObserver = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || PersonalProviders.all.any { key in setOf(it.prefix + "key", it.prefix + "url", it.prefix + "model") }) accountRevision++
    }


    private fun dp(x: Int) = (x * resources.displayMetrics.density).toInt()
    private fun text(value: String, size: Int) = TextView(this).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(Color.WHITE)
    }
    private fun personalProvider() = PersonalProviders.all.getOrNull(selectedProvider)
    fun prefix(): String = requireNotNull(personalProvider()).prefix

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        prefs = getSharedPreferences("omh", MODE_PRIVATE)
        prefs.registerOnSharedPreferenceChangeListener(accountObserver)
        showOpenUi()
    }

    private fun savedPersonalIndex(): Int {
        val savedId = prefs.getString("selectedPersonalId", null)
        // Before named presets, only 0 and 1 were persisted as personal slots.
        return if (savedId == null) prefs.getInt("selected", 0).coerceIn(0, 1)
        else PersonalProviders.all.indexOfFirst { it.id == savedId }.coerceAtLeast(0)
    }

    private fun restoreWorkspace() {
        selectedProvider = savedPersonalIndex()
        restoreChats()
        try {
            runtimeProviders = JSONArray(prefs.getString("pairedCatalog", "[]"))
            val saved = prefs.getString("selectedRuntimeId", "")
            for (i in 0 until runtimeProviders.length()) {
                if (saved == runtimeProviders.getJSONObject(i).getString("id")) selectedProvider = i + names.size
            }
        } catch (_: JSONException) {
            runtimeProviders = JSONArray()
            selectedProvider = savedPersonalIndex()
        }
    }

    fun selectProvider(index: Int) {
        if (busy || index !in 0 until names.size + runtimeProviders.length()) return
        if (index != selectedProvider) {
            composerCatalog?.dismiss(); composerCatalog = null
            modelPicker?.close(); modelPicker = null
            clearAttachments()
        }
        selectedProvider = index
        prefs.edit().putInt("selected", if (index < names.size) index else 0)
            .putString("selectedPersonalId", personalProvider()?.id)
            .putString("selectedRuntimeId", if (isRuntime()) runtimeProvider().optString("id") else "")
            .apply()
        publish(false)
    }

    private fun showOpenUi() {
        val host = FrameLayout(this).apply { setBackgroundColor(0xff100d17.toInt()) }
        host.setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val padding = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                view.setPadding(padding.left, padding.top, padding.right, padding.bottom)
            }
            insets
        }
        try {
            val opening = NativeChatScreen(this, ::handleNativeCommand)
            screen = opening
            host.addView(opening.view(), FrameLayout.LayoutParams(-1, -1))
            setContentView(host)
            host.requestApplyInsets()
            if (restored) {
                publish(false)
                return
            }
            // Show the real local startup panel while saved state is restored.
            host.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    if (host.viewTreeObserver.isAlive) host.viewTreeObserver.removeOnPreDrawListener(this)
                    host.post {
                        if (!closed && screen === opening) {
                            restoreWorkspace()
                            restored = true
                            publish(false)
                        }
                    }
                    return true
                }
            })
        } catch (_: RuntimeException) { showOpenUiFailure() }
    }

    fun showOpenUiFailure() {
        if (closed) return
        screen = null
        val error = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(24), dp(24), dp(24))
            installCanonicalStage()
            addView(this@MainActivity.text("OpenUI unavailable. Your saved chats are unchanged.", 18))
            addView(Button(this@MainActivity).apply {
                text = "Retry OpenUI"
                setTextColor(purple)
                setOnClickListener { showOpenUi() }
            })
        }
        setContentView(error)
    }

    private fun showSettings() {
        AlertDialog.Builder(this).setTitle("Settings")
            .setItems(arrayOf("Provider settings", "MCP evidence", "Open paired workspace", "Pair native chat runtime", "Runtime discovery", "Open Termux", "Saved profiles")) { _, item ->
                when (item) {
                    0 -> if (isRuntime()) pairRuntime() else configure()
                    1 -> startActivity(Intent(this, McpEvidenceActivity::class.java))
                    2 -> openLiveDashboard()
                    3 -> pairRuntime()
                    4 -> checkRuntime()
                    5 -> TermuxHandoff.offer(this)
                    6 -> savedProfiles()
                }
            }.show().withCanonicalStage()
    }

    private fun savedProfiles() {
        if (busy) return
        val configured = PersonalProviders.all.indices.filter { index ->
            val account = PersonalProviders.all[index]
            pref(account.prefix + "key").isNotEmpty() && account.configuredBase(pref(account.prefix + "url")).isNotEmpty()
        }
        val dialog = AlertDialog.Builder(this).setTitle("Saved profiles").setNegativeButton("Cancel", null)
        if (configured.isEmpty()) dialog.setMessage("Choose a provider and save its key in Provider settings.")
        else dialog.setSingleChoiceItems(configured.map { index ->
            val account = PersonalProviders.all[index]
            account.label + " · " + pref(account.prefix + "model").ifBlank { "Choose model" }
        }.toTypedArray(), configured.indexOf(selectedProvider)) { modal, position ->
            modal.dismiss()
            selectProvider(configured[position])
        }
        dialog.show().withCanonicalStage()
    }

    private fun searchChats() {
        if (busy) return
        val panel = form()
        val search = field(panel, "Search messages", "").apply { setSingleLine() }
        val hint = text("Hold a chat to pin or unpin it.", 14)
        panel.addView(hint)
        val list = android.widget.ListView(this)
        panel.addView(list, LinearLayout.LayoutParams(-1, dp(268)))
        val dialog = AlertDialog.Builder(this).setTitle("Chat history").setView(panel)
            .setNegativeButton("Close", null).show().withCanonicalStage()
        fun update() {
            val pinned = prefs.getStringSet("pinnedChats", emptySet()).orEmpty().toMutableSet()
            val matches = WorkspaceChoices.chats(chats, pinned, search.text.toString())
            hint.text = if (matches.isEmpty()) "No matching chats" else "Hold a chat to pin or unpin it."
            list.adapter = android.widget.ArrayAdapter(this, android.R.layout.simple_list_item_1, matches.map {
                val first = chats.optJSONArray(it)?.optJSONObject(0)?.optString("content").orEmpty()
                (if (it.toString() in pinned) "★ " else "") + first.trim().take(80).ifEmpty { "Untitled chat" }
            })
            list.setOnItemClickListener { _, _, index, _ ->
                dialog.dismiss()
                selectChat(matches[index])
            }
            list.setOnItemLongClickListener { _, _, index, _ ->
                val id = matches[index].toString()
                if (!pinned.add(id)) pinned.remove(id)
                prefs.edit().putStringSet("pinnedChats", pinned).apply()
                update()
                true
            }
        }
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = update()
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        update()
    }

    private fun restoreChats() {
        chats = try { JSONArray(prefs.getString("nativeChatThreads", "[]")) } catch (_: JSONException) { JSONArray() }
        currentChat = prefs.getInt("nativeActiveChat", 0).coerceIn(0, maxOf(0, chats.length() - 1))
        val restoredHistory = chats.optJSONArray(currentChat)
        if (restoredHistory != null) {
            history = restoredHistory
        } else {
            history = try { JSONArray(prefs.getString("history", "[]")) } catch (_: JSONException) { JSONArray() }
            chats = JSONArray().put(history)
            currentChat = 0
        }
    }

    // Workspace source and derived output are current-session display only, not persisted.
    private fun persistable(source: JSONArray): JSONArray = JSONArray().apply {
        for (i in 0 until source.length()) {
            val message = source.optJSONObject(i) ?: continue
            if (!message.optBoolean("workspaceLocalOnly")) put(message)
        }
    }
    private fun saveChats() {
        val savedThreads = JSONArray()
        for (i in 0 until chats.length()) savedThreads.put(persistable(chats.optJSONArray(i) ?: JSONArray()))
        prefs.edit().putString("history", persistable(history).toString()).putString("nativeChatThreads", savedThreads.toString())
            .putInt("nativeActiveChat", currentChat).apply()
    }

    private fun resetChatPresentation() {
        status = ""
        partial = ""
        phase = "idle"
        clearAttachments()
    }

    private fun selectChat(index: Int) {
        val target = chats.optJSONArray(index) ?: return
        if (busy || index == currentChat) return
        currentChat = index
        history = target
        resetChatPresentation()
        saveChats()
        publish(true)
    }

    private fun newChat() {
        if (busy) return
        if (history.length() > 0) {
            history = JSONArray()
            currentChat = chats.length()
            chats.put(history)
            saveChats()
        }
        resetChatPresentation()
        publish(true)
    }

    private fun isRuntime() = selectedProvider - names.size in 0 until runtimeProviders.length()
    private fun runtimeProvider(): JSONObject = runtimeProviders.getJSONObject(selectedProvider - names.size)

    // Pure routing computation shared with existing transport; no account data is decrypted here.
    private fun workspaceDestination(): String? {
        val provider = personalProvider() ?: return null
        if (isRuntime() || !prefs.contains(provider.prefix + "key")) return null
        val model = pref(provider.prefix + "model")
        if (!ProviderModels.modelId.matches(model)) return null
        val root = provider.configuredBase(pref(provider.prefix + "url"))
        return try {
            val endpoint = if (provider.id == "gemini") GeminiWire.endpoint(root, model)
                else NativeChatTransport.personalEndpoint(root, provider.anthropic, false)
            if (endpoint.protocol != "https") null
            else provider.label + " · " + model + "\n" + endpoint.toURI().toASCIIString()
        } catch (_: Exception) { null }
    }
    private fun workspaceRecipient() = workspaceDestination() ?: "Configure a personal HTTPS provider and model before sharing"
    private fun canShareWorkspace() = workspaceDestination() != null
    private fun workspaceRoute() = WorkspaceRoute(currentChat, selectedProvider, workspaceRecipient(), generation, attachmentGeneration, accountRevision)
    private fun openLocalWorkspace() {
        if (busy || readingAttachment || workspaceLaunch != null) return
        val route = workspaceRoute()
        workspaceLaunch = route
        try {
            startActivityForResult(Intent(this, LocalWorkspaceActivity::class.java)
                .putExtra(LocalWorkspaceActivity.EXTRA_DESTINATION, route.recipient)
                .putExtra(LocalWorkspaceActivity.EXTRA_SHARE_ALLOWED, canShareWorkspace()), PICK_WORKSPACE)
        } catch (_: ActivityNotFoundException) { workspaceLaunch = null; status = "Local workspace unavailable."; publish(false) }
    }

    fun handleNativeCommand(type: String?, payload: JSONObject?) {
        if (closed || type == null) return
        val index = payload?.optInt("index", -1) ?: -1
        when (type) {
            "state" -> publish(false)
            "settings" -> showSettings()
            "localWorkspace" -> openLocalWorkspace()
            "labWorkspace" -> if (!busy) startActivity(Intent(this, McpEvidenceActivity::class.java)
                .putExtra(McpEvidenceActivity.EXTRA_LAB_ONLY, true))
            "runtime" -> checkRuntime()
            "pair" -> pairRuntime()
            "newChat" -> newChat()
            "chat" -> selectChat(index)
            "searchChats" -> searchChats()
            "provider" -> selectProvider(index)
            "chooseModel" -> chooseModel()
            "send" -> payload?.let { submit(it.optString("text", "")) }
            "stop" -> cancelRequest()
            "pickAttachment" -> pickAttachment()
            "removeAttachment" -> if (!busy && index in attachments.indices) {
                attachments.removeAt(index); publish(false)
            }
        }
    }

    private fun publish(clearDraft: Boolean) {
        val view = screen ?: return
        try {
            val titles = JSONArray()
            for (i in 0 until chats.length()) {
                val title = chats.optJSONArray(i)?.optJSONObject(0)?.optString("content", "")?.trim().orEmpty()
                titles.put(if (title.length > 54) title.take(54) + "…" else title)
            }
            val providerNames = JSONArray(names)
            for (i in 0 until runtimeProviders.length()) {
                providerNames.put("Harness · " + runtimeProviders.getJSONObject(i).getString("label"))
            }
            val files = JSONArray(attachments.map { it.name })
            val visibleModel = if (isRuntime()) ProviderModels.runtimeCaption(runtimeProvider())
                else personalProvider()?.let { pref(it.prefix + "model") }.orEmpty()
            view.render(JSONObject().put("providers", providerNames).put("activeModel", visibleModel).put("runtimeSelected", isRuntime())
                .put("attachments", files)
                .put("attachmentsAllowed", isRuntime() && !readingAttachment && !busy)
                .put("partial", partial).put("phase", phase).put("selected", maxOf(0, selectedProvider))
                .put("messages", history).put("chats", titles).put("activeChat", currentChat)
                .put("busy", busy).put("status", status).put("clearDraft", clearDraft))
        } catch (_: JSONException) { /* Outbound values are local primitives. */ }
    }

    private fun form() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), 0, dp(20), 0)
    }

    private fun field(form: LinearLayout, label: String, value: String?) = EditText(this).apply {
        hint = label
        setText(value)
        form.addView(this)
    }

    private fun secretField(form: LinearLayout, label: String) = field(form, label, "").apply {
        setSingleLine(true)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        // setSingleLine installs a line transformation; the credential mask must be last.
        transformationMethod = android.text.method.PasswordTransformationMethod.getInstance()
        isSaveEnabled = false
        importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO
        imeOptions = imeOptions or android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
    }

    /** A runtime token belongs only to the address for which it was entered. */
    private fun scopedRuntimeToken(form: LinearLayout, address: EditText, label: String): EditText {
        val token = secretField(form, label)
        address.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                token.text.clear()
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        return token
    }

    private fun openLiveDashboard() {
        val form = form()
        val address = field(form, "Dashboard URL", prefs.getString("liveDashboardUrl", "")).apply {
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        val dialog = AlertDialog.Builder(this).setTitle("Connect to live dashboard").setView(form)
            .setNegativeButton("Cancel", null).setPositiveButton("Open", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                try {
                    val url = LiveDashboardActivity.address(address.text.toString())
                    prefs.edit().putString("liveDashboardUrl", url.toASCIIString()).apply()
                    dialog.dismiss()
                    startActivity(Intent(this, LiveDashboardActivity::class.java).putExtra("address", url.toASCIIString()))
                } catch (_: IllegalArgumentException) { address.error = "Enter a local loopback or HTTPS dashboard URL." }
            }
        }
        dialog.show()
        dialog.withCanonicalStage()
    }

    private fun checkRuntime() {
        val form = form()
        val address = field(form, "HTTPS runtime address", "")
        val credential = scopedRuntimeToken(form, address, "Discovery token")
        val result = text("", 14)
        form.addView(result)
        val dialog = AlertDialog.Builder(this).setTitle("Runtime discovery").setView(form)
            .setNegativeButton("Close", null).setPositiveButton("Check", null).create()
        dialog.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        dialog.setOnDismissListener { credential.text.clear() }
        dialog.setOnShowListener {
            val submit = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            submit.setOnClickListener {
                val base = address.text.toString()
                val token = credential.text.toString()
                address.isEnabled = false
                credential.isEnabled = false
                submit.isEnabled = false
                result.text = "Checking runtime…"
                Thread({
                    val outcome = try { RuntimeDiscovery.check(base, token) }
                    catch (_: Exception) { "Discovery check failed. Verify the address, discovery token and runtime availability." }
                    runOnUiThread {
                        if (!closed && dialog.isShowing) {
                            result.text = outcome
                            address.isEnabled = true
                            credential.isEnabled = true
                            submit.isEnabled = true
                        }
                    }
                }, "omh-discovery").start()
            }
        }
        dialog.show()
        dialog.withCanonicalStage()
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!store.containsAlias("omh-key")) {
            val generator = KeyGenerator.getInstance("AES", "AndroidKeyStore")
            generator.init(KeyGenParameterSpec.Builder("omh-key", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build())
            generator.generateKey()
        }
        return store.getKey("omh-key", null) as SecretKey
    }

    @Throws(Exception::class)
    fun encrypt(value: String): String = Cipher.getInstance("AES/GCM/NoPadding").let {
        it.init(Cipher.ENCRYPT_MODE, key())
        Base64.encodeToString(it.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(it.doFinal(value.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }

    @Throws(Exception::class)
    fun decrypt(value: String): String {
        if (value.isEmpty()) return ""
        val parts = value.split(':', limit = 2)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)))
        return String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), Charsets.UTF_8)
    }

    private fun chooseModel() {
        if (closed || busy || readingAttachment || composerCatalog?.isShowing == true) return
        val provider = personalProvider() ?: return
        val prefix = provider.prefix
        val root = provider.configuredBase(pref(prefix + "url"))
        val sealedKey = pref(prefix + "key")
        val destination = ProviderModels.Destination.resolve(provider, root)
        if (destination == null || root.isEmpty() || sealedKey.isEmpty()) { configure(); return }
        val key = try { decrypt(sealedKey) } catch (_: Exception) {
            status = "Unable to access saved credentials."; publish(false); return
        }
        val content = form()
        val search = field(content, "Filter models", "").apply { setSingleLine() }
        val notice = TextView(this).apply { text = "Loading models…" }
        content.addView(notice)
        val list = android.widget.ListView(this)
        content.addView(list, LinearLayout.LayoutParams(-1, dp(224)))
        val modal = AlertDialog.Builder(this)
            .setTitle(provider.label + " · " + destination.target(null).authority)
            .setView(content).setNegativeButton("Cancel", null)
            .setNeutralButton("Settings") { _, _ -> configure() }.create()
        val call = ProviderModels.Call()
        composerCatalog = modal
        fun current() = !closed && !isFinishing && !isDestroyed && composerCatalog === modal &&
            modal.isShowing && !busy && personalProvider() == provider &&
            pref(prefix + "key") == sealedKey && pref(prefix + "url") == root
        modal.setOnDismissListener {
            call.cancel()
            if (composerCatalog === modal) composerCatalog = null
        }
        modal.show()
        modal.withCanonicalStage()
        Thread({
            val result = try { call.run(destination, key) } catch (_: Exception) { null }
            runOnUiThread {
                if (!current()) return@runOnUiThread
                if (result == null || result.ids.isEmpty()) {
                    notice.text = "No catalog available. Check the key or enter a model ID in Settings."
                    return@runOnUiThread
                }
                fun filter() {
                    val query = search.text.toString().trim()
                    val favorites = prefs.getStringSet(prefix + "favorites", emptySet()).orEmpty().toMutableSet()
                    val recent = WorkspaceChoices.recent(pref(prefix + "recent"))
                    val matches = WorkspaceChoices.models(result.ids, favorites, recent, query)
                    notice.text = (if (result.partial) "Partial list · " else "") + matches.size + " matches · Hold to favorite"
                    list.adapter = object : android.widget.ArrayAdapter<String>(this, android.R.layout.simple_list_item_single_choice, matches) {
                        override fun getView(position: Int, view: android.view.View?, parent: android.view.ViewGroup): android.view.View {
                            val row = super.getView(position, view, parent) as TextView
                            val id = matches[position]
                            val icon = when (id) {
                                in favorites -> android.R.drawable.btn_star_big_on
                                in recent -> android.R.drawable.ic_menu_recent_history
                                else -> 0
                            }
                            row.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0)
                            row.compoundDrawablePadding = dp(8)
                            row.contentDescription = when (id) {
                                in favorites -> "Favorite, $id"
                                in recent -> "Recent, $id"
                                else -> id
                            }
                            return row
                        }
                    }
                    list.choiceMode = android.widget.ListView.CHOICE_MODE_SINGLE
                    val selected = matches.indexOf(pref(prefix + "model"))
                    if (selected >= 0) list.setItemChecked(selected, true)
                    list.setOnItemLongClickListener { _, _, position, _ ->
                        if (current() && position in matches.indices) {
                            val id = matches[position]
                            if (!favorites.add(id)) favorites.remove(id)
                            prefs.edit().putStringSet(prefix + "favorites", favorites).apply()
                            filter()
                        }
                        true
                    }
                    list.setOnItemClickListener { _, _, position, _ ->
                        if (current() && position in matches.indices) {
                            prefs.edit().putString(prefix + "model", matches[position])
                                .putString(prefix + "recent", WorkspaceChoices.select(recent, matches[position])).apply()
                            publish(false)
                        }
                        modal.dismiss()
                    }
                }
                search.addTextChangedListener(object : android.text.TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { filter() }
                    override fun afterTextChanged(s: android.text.Editable?) {}
                })
                filter()
            }
        }, "omh-composer-catalog").start()
    }

    fun configure(): AlertDialog? {
        if (busy) return null
        val provider = personalProvider() ?: return null
        val prefix = provider.prefix
        val form = form()
        val fixedBase = provider.fixedBase
        val url = if (fixedBase == null) {
            field(form, "HTTPS base URL", prefs.getString(prefix + "url", provider.defaultBase))
        } else {
            form.addView(text("API destination", 14))
            form.addView(text(fixedBase, 15))
            when (provider.id) {
                "gemini" -> {
                    val note = if (pref(prefix + "url").isNotEmpty() && pref(prefix + "url") != fixedBase)
                        "Re-enter your Gemini key to use Google’s native API. Your saved model is shown below."
                    else "Uses Google’s native Gemini API. Leave the model blank to use " + GeminiWire.DEFAULT_MODEL + "."
                    form.addView(text(note, 14))
                }
                "qwen" -> form.addView(text("Singapore endpoint. For another region or workspace, configure OpenAI-compatible instead.", 14))
                "kimi" -> form.addView(text("International endpoint. For another region, configure OpenAI-compatible instead.", 14))
            }
            null
        }
        val nativeGemini = provider.id == "gemini"
        form.addView(text("Models · " + provider.label, 18))
        val model = field(form, "Model ID", pref(prefix + "model").ifEmpty { if (nativeGemini) GeminiWire.DEFAULT_MODEL else "" })
        val token = secretField(form, if (prefs.contains(prefix + "key") && (!nativeGemini || pref(prefix + "url") == fixedBase)) "API key (saved)" else "API key")
        form.addView(text("Use the exact API model ID for your account. Send includes recent messages from this chat.", 14))
        val retry = if (nativeGemini) android.widget.CheckBox(this).apply {
            text = "Retry once if Gemini is temporarily unavailable (503). This sends another request."
            isChecked = prefs.getBoolean(prefix + "retry503", false)
            form.addView(this)
        } else null
        val scroll = android.widget.ScrollView(this).apply { addView(form) }
        val title = if (fixedBase == null) "Provider settings" else "${provider.label} settings"
        val dialog = AlertDialog.Builder(this).setTitle(title).setView(scroll)
            .setNegativeButton("Cancel", null)
            .setNeutralButton("Remove") { _, _ ->
                prefs.edit().remove(prefix + "url").remove(prefix + "model").remove(prefix + "key").remove(prefix + "retry503")
                    .remove(prefix + "favorites").remove(prefix + "recent").apply()
                publish(false)
            }.setPositiveButton("Save", null).create()
        modelPicker?.close()
        val picker = ProviderModelPicker(this, form, provider, url, model, token, dialog) { destination ->
            if (destination == pref(prefix + "url")) decrypt(pref(prefix + "key")) else ""
        }
        modelPicker = picker
        dialog.setOnDismissListener {
            picker.close()
            if (modelPicker === picker) modelPicker = null
        }
        dialog.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (closed || personalProvider()?.id != provider.id) {
                dialog.dismiss()
                return@setOnClickListener
            }
            try {
                val endpoint = fixedBase ?: NativeChatTransport.address(requireNotNull(url).text.toString(), false, BuildConfig.DEBUG).toString()
                val selectedModel = if (nativeGemini) GeminiWire.model(model.text.toString()) else model.text.toString().trim()
                require(model.length() <= 256)
                if (token.length() == 0) require(prefs.contains(prefix + "key") && pref(prefix + "url") == endpoint)
                val edit = prefs.edit().putString(prefix + "url", endpoint).putString(prefix + "model", selectedModel)
                if (retry != null) edit.putBoolean(prefix + "retry503", retry.isChecked)
                if (token.length() > 0) {
                    edit.putString(prefix + "key", encrypt(token.text.toString()))
                        .remove(prefix + "favorites").remove(prefix + "recent")
                }
                check(edit.commit())
                publish(false)
                dialog.dismiss()
            } catch (_: Exception) {
                if (url != null) url.error = "Enter a valid HTTPS URL and model; re-enter the key when changing the URL"
                else model.error = "Enter your API model ID and a key for this provider."
            }
        }
        dialog.withCanonicalStage()
        return dialog
    }

    private fun pref(name: String) = prefs.getString(name, "").orEmpty()

    private fun pairRuntime() {
        if (busy || closed) return
        val form = form()
        val previous = pref("pairedOrigin")
        val address = field(form, "Trusted HTTPS origin", previous).apply {
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        val credential = scopedRuntimeToken(form, address,
            if (previous.isEmpty()) "Runtime access token" else "Runtime access token (saved)")
        val result = text("Connect only to your own trusted Harness. Provider keys stay separate.", 14)
        form.addView(result)
        val dialog = AlertDialog.Builder(this).setTitle("Pair native chat runtime").setView(form)
            .setNegativeButton("Cancel", null)
            .setNeutralButton("Disconnect") { _, _ ->
                prefs.edit().remove("pairedOrigin").remove("pairedSecret").remove("pairedCatalog").remove("selectedRuntimeId").apply()
                runtimeProviders = JSONArray()
                clearAttachments()
                selectProvider(0)
            }.setPositiveButton("Connect", null).create()
        dialog.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        dialog.setOnDismissListener {
            credential.text.clear()
            pairing?.cancel()
            pairing = null
        }
        dialog.setOnShowListener {
            val connect = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            fun formEnabled(enabled: Boolean) {
                connect.isEnabled = enabled
                address.isEnabled = enabled
                credential.isEnabled = enabled
            }
            connect.setOnClickListener onConnect@{
                val root: String
                val token: String
                val encrypted: String
                try {
                    root = NativeChatTransport.address(address.text.toString(), true, false).toASCIIString()
                    token = when {
                        credential.length() > 0 -> credential.text.toString()
                        root == previous -> decrypt(pref("pairedSecret"))
                        else -> ""
                    }
                    require(token.matches(Regex("[A-Za-z0-9_-]{32,128}")))
                    encrypted = encrypt(token)
                } catch (_: Exception) {
                    result.text = "Enter the root HTTPS address and its runtime token. Changing hosts requires a new token."
                    return@onConnect
                }
                val run = NativeChatTransport()
                pairing = run
                formEnabled(false)
                result.text = "Checking available models…"
                Thread({
                    try {
                        val catalog = run.catalog(root, token)
                        runOnUiThread publishCatalog@{
                            if (closed || pairing !== run || !dialog.isShowing) return@publishCatalog
                            if (catalog.length() == 0) {
                                result.text = "No models are configured on this runtime."
                                formEnabled(true)
                                return@publishCatalog
                            }
                            val saved = prefs.edit().putString("pairedOrigin", root).putString("pairedSecret", encrypted)
                                .putString("pairedCatalog", catalog.toString()).commit()
                            if (!saved) {
                                result.text = "Could not save this pairing."
                                formEnabled(true)
                                return@publishCatalog
                            }
                            clearAttachments()
                            runtimeProviders = catalog
                            pairing = null
                            selectProvider(names.size)
                            dialog.dismiss()
                        }
                    } catch (_: Exception) {
                        runOnUiThread {
                            if (!closed && pairing === run && dialog.isShowing) {
                                result.text = "Could not verify the HTTPS runtime and its catalog."
                                formEnabled(true)
                            }
                        }
                    }
                }, "omh-pair").start()
            }
        }
        dialog.show()
        dialog.withCanonicalStage()
    }

    private fun clearAttachments() {
        attachments.clear()
        attachmentGeneration++
        readingAttachment = false
    }

    private fun pickAttachment() {
        if (busy || readingAttachment) return
        if (screen?.hasWorkspaceSourceDraft() == true) { status = "Send or clear your selected source draft before attaching files."; publish(false); return }
        if (!isRuntime()) {
            status = "Files require a paired Harness runtime. Personal model endpoints are text-only."
            publish(false)
            return
        }
        if (attachments.size >= 8) {
            status = "Maximum 8 files per message."
            publish(false)
            return
        }
        pickerGeneration = attachmentGeneration
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("text/*", "application/pdf", "image/png", "image/jpeg", "image/gif", "image/webp"))
        try { startActivityForResult(intent, PICK_ATTACHMENT) }
        catch (_: ActivityNotFoundException) { status = "No document picker is available."; publish(false) }
    }

    @Deprecated("Uses the platform document picker for the existing native activity.")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        if (code == PICK_WORKSPACE) {
            val launch = workspaceLaunch
            workspaceLaunch = null
            val text = data?.getStringExtra(LocalWorkspaceActivity.EXTRA_SNIPPET)
            if (result == RESULT_OK && launch != null && launch == workspaceRoute() && canShareWorkspace() && !busy && !closed &&
                !readingAttachment && attachments.isEmpty() && text != null && text.length <= 5000 &&
                data?.data == null && data?.clipData == null) {
                try {
                    LocalWorkspaceReview.validateShareText(text)
                    if (screen?.stageWorkspaceSelection(text) == true) {
                        status = "Selected source stays in the draft until you confirm Send."
                        publish(false)
                        return
                    }
                } catch (_: IOException) { }
            }
            if (result == RESULT_OK) { status = "Source not staged. Return to the same idle chat with an empty draft."; publish(false) }
            return
        }
        if (code != PICK_ATTACHMENT || result != RESULT_OK || pickerGeneration != attachmentGeneration || !isRuntime() || busy) return
        val uri = data?.data ?: return
        if (uri.scheme != "content") return
        val gen = attachmentGeneration
        readingAttachment = true
        publish(false)
        val remaining = NativeChatTransport.MAX_BYTES - attachments.sumOf { it.bytes.size }
        val provider = runtimeProvider().optString("id")
        Thread({
            try {
                val name = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                }
                val mediaType = contentResolver.getType(uri)
                val entry = contentResolver.openInputStream(uri)?.use {
                    ChatAttachment(name, mediaType, NativeChatTransport.readBounded(it, remaining))
                } ?: throw IOException()
                if (!entry.supports(provider)) throw IOException()
                runOnUiThread {
                    if (!closed && attachmentGeneration == gen) {
                        readingAttachment = false
                        attachments.add(entry)
                        status = "File staged locally. Nothing is sent until you confirm Send."
                        publish(false)
                    }
                }
            } catch (_: Exception) {
                runOnUiThread {
                    if (!closed && attachmentGeneration == gen) {
                        readingAttachment = false
                        status = "Cannot attach this file. Check its type, size and selected model."
                        publish(false)
                    }
                }
            }
        }, "omh-file").start()
    }

    fun submit(message: String) {
        val workspaceDraft = screen?.hasWorkspaceSourceDraft() == true
        val prompt = if (workspaceDraft) message else message.trim()
        if (busy || readingAttachment || prompt.isEmpty() && attachments.isEmpty()) return
        if (workspaceDraft) {
            if (!canShareWorkspace()) { status = "Choose a configured personal HTTPS provider and model before sharing source."; publish(false); return }
            try { LocalWorkspaceReview.validateShareText(prompt) } catch (_: IOException) {
                status = "Source draft contains unsupported text."; publish(false); return
            }
            if (attachments.isNotEmpty() || prompt.length > 8000) { status = "Send source without attachments and within the message limit."; publish(false); return }
            val target = workspaceRoute()
            AlertDialog.Builder(this).setTitle("Send selected workspace source?")
                .setMessage("Only this confirmed message will be sent to:\n" + target.recipient + "\n\nReview the draft and recipient before sharing. This turn is visible for this session only, is not saved to chat history, and is not automatically forwarded in later requests.\n\n" + prompt)
                .setNegativeButton("Cancel", null).setPositiveButton("Send") { _, _ ->
                    if (!closed && !busy && !readingAttachment && canShareWorkspace() && attachments.isEmpty() && target == workspaceRoute() &&
                        screen?.matchesWorkspaceSourceDraft(message) == true) startRequest(prompt, workspaceSource = true)
                }.show().withCanonicalStage()
            return
        }
        if (attachments.isEmpty()) startRequest(prompt) else {
            if (!isRuntime()) return
            val note = StringBuilder("Send the following files to ").append(pref("pairedOrigin"))
                .append(" and its ").append(runtimeProvider().optString("label")).append(" model?\n")
            for (file in attachments) note.append('\n').append(file.name)
            AlertDialog.Builder(this).setTitle("Send attached files?").setMessage(note)
                .setNegativeButton("Cancel", null).setPositiveButton("Send") { _, _ -> startRequest(prompt) }.show().withCanonicalStage()
        }
    }

    private fun startRequest(prompt: String, workspaceSource: Boolean = false) {
        if (busy || closed || readingAttachment || workspaceSource && !canShareWorkspace()) return
        val runtime = isRuntime()
        val provider = personalProvider()
        if (!runtime && provider == null) return
        val anthropic = provider?.anthropic == true
        val prefix = provider?.prefix.orEmpty()
        val root = if (runtime) pref("pairedOrigin") else provider!!.configuredBase(pref(prefix + "url"))
        val model = if (runtime) runtimeProvider().optString("id") else pref(prefix + "model")
        val token = try { decrypt(pref(if (runtime) "pairedSecret" else prefix + "key")) }
        catch (_: Exception) { status = "Unable to access saved credentials."; publish(false); return }
        if (root.isEmpty() || model.isEmpty() || token.isEmpty()) {
            if (runtime) pairRuntime() else if (root.isNotEmpty() && token.isNotEmpty()) chooseModel() else configure()
            return
        }
        val retryGemini = !workspaceSource && !runtime && provider?.id == "gemini" && prefs.getBoolean(prefix + "retry503", false)
        val files = attachments.isNotEmpty()
        val body = try {
            if (files && !runtime) throw IOException()
            val wire = messagesFor(if (workspaceSource) JSONArray() else history, prompt, attachments, runtime)
            val turn = JSONObject().put("role", "user").put("content", prompt)
            if (workspaceSource) turn.put("workspaceLocalOnly", true)
            if (files) turn.put("fileNames", JSONArray(attachments.map { it.name })).put("omittedFiles", true)
            history.put(turn)
            saveChats()
            wire
        } catch (_: Exception) {
            status = "Message or attachments exceed the selected model's supported limits."
            publish(false)
            return
        }

        activeWorkspaceSource = workspaceSource
        val id = ++generation
        val run = NativeChatTransport()
        request = run
        busy = true
        phase = "waiting"
        status = ""
        partial = ""
        clearAttachments()
        publish(true)
        val ui = Handler(Looper.getMainLooper())
        val text = StringBuilder()
        currentDeltas = text
        val scheduled = AtomicBoolean()
        val sink = NativeChatTransport.Sink { delta ->
            synchronized(text) { text.append(delta) }
            if (scheduled.compareAndSet(false, true)) ui.postDelayed({
                scheduled.set(false)
                if (!closed && id == generation) {
                    partial = synchronized(text) { text.toString() }
                    phase = "responding"
                    publish(false)
                }
            }, 26)
        }
        Thread({
            try {
                val answer = if (runtime) run.runtime(root, token, model, body, files, sink)
                    else if (provider?.id == "gemini") run.gemini(root, token, model, body, retryGemini, sink)
                    else run.personal(root, anthropic, token, model, body, BuildConfig.DEBUG, sink)
                ui.post {
                    if (!closed && id == generation) {
                        finishRequest()
                        partial = ""
                        phase = "completed"
                        status = ""
                        try {
                            history.put(JSONObject().put("role", "assistant").put("content", answer).apply { if (workspaceSource) put("workspaceLocalOnly", true) })
                            saveChats()
                        } catch (_: JSONException) { status = "Could not save the reply."; phase = "failed" }
                        publish(false)
                    }
                }
            } catch (failure: Exception) {
                ui.post {
                    if (!closed && id == generation) {
                        finishRequest()
                        partial = synchronized(text) { text.toString() }
                        phase = "failed"
                        val error = failure.message
                        status = when {
                            failure is IOException && error == "Access denied (HTTP 401)." ->
                                if (runtime) "Runtime authentication failed (HTTP 401). Check your runtime access token in Settings."
                                else "Provider authentication failed (HTTP 401). In Settings, check the HTTPS base URL and replace your API key."
                            failure is IOException && error == "Access denied (HTTP 403)." ->
                                if (runtime) "Runtime access denied (HTTP 403). Check your runtime access permissions."
                                else "Provider access denied (HTTP 403). Check your API key permissions and model access in Settings."
                            failure is IOException && error == "Endpoint returned HTTP 404." && provider != null ->
                                provider.notFoundMessage()
                            failure is IOException && error == "Endpoint returned HTTP 503." && provider?.id == "gemini" && !runtime ->
                                "Gemini is temporarily unavailable (HTTP 503). Try again later; you don’t need to replace your key."
                            failure is IOException && error != null && PUBLIC_ERRORS.matches(error) -> error
                            else -> "Request failed. Check the HTTPS address, model and credentials."
                        }
                        retainIncomplete()
                        publish(false)
                    }
                }
            }
        }, "omh-native-chat").start()
    }

    private fun finishRequest() {
        generation++
        request = null
        currentDeltas = null
        busy = false
    }

    private fun retainIncomplete() {
        if (partial.isNotEmpty()) try {
            history.put(JSONObject().put("role", "assistant").put("content", partial).put("incomplete", true).apply { if (activeWorkspaceSource) put("workspaceLocalOnly", true) })
            saveChats()
        } catch (_: JSONException) { }
        partial = ""
    }

    private fun cancelRequest() {
        if (!busy) return
        val run = request
        val text = currentDeltas
        if (text != null) partial = synchronized(text) { text.toString() }
        finishRequest()
        phase = "stopped"
        status = "Reply stopped."
        retainIncomplete()
        publish(false)
        if (run != null) Thread(run::cancel, "omh-cancel").start()
    }

    override fun onDestroy() {
        closed = true
        prefs.unregisterOnSharedPreferenceChangeListener(accountObserver)
        composerCatalog?.dismiss(); composerCatalog = null
        modelPicker?.close(); modelPicker = null
        generation++
        attachmentGeneration++
        screen = null
        val run = request
        val verification = pairing
        request = null
        pairing = null
        if (run != null || verification != null) Thread({ run?.cancel(); verification?.cancel() }, "omh-close").start()
        super.onDestroy()
    }

    companion object {
        private const val PICK_ATTACHMENT = 9841
        private const val PICK_WORKSPACE = 9842
        private val PUBLIC_ERRORS = Regex(
            "(Endpoint returned HTTP [1-5][0-9]{2}\\.|Access denied \\(HTTP [1-5][0-9]{2}\\)\\.|Reply ended before completion\\.|The provider interrupted the reply\\.|The provider did not complete a text response\\.)"
        )

        private fun messagesFor(history: JSONArray, prompt: String, files: List<ChatAttachment>, runtime: Boolean): JSONArray {
            if (prompt.length > 8000 || prompt.isEmpty() && files.isEmpty()) throw IOException("Enter a prompt of at most 8,000 characters.")
            val selected = ArrayList<JSONObject>()
            var chars = prompt.length
            for (i in history.length() - 1 downTo 0) {
                if (selected.size >= 15) break
                val message = history.optJSONObject(i) ?: continue
                if (message.optBoolean("incomplete") || message.optBoolean("omittedFiles") || message.optBoolean("workspaceLocalOnly")) continue
                val role = message.optString("role")
                val text = message.optString("content")
                if (role != "user" && role != "assistant" || text.trim().isEmpty()) continue
                if (text.length > 8000 || chars + text.length > 18000) break
                chars += text.length
                selected.add(0, JSONObject().put("role", role).put("content", text))
            }
            val last = JSONObject().put("role", "user").put("content", prompt)
            if (files.isNotEmpty()) last.put("attachments", JSONArray(files.map { it.wire() }))
            while (true) {
                while (selected.isNotEmpty() && selected.first().optString("role") != "user") selected.removeAt(0)
                val wire = JSONArray(selected).put(last)
                if (!runtime || files.isNotEmpty() || wire.toString().toByteArray(Charsets.UTF_8).size <= 21800) return wire
                if (selected.isEmpty()) throw IOException("Request is too large.")
                selected.removeAt(0)
            }
        }
    }
}
