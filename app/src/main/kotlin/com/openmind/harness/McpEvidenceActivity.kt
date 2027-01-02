package com.openmind.harness

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.text.InputType
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.IOException
import java.net.URI
import java.net.URL
import java.util.concurrent.Executors
import org.json.JSONObject

/** Native, operator-only evidence panel. Not connected to chat or the WebView tool bridge. */
class McpEvidenceActivity : Activity() {
    private class Tool(val id: String, val title: String, vararg val arguments: String)

    companion object {
        const val EXTRA_LAB_ONLY = "com.openmind.harness.extra.LAB_ONLY"
        private val LAB_TOOL = Tool("omjb_status", "Read aggregate totals")
        private val TOOLS = listOf(
            Tool("omjb_status", "Bridge status"),
            Tool("omjb_list_runs", "List runs", "limit"),
            Tool("omjb_run_summary", "Run summary", "run_id"),
            Tool("omjb_pending_reviews", "Pending reviews", "run_id"),
            Tool("omjb_compare_runs", "Compare runs", "baseline_id", "candidate_id"),
        )
        private const val RESULT_LIMIT = 12_000
    }

    private var labOnly = false
    private fun allowedTools() = if (labOnly) listOf(LAB_TOOL) else TOOLS
    private val worker = Executors.newSingleThreadExecutor()

    // Only same-process debug instrumentation supplies this factory before connecting.
    fun interface ClientFactory { fun create(url: URL): McpDiscoveryClient }
    @JvmField var fixtureClient: ClientFactory? = null
    @JvmField var dialog: AlertDialog? = null
    @Volatile private var client: McpDiscoveryClient? = null
    private lateinit var credential: EditText
    private lateinit var activityLog: TextView
    private val events = ArrayDeque<String>()
    private enum class Event { Connected, Denied, Approved, Completed, Failed, Disconnected }
    private fun record(event: Event, tool: String? = null) {
        val label = allowedTools().firstOrNull { it.id == tool }?.title
        val time = android.text.format.DateFormat.getTimeFormat(this).format(java.util.Date())
        events.addFirst("$time · " + event.name + (label?.let { " · $it" } ?: ""))
        if (events.size > 30) events.removeLast()
        activityLog.text = events.joinToString("\n")
    }

    private lateinit var endpoint: EditText
    private lateinit var connectButton: Button
    private lateinit var disconnectButton: Button
    private lateinit var tools: LinearLayout
    private lateinit var status: TextView
    private lateinit var result: TextView
    private var busy = false

    public override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        labOnly = intent.getBooleanExtra(EXTRA_LAB_ONLY, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val scroll = ScrollView(this).apply { installCanonicalStage() }
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = Math.round(16 * resources.displayMetrics.density)
            setPadding(pad, pad, pad, pad)
        }
        scroll.addView(form)
        setContentView(scroll)
        button(form, "Back to chat", ::finish)
        label(form, if (labOnly) "Lab workspace" else "MCP evidence").apply {
            textSize = 24f
            setTextColor(0xffcb9bff.toInt())
        }
        label(form, "Read-only tools. Every request needs your approval.")
        if (labOnly) label(form, "Aggregate evidence from your own trusted HTTPS MCP endpoint. On-device Lab storage is not included.")
        endpoint = EditText(this).apply {
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            hint = "MCP HTTPS endpoint"
        }
        form.addView(endpoint)
        credential = EditText(this).apply {
            hint = "Bridge bearer token (session only)"
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            transformationMethod = android.text.method.PasswordTransformationMethod.getInstance()
            isSaveEnabled = false
            importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO
            imeOptions = imeOptions or android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
        form.addView(credential)
        endpoint.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { credential.text.clear() }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        connectButton = button(form, "Connect", ::connect)
        disconnectButton = button(form, "Disconnect") {
            disconnect()
            status.text = "Disconnected."
        }
        status = label(form, if (labOnly) "Setup required. No evidence endpoint connected." else "")
        tools = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        form.addView(tools)
        result = label(form, "").apply {
            setTextIsSelectable(!labOnly)
            if (labOnly) {
                textSize = 16f
                setTextColor(0xfff3eff8.toInt())
                val pad = Math.round(12 * resources.displayMetrics.density)
                setPadding(pad, pad, pad, pad)
                setBackgroundColor(0xff241d30.toInt())
            }
        }
        label(form, "Activity this session")
        activityLog = label(form, "")
        controls()
    }

    private fun label(parent: LinearLayout, words: String) = TextView(this).apply {
        text = words
        parent.addView(this)
    }

    private fun button(parent: LinearLayout, words: String, action: () -> Unit) = Button(this).apply {
        text = words
        filterTouchesWhenObscured = true
        setOnClickListener { action() }
        parent.addView(this)
    }

    private fun controls() {
        endpoint.isEnabled = client == null
        credential.isEnabled = client == null
        connectButton.isEnabled = client == null
        disconnectButton.isEnabled = client != null
        for (i in 0 until tools.childCount) tools.getChildAt(i).isEnabled = !busy
    }

    private fun connect() {
        if (client != null) return
        val url: URL
        val next: McpDiscoveryClient
        try {
            val uri = URI(endpoint.text.toString().trim { it <= ' ' })
            if (!"https".equals(uri.scheme, ignoreCase = true) || uri.host == null
                || uri.port == 0 || uri.port > 65_535
                || uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null
                || uri.toString().length > 512
            ) throw IllegalArgumentException()
            url = uri.toURL()
            val factory = if (BuildConfig.DEBUG && !labOnly) fixtureClient else null
            val token = credential.text.toString().takeIf { it.isNotEmpty() }
            if (labOnly && token == null) {
                credential.error = "Enter your bridge bearer token to connect."
                return
            }
            if (token != null && (token.length > 4096 || !token.matches(Regex("[A-Za-z0-9._~+/-]+=*")))) {
                credential.error = "Enter a valid bearer token."
                return
            }
            next = factory?.create(url) ?: McpDiscoveryClient(url, bearer = token, strictLabJson = labOnly)
            credential.text.clear()
        } catch (_: Exception) {
            endpoint.error = "Enter an HTTPS endpoint without credentials, a query or a fragment."
            return
        }
        client = next
        busy = true
        controls()
        status.text = "Discovering evidence tools…"
        worker.execute {
            try {
                next.discover()
                val names = next.discoveredEvidenceTools().intersect(allowedTools().map { it.id }.toSet())
                runOnUiThread {
                    if (client !== next) return@runOnUiThread
                    for (tool in allowedTools()) if (tool.id in names) button(tools, tool.title) { arguments(next, url, tool) }
                    busy = false
                    controls()
                    record(Event.Connected)
                    status.text = if (names.isEmpty()) "No supported evidence tools. Disconnect to try another endpoint."
                        else if (labOnly) "Connected. Approve a read-only aggregate refresh." else "Connected. Choose a read-only tool."
                }
            } catch (_: Exception) {
                runOnUiThread {
                    if (client !== next) return@runOnUiThread
                    disconnect()
                    record(Event.Failed)
                    status.text = "Could not discover tools. Check the endpoint, token and certificate."
                }
            }
        }
    }

    private fun arguments(current: McpDiscoveryClient, url: URL, tool: Tool) {
        if (client !== current || busy) return
        if (tool.arguments.isEmpty()) {
            approve(current, url, tool.id, JSONObject())
            return
        }
        val fields = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val inputs = tool.arguments.map { key ->
            EditText(this).apply {
                inputType = InputType.TYPE_CLASS_NUMBER
                hint = if (key == "limit") "Limit (optional, 1–50)" else key
                fields.addView(this)
            }
        }
        val prompt = AlertDialog.Builder(this).setTitle(tool.title).setView(fields)
            .setNegativeButton("Cancel", null).setPositiveButton("Review", null).create()
        dialog = prompt
        prompt.setOnShowListener {
            prompt.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val values = JSONObject()
                try {
                    for (i in inputs.indices) {
                        val key = tool.arguments[i]
                        val value = inputs[i].text.toString().trim { it <= ' ' }
                        if (key == "limit" && value.isEmpty()) continue
                        val number = java.lang.Long.parseLong(value)
                        val max = if (key == "limit") 50L else 100_000_000L
                        if (number !in 1L..max) throw IllegalArgumentException()
                        values.put(key, number)
                    }
                } catch (_: Exception) {
                    prompt.setTitle("Enter valid numbers")
                    return@setOnClickListener
                }
                prompt.dismiss()
                approve(current, url, tool.id, values)
            }
        }
        checkNotNull(prompt.window).addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        prompt.show()
        prompt.withCanonicalStage()
    }

    private fun approve(current: McpDiscoveryClient, url: URL, name: String, values: JSONObject) {
        if (client !== current || busy || labOnly && (name != LAB_TOOL.id || values.length() != 0)) return
        val destination = url.toExternalForm()
        val arguments = values.toString()
        val prompt = AlertDialog.Builder(this).setTitle("Approve one read-only MCP call?")
            .setMessage("Endpoint: $destination\nTool: $name\nArguments: $arguments")
            .setNegativeButton("Cancel") { _, _ -> record(Event.Denied, name) }
            .setOnCancelListener { record(Event.Denied, name) }
            .setPositiveButton("Approve once") { _, _ -> runTool(current, destination, name, values, arguments) }
            .create()
        dialog = prompt
        checkNotNull(prompt.window).addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        prompt.show()
        prompt.getButton(AlertDialog.BUTTON_POSITIVE).filterTouchesWhenObscured = true
        prompt.withCanonicalStage()
    }

    private fun runTool(current: McpDiscoveryClient, url: String, name: String, values: JSONObject, arguments: String) {
        if (client !== current || busy || labOnly && (name != LAB_TOOL.id || arguments != "{}")) return
        busy = true
        result.text = ""
        record(Event.Approved, name)
        status.text = "Running approved tool…"
        controls()
        worker.execute {
            if (client !== current) return@execute
            try {
                val reply = current.callEvidenceTool(name, values) { target, tool, args ->
                    client === current && url == target.toExternalForm() && name == tool && arguments == args
                }
                if (labOnly) {
                    val aggregate = LabAggregateStatus.fromResult(reply)
                    runOnUiThread {
                        if (client !== current) return@runOnUiThread
                        busy = false
                        controls()
                        record(if (aggregate.valid) Event.Completed else Event.Failed, name)
                        status.text = aggregate.status
                        result.text = aggregate.text
                    }
                    return@execute
                }
                val content = reply.getJSONArray("content")
                val text = StringBuilder()
                for (i in 0 until content.length()) {
                    if (text.length >= RESULT_LIMIT) break
                    val entry = content.optJSONObject(i) ?: continue
                    if (entry.optString("type") != "text") continue
                    val line = entry.optString("text")
                    val remaining = RESULT_LIMIT - text.length
                    text.append(line, 0, minOf(remaining, line.length)).append('\n')
                    if (line.length >= remaining) text.append("[Output truncated]")
                }
                runOnUiThread {
                    if (client !== current) return@runOnUiThread
                    busy = false
                    controls()
                    record(Event.Completed, name)
                    status.text = "Tool completed."
                    result.text = if (text.isEmpty()) "No text result." else text.toString()
                }
            } catch (_: Exception) {
                runOnUiThread {
                    if (client !== current) return@runOnUiThread
                    disconnect()
                    record(Event.Failed, name)
                    status.text = "Tool failed. Reconnect to try again; no call was retried."
                }
            }
        }
    }

    private fun disconnect() {
        dialog?.dismiss()
        dialog = null
        credential.text.clear()
        val previous = client
        if (previous != null) record(Event.Disconnected)
        client = null
        busy = false
        tools.removeAllViews()
        result.text = ""
        controls()
        if (previous != null) worker.execute {
            try { previous.close() }
            catch (_: IOException) { /* Locally invalidated. */ }
        }
    }

    override fun onStop() {
        disconnect()
        status.text = "Disconnected."
        super.onStop()
    }

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }
}
