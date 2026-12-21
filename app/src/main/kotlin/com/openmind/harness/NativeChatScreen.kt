package com.openmind.harness

import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.content.res.ColorStateList
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.text.LineBreaker
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.IOException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Native Android workspace. Only public display state crosses the Activity seam. */
class NativeChatScreen(private val activity: Activity, private val actions: Actions) {
    fun interface Actions { fun command(type: String, payload: JSONObject) }

    companion object {
        private const val BASE = 0xff100d17.toInt()
        private const val PANEL = 0xff191421.toInt()
        private const val RAISED = 0xff241d30.toInt()
        private const val EDGE = 0xff362c43.toInt()
        private const val INK = 0xfff3eff8.toInt()
        private const val MUTED = 0xffbcb2c8.toInt()
        private const val ACCENT = 0xffd5a4ff.toInt()
        const val TAG_SCREEN = "omh.native.chat"
        const val TAG_COMPOSER = "omh.native.composer"
        const val TAG_COMPOSER_ORB = "omh.native.composer-orb"
        const val TAG_THINKING = "omh.native.thinking"
        const val TAG_REPLY = "omh.native.reply"
        const val TAG_PENDING = "omh.native.pending"
        const val TAG_OPENUI = "omh.native.openui"
        const val TAG_SIDEBAR = "omh.native.sidebar"
        const val TAG_SEND = "omh.native.send"
        const val TAG_NEW_CHAT = "omh.native.new-chat"
        const val TAG_PROVIDER = "omh.native.provider"
        const val TAG_SETTINGS = "omh.native.settings"
        const val TAG_MENU = "omh.native.menu"
        const val TAG_ATTACHMENT = "omh.native.attachment"
        const val TAG_SUGGESTION = "omh.native.suggestion"
        const val TAG_STARTUP = "omh.native.startup"
        const val TAG_HISTORY = "omh.native.history"

        @JvmStatic fun workspaceWidth(stageWidth: Int, cap: Int) = minOf(stageWidth, cap)

        @JvmStatic
        fun motionDrawMatches(view: View?, expectedAnimated: Boolean): Boolean =
            view is ChromeOrb && view.drawSerial > 0 && view.lastDrawWasAnimated == expectedAnimated

        @JvmStatic fun motionDrawSerial(view: View?) = (view as? ChromeOrb)?.drawSerial ?: -1L
    }

    private class Pending(
        val container: LinearLayout,
        val plain: TextView,
        val rich: LinearLayout,
        val orb: ChromeOrb,
    )

    private val logo: Bitmap? = try {
        activity.assets.open("brand/openmind-harness-mark.webp").use { BitmapFactory.decodeStream(it) }
    } catch (_: IOException) { null }
    private var scaleAllowsMotion = currentAnimationScaleAllowsMotion()
    private val animatorScaleObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) { refreshMotionPreference() }
    }
    private val root: FrameLayout
    private val layout: LinearLayout
    private val sidebar: LinearLayout
    private val history: LinearLayout
    private val attachments: LinearLayout
    private val scroll: ScrollView
    private val title: TextView
    private val status: TextView
    private val startup: TextView
    private val menu: ImageButton
    private val picker: Button
    private val attachment: Button
    private val send: Button
    private val newChatButton: ImageButton
    private val draft: EditText
    private val composerOrb: ChromeOrb
    private val providerNames = ArrayList<String>()
    private var threads = JSONArray()
    private var activeChat = -1
    private var selected = -1
    private var measuredViewport = -1
    private var lastMessages = ""
    private var lastThreads = ""
    private var lastAttachments = ""
    private var lastPartial = ""
    private var lastPhase = ""
    private var lastMessageCount = 0
    private var ready = false
    private var busy = false
    private var attachmentsAllowed = false
    private var sidebarOpen = true
    private var pending: Pending? = null
    private var latestOrb: ChromeOrb? = null

    init {
        root = object : FrameLayout(activity) {
            override fun onMeasure(widthSpec: Int, heightSpec: Int) {
                // Apply the breakpoint before measuring children so rotation never uses the old width.
                if (MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED) {
                    val measured = MeasureSpec.getSize(widthSpec)
                    if (measured != measuredViewport) {
                        measuredViewport = measured
                        adaptWidth()
                    }
                }
                super.onMeasure(widthSpec, heightSpec)
            }
            override fun onAttachedToWindow() {
                super.onAttachedToWindow()
                activity.contentResolver.registerContentObserver(
                    Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),
                    false, animatorScaleObserver,
                )
                refreshMotionPreference()
            }
            override fun onDetachedFromWindow() {
                activity.contentResolver.unregisterContentObserver(animatorScaleObserver)
                super.onDetachedFromWindow()
            }
        }.apply {
            tag = TAG_SCREEN
            background = PurpleStage()
        }
        layout = row()
        root.addView(layout, FrameLayout.LayoutParams(-1, -1))
        sidebar = column().apply {
            tag = TAG_SIDEBAR
            setBackgroundColor(0xff120e1a.toInt())
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        layout.addView(sidebar, LinearLayout.LayoutParams(dp(240), -1))
        sidebar.visibility = View.GONE

        val stage = object : FrameLayout(activity) {
            override fun onMeasure(widthSpec: Int, heightSpec: Int) {
                super.onMeasure(widthSpec, heightSpec)
                val workspace = getChildAt(0) ?: return
                if (workspace.visibility == GONE) return
                val fitted = workspaceWidth(measuredWidth, dp(950))
                if (workspace.measuredWidth != fitted) {
                    workspace.measure(
                        MeasureSpec.makeMeasureSpec(fitted, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(measuredHeight, MeasureSpec.EXACTLY),
                    )
                }
            }
        }
        layout.addView(stage, LinearLayout.LayoutParams(0, -1, 1f))
        val main = column()
        stage.addView(main, FrameLayout.LayoutParams(-1, -1, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        val header = row().apply {
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(dp(8), 0, dp(8), 0)
        }
        main.addView(header, LinearLayout.LayoutParams(-1, dp(56)))
        menu = iconAction("Navigation menu", newChat = false) {
            if (isWide()) {
                sidebarOpen = !sidebarOpen
                adaptWidth()
            } else showMenu()
        }.apply {
            contentDescription = "Navigation menu"
            tag = TAG_MENU
        }
        header.addView(menu, LinearLayout.LayoutParams(dp(48), dp(48)))
        title = label("OpenMind Harness", 18, INK).apply {
            gravity = Gravity.CENTER
            setPaddingRelative(dp(4), 0, dp(4), 0)
            setTypeface(null, Typeface.BOLD)
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
        }
        header.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        picker = flatAction("Model provider", ::showProviders).apply { tag = TAG_PROVIDER }
        newChatButton = iconAction("New chat", newChat = true) { fire("newChat") }.apply { tag = TAG_NEW_CHAT }
        header.addView(newChatButton, LinearLayout.LayoutParams(dp(48), dp(48)))

        scroll = ScrollView(activity).apply {
            isFillViewport = true
            clipToPadding = false
        }
        main.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        history = column().apply {
            tag = TAG_HISTORY
            setPaddingRelative(dp(14), dp(16), dp(14), dp(12))
        }
        scroll.addView(history, FrameLayout.LayoutParams(-1, -2))
        status = label("", 14, MUTED).apply {
            setPaddingRelative(dp(14), dp(2), dp(14), dp(3))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            visibility = View.GONE
        }
        main.addView(status, LinearLayout.LayoutParams(-1, -2))

        val composer = column().apply {
            background = surface(PANEL, EDGE, 16)
            setPaddingRelative(dp(6), dp(3), dp(6), dp(3))
        }
        main.addView(composer, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(8), dp(5), dp(8), dp(9))
        })
        val attachmentScroll = HorizontalScrollView(activity).apply { isHorizontalScrollBarEnabled = false }
        attachments = row().apply { gravity = Gravity.CENTER_VERTICAL }
        attachmentScroll.addView(attachments)
        composer.addView(attachmentScroll)
        val composeRow = row().apply { gravity = Gravity.CENTER_VERTICAL }
        composer.addView(composeRow)
        composerOrb = ChromeOrb(activity, false) { scaleAllowsMotion }.apply {
            tag = TAG_COMPOSER_ORB
            motion(true)
        }
        composeRow.addView(composerOrb, LinearLayout.LayoutParams(dp(36), dp(36)))
        draft = EditText(activity).apply {
            tag = TAG_COMPOSER
            textSize = 15f
            setTextColor(INK)
            setHintTextColor(MUTED)
            hint = "Message OpenMind Harness…"
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            maxLines = 4
            minHeight = dp(48)
            filters = arrayOf(InputFilter.LengthFilter(10000))
            setPaddingRelative(dp(6), dp(10), dp(4), dp(10))
        }
        composeRow.addView(draft, LinearLayout.LayoutParams(0, -2, 1f))
        attachment = button("+", false) { fire("pickAttachment") }.apply {
            contentDescription = "Attach a file"
            tag = TAG_ATTACHMENT
        }
        composeRow.addView(attachment)
        send = button("Send", true, ::sendOrStop).apply { tag = TAG_SEND }
        composeRow.addView(send, LinearLayout.LayoutParams(-2, dp(48)))
        draft.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { refreshControls() }
            override fun afterTextChanged(s: Editable?) {}
        })
        startup = label("OpenMind Harness\n› Restoring local workspace…", 15, INK).apply {
            tag = TAG_STARTUP
            typeface = Typeface.MONOSPACE
            setPaddingRelative(dp(16), dp(13), dp(16), dp(13))
            background = surface(PANEL, EDGE, 12)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        root.addView(startup, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER).apply {
            setMargins(dp(16), dp(16), dp(16), dp(16))
        })
        layout.visibility = View.INVISIBLE
    }

    fun view(): View = root

    fun render(state: JSONObject) {
        val wasBusy = busy
        busy = state.optBoolean("busy")
        attachmentsAllowed = state.optBoolean("attachmentsAllowed")
        ready = true
        if (startup.visibility == View.VISIBLE) {
            startup.visibility = View.GONE
            layout.visibility = View.VISIBLE
        }
        val models = state.optJSONArray("providers")
        providerNames.clear()
        if (models != null) for (i in 0 until models.length()) providerNames.add(models.optString(i))
        selected = state.optInt("selected", -1)
        val modelLabel = providerNames.getOrNull(selected) ?: "Provider"
        val modelMenuLabel = "Provider: $modelLabel"
        if (!TextUtils.equals(picker.text, modelMenuLabel)) picker.text = modelMenuLabel
        picker.contentDescription = "Provider: $modelLabel"

        val chatIndex = state.optInt("activeChat")
        val phase = state.optString("phase", if (busy) "waiting" else "idle")
        val nextPartial = state.optString("partial", "")
        val next = state.optJSONArray("messages") ?: JSONArray()
        val messages = next.toString()
        val differentChat = chatIndex != activeChat
        val changed = differentChat || lastMessages != messages
        val follow = differentChat || history.bottom <= scroll.scrollY + scroll.height + dp(28)
        if (changed) {
            activeChat = chatIndex
            showHistory(next, !differentChat && next.length() > lastMessageCount && (wasBusy || phase == "completed"), busy)
            lastMessages = messages
            lastMessageCount = next.length()
        }
        if (busy && pending == null) pending = showPending()
        if (!busy) pending?.let {
            history.removeView(it.container)
            pending = null
        }
        val partialChanged = nextPartial != lastPartial
        pending?.let { row ->
            if (partialChanged || changed || !wasBusy || phase != lastPhase) {
                showPendingBody(row, nextPartial)
                row.orb.tag = if (nextPartial.isEmpty()) TAG_THINKING else TAG_REPLY
                row.orb.setPulse(nextPartial.isEmpty())
            }
        }
        lastPartial = nextPartial
        lastPhase = phase
        threads = state.optJSONArray("chats") ?: JSONArray()
        val serializedThreads = threads.toString()
        if (differentChat || lastThreads != serializedThreads || busy != wasBusy) {
            lastThreads = serializedThreads
            refreshSidebar()
        }
        updateAttachments(state.optJSONArray("attachments"))
        if (state.optBoolean("clearDraft")) draft.setText("")
        val notice = state.optString("status", "")
        if (!TextUtils.equals(status.text, notice)) status.text = notice
        status.visibility = if (notice.isEmpty()) View.GONE else View.VISIBLE
        refreshControls()
        if (follow && (changed || partialChanged || wasBusy != busy)) scroll.post { scroll.scrollTo(0, history.bottom) }
    }

    private fun refreshControls() {
        picker.isEnabled = ready && !busy && providerNames.isNotEmpty()
        attachment.isEnabled = ready && !busy && attachmentsAllowed
        attachment.alpha = if (attachment.isEnabled) 1f else .48f
        attachment.contentDescription = if (attachmentsAllowed) "Attach a file"
            else "Attachments unavailable for the current workspace state"
        newChatButton.isEnabled = ready && !busy
        send.isEnabled = ready && (busy || draft.text.toString().trim { it <= ' ' }.isNotEmpty() || attachments.childCount > 0)
        send.alpha = if (send.isEnabled) 1f else .48f
        val caption = if (busy) "Stop" else "Send"
        if (!TextUtils.equals(send.text, caption)) send.text = caption
    }

    private fun sendOrStop() {
        if (busy) fire("stop")
        else if (send.isEnabled) {
            val payload = try { JSONObject().put("text", draft.text.toString()) }
                catch (_: JSONException) { return }
            actions.command("send", payload)
        }
    }

    private fun updateAttachments(files: JSONArray?) {
        val next = files?.toString().orEmpty()
        if (next == lastAttachments) return
        lastAttachments = next
        attachments.removeAllViews()
        if (files == null) return
        for (index in 0 until minOf(files.length(), 8)) {
            val name = files.optJSONObject(index)?.optString("name", "Text file") ?: files.optString(index, "Text file")
            val chip = button("$name  ×", false) { fire("removeAttachment", index) }.apply {
                setSingleLine()
                maxWidth = dp(200)
                ellipsize = TextUtils.TruncateAt.END
                contentDescription = "Remove attachment $name"
            }
            attachments.addView(chip)
        }
    }

    private fun showHistory(messages: JSONArray, settle: Boolean, loading: Boolean) {
        history.removeAllViews()
        pending = null
        latestOrb = null
        if (messages.length() == 0 && !loading) {
            showWelcome()
            return
        }
        val newestAssistant = (messages.length() - 1 downTo 0)
            .firstOrNull { messages.optJSONObject(it)?.optString("role") == "assistant" } ?: -1
        val start = maxOf(0, messages.length() - 100)
        if (start > 0) history.addView(label("Showing the latest 100 messages in this chat.", 13, MUTED))
        for (i in start until messages.length()) {
            val message = messages.optJSONObject(i) ?: continue
            val content = message.optString("content", "")
            if (message.optString("role") != "assistant") {
                val user = label(content, 15, INK).apply {
                    setTextIsSelectable(true)
                    setPaddingRelative(dp(12), dp(9), dp(12), dp(9))
                    background = surface(PANEL, EDGE, 13)
                    maxWidth = dp(520)
                }
                history.addView(user, LinearLayout.LayoutParams(-2, -2).apply {
                    gravity = Gravity.END
                    bottomMargin = dp(10)
                })
                continue
            }
            val card = column()
            val orb = addAssistantByline(card)
            if (i == newestAssistant) {
                latestOrb = orb
                orb.motion(true)
                if (settle) orb.settle()
            }
            val incomplete = message.optBoolean("incomplete")
            val blocks = if (incomplete) null else NativeOpenUI.read(content)
            if (blocks == null) {
                addText(card, label(content, 15, INK).apply { setTextIsSelectable(true) }, 5)
            } else addCard(card, blocks)
            if (incomplete) addText(card, label("Incomplete reply", 12, MUTED), 4)
            addText(history, card, 8)
        }
    }

    private fun addAssistantByline(target: LinearLayout): ChromeOrb {
        val byline = row().apply { gravity = Gravity.CENTER_VERTICAL }
        val orb = ChromeOrb(activity, true) { scaleAllowsMotion }.apply { tag = TAG_REPLY }
        byline.addView(orb, LinearLayout.LayoutParams(dp(32), dp(32)))
        val name = label("ASSISTANT", 11, MUTED).apply {
            letterSpacing = .10f
            setPaddingRelative(dp(7), 0, 0, 0)
        }
        byline.addView(name)
        target.addView(byline)
        return orb
    }

    private fun showPending(): Pending {
        val container = column().apply { tag = TAG_PENDING }
        val orb = addAssistantByline(container).apply {
            motion(true)
            setPulse(true)
            tag = TAG_THINKING
        }
        val plain = label("Thinking…", 15, MUTED).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        addText(container, plain, 6)
        val rich = column().apply { visibility = View.GONE }
        container.addView(rich, LinearLayout.LayoutParams(-1, -2))
        addText(history, container, 10)
        return Pending(container, plain, rich, orb)
    }

    /** Only valid complete read-only snapshots render in flight; unsupported suffixes erase old previews. */
    private fun showPendingBody(row: Pending, partial: String) {
        val blocks = if (partial.isEmpty()) null else NativeOpenUI.read(partial)
        row.rich.removeAllViews()
        if (blocks != null) {
            row.plain.visibility = View.GONE
            addCard(row.rich, blocks)
            row.rich.visibility = View.VISIBLE
        } else {
            row.rich.visibility = View.GONE
            row.plain.text = partial.ifEmpty { "Thinking…" }
            row.plain.setTextColor(if (partial.isEmpty()) MUTED else INK)
            row.plain.accessibilityLiveRegion = if (partial.isEmpty())
                View.ACCESSIBILITY_LIVE_REGION_POLITE else View.ACCESSIBILITY_LIVE_REGION_NONE
            row.plain.visibility = View.VISIBLE
        }
    }

    private fun addCard(target: LinearLayout, blocks: List<NativeOpenUI.Block>) {
        val rich = column().apply {
            tag = TAG_OPENUI
            setPaddingRelative(dp(13), dp(8), dp(13), dp(12))
            background = surface(PANEL, EDGE, 13)
        }
        for (block in blocks) when (block) {
            is NativeOpenUI.Line -> {
                val size = when (block.style) {
                    NativeOpenUI.Style.HEADING -> 18
                    NativeOpenUI.Style.CAPTION -> 13
                    NativeOpenUI.Style.BODY -> 15
                }
                val text = label(block.text, size, if (block.style == NativeOpenUI.Style.CAPTION) MUTED else INK)
                if (block.style == NativeOpenUI.Style.HEADING) markHeading(text)
                text.setTextIsSelectable(true)
                addText(rich, text, 7)
            }
            is NativeOpenUI.Table -> {
                val horizontal = HorizontalScrollView(activity).apply {
                    contentDescription = "OpenUI table, ${block.headers.size} columns"
                }
                val cells = column()
                cells.addView(tableRow(block.headers, true))
                block.rows.forEach { cells.addView(tableRow(it, false)) }
                horizontal.addView(cells, FrameLayout.LayoutParams(-2, -2))
                addText(rich, horizontal, 10)
            }
        }
        addText(target, rich, 5)
    }

    private fun tableRow(values: List<String>, heading: Boolean): LinearLayout {
        val cells = row().apply { setBackgroundColor(if (heading) RAISED else PANEL) }
        for (value in values) {
            val cell = label(value, if (heading) 13 else 14, if (heading) ACCENT else INK)
            if (heading) markHeading(cell)
            cell.setTextIsSelectable(true)
            cell.setPaddingRelative(dp(8), dp(5), dp(8), dp(5))
            cells.addView(cell, LinearLayout.LayoutParams(dp(132), -2))
        }
        return cells
    }

    private fun showWelcome() {
        val intro = column().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPaddingRelative(dp(6), dp(22), dp(6), dp(8))
        }
        if (logo != null) intro.addView(brand(), LinearLayout.LayoutParams(dp(72), dp(72)))
        val welcome = label("What can I help you build?", 26, INK).apply { gravity = Gravity.CENTER }
        markHeading(welcome)
        intro.addView(welcome)
        addText(intro, label("Start a conversation with your chosen AI model.", 15, MUTED).apply {
            gravity = Gravity.CENTER
        }, 6)
        val suggestions = column()
        intro.addView(suggestions, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(16) })
        for (prompt in listOf("Plan a project", "Review some code", "Explain a concept")) {
            val suggestion = flatAction("$prompt   ↗") {
                draft.setText(prompt)
                draft.setSelection(draft.length())
                draft.requestFocus()
            }.apply {
                contentDescription = prompt
                setTextColor(ACCENT)
                tag = TAG_SUGGESTION
            }
            suggestions.addView(suggestion, LinearLayout.LayoutParams(-2, -2))
        }
        history.addView(intro, LinearLayout.LayoutParams(-1, -2))
    }

    private fun isWide() = measuredViewport >= dp(700)
    private fun adaptWidth() {
        val wide = isWide()
        sidebar.visibility = if (wide && sidebarOpen) View.VISIBLE else View.GONE
        menu.contentDescription = when {
            !wide -> "Navigation menu"
            sidebarOpen -> "Hide sidebar"
            else -> "Show sidebar"
        }
    }

    private fun currentAnimationScaleAllowsMotion() = Settings.Global.getFloat(
        activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f,
    ) > 0f

    private fun refreshMotionPreference() {
        scaleAllowsMotion = currentAnimationScaleAllowsMotion()
        composerOrb.invalidate()
        latestOrb?.invalidate()
        pending?.orb?.invalidate()
    }

    private fun threadNames() = List(threads.length()) { index ->
        threads.optString(index).ifEmpty { "Untitled chat" }
    }

    private fun refreshSidebar() {
        sidebar.removeAllViews()
        addText(sidebar, label("Workspace", 14, MUTED).apply {
            setPaddingRelative(dp(12), 0, dp(8), 0)
            markHeading(this)
        }, 5)
        addText(sidebar, flatAction("+ New chat") { fire("newChat") }.apply {
            isEnabled = !busy
            setTextColor(ACCENT)
        }, 8)
        addText(sidebar, picker, 0)
        addText(sidebar, flatAction("Check runtime") { fire("runtime") }, 0)
        addText(sidebar, flatAction("Settings") { fire("settings") }.apply { tag = TAG_SETTINGS }, 0)
        val names = threadNames()
        if (names.isEmpty()) return
        addText(sidebar, label("Recent chats", 13, MUTED).apply {
            setPaddingRelative(dp(12), 0, dp(8), 0)
            markHeading(this)
        }, 14)
        val recent = ScrollView(activity)
        val choices = column()
        names.forEachIndexed { index, name ->
            val item = flatAction(name) { fire("chat", index) }.apply {
                isEnabled = !busy
                isSelected = index == activeChat
                if (isSelected) {
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(ACCENT)
                }
                setSingleLine()
                ellipsize = TextUtils.TruncateAt.END
            }
            addText(choices, item, 2)
        }
        recent.addView(choices)
        sidebar.addView(recent, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    private fun showMenu() {
        val routes = mutableListOf<Pair<String, () -> Unit>>()
        if (!busy) routes.add("+ New chat" to { if (!busy) fire("newChat") })
        if (picker.isEnabled) routes.add(picker.text.toString() to ::showProviders)
        routes.add("Check runtime" to { fire("runtime") })
        routes.add("Settings" to { fire("settings") })
        if (!busy) threadNames().forEachIndexed { index, name ->
            routes.add(name to { if (!busy) fire("chat", index) })
        }
        AlertDialog.Builder(activity).setTitle("Chat navigation")
            .setItems(routes.map { it.first }.toTypedArray()) { _, which -> routes[which].second() }
            .setNegativeButton("Close", null).show()
    }

    private fun showProviders() {
        if (busy || providerNames.isEmpty()) return
        AlertDialog.Builder(activity).setTitle("Model provider")
            .setSingleChoiceItems(providerNames.toTypedArray(), selected) { dialog, item ->
                dialog.dismiss()
                fire("provider", item)
            }.setNegativeButton("Cancel", null).show()
    }

    private fun fire(type: String) = actions.command(type, JSONObject())
    private fun fire(type: String, index: Int) {
        try { actions.command(type, JSONObject().put("index", index)) }
        catch (_: JSONException) { /* Integer values always serialize. */ }
    }

    private fun brand() = ImageView(activity).apply {
        setImageBitmap(logo)
        scaleType = ImageView.ScaleType.FIT_CENTER
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private fun column() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
    private fun dp(value: Int) = Math.round(activity.resources.displayMetrics.density * value)
    private fun markHeading(view: TextView) {
        view.setTypeface(null, Typeface.BOLD)
        if (Build.VERSION.SDK_INT >= 28) view.isAccessibilityHeading = true
    }
    private fun label(words: String, size: Int, color: Int) = TextView(activity).apply {
        text = words
        textSize = size.toFloat()
        setTextColor(color)
        if (Build.VERSION.SDK_INT >= 29) breakStrategy = LineBreaker.BREAK_STRATEGY_SIMPLE
    }
    // Transparent at rest; the bounded ripple and 48dp target remain native.
    private fun quietRipple() = RippleDrawable(ColorStateList.valueOf(0x33d5a4ff), null,
        GradientDrawable().apply { setColor(-1); cornerRadius = dp(12).toFloat() })

    private fun flatAction(name: String, action: () -> Unit) = Button(activity).apply {
        text = name
        setAllCaps(false)
        setTextColor(INK)
        textSize = 15f
        letterSpacing = 0f
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        stateListAnimator = null
        background = quietRipple()
        minWidth = dp(48); minimumWidth = dp(48)
        minHeight = dp(48); minimumHeight = dp(48)
        setPaddingRelative(dp(12), dp(6), dp(12), dp(6))
        setOnClickListener { action() }
    }

    private fun iconAction(name: String, newChat: Boolean, action: () -> Unit) = ImageButton(activity).apply {
        contentDescription = name
        if (Build.VERSION.SDK_INT >= 26) tooltipText = name
        background = quietRipple()
        stateListAnimator = null
        setPadding(0, 0, 0, 0)
        scaleType = ImageView.ScaleType.CENTER
        // Two simple, locally drawn toolbar symbols. No icon font or image dependency.
        setImageDrawable(object : Drawable() {
            private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = INK; strokeWidth = 1.8f; strokeCap = Paint.Cap.ROUND
            }
            override fun getIntrinsicWidth() = dp(24)
            override fun getIntrinsicHeight() = dp(24)
            override fun draw(canvas: Canvas) {
                val save = canvas.save()
                canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
                canvas.scale(bounds.width() / 24f, bounds.height() / 24f)
                if (newChat) {
                    canvas.drawLine(12f, 5f, 12f, 19f, ink)
                    canvas.drawLine(5f, 12f, 19f, 12f, ink)
                } else {
                    canvas.drawLine(4f, 8f, 20f, 8f, ink)
                    canvas.drawLine(4f, 16f, 15f, 16f, ink)
                }
                canvas.restoreToCount(save)
            }
            override fun setAlpha(alpha: Int) { ink.alpha = alpha; invalidateSelf() }
            override fun setColorFilter(colorFilter: ColorFilter?) { ink.colorFilter = colorFilter; invalidateSelf() }
            @Deprecated("Legacy Drawable format API") override fun getOpacity() = PixelFormat.TRANSLUCENT
        })
        setOnClickListener { action() }
    }

    private fun button(name: String, primary: Boolean, action: () -> Unit) = Button(activity).apply {
        setAllCaps(false)
        text = name
        setTextColor(if (primary) 0xff20122c.toInt() else INK)
        background = RippleDrawable(
            ColorStateList.valueOf(0x33d5a4ff), surface(if (primary) ACCENT else RAISED, if (primary) ACCENT else EDGE, 10), null,
        )
        stateListAnimator = null
        minWidth = dp(48)
        minimumWidth = dp(48)
        minHeight = dp(48)
        minimumHeight = dp(48)
        setPaddingRelative(dp(8), 0, dp(8), 0)
        setOnClickListener { action() }
    }
    private fun addText(host: LinearLayout, view: View, top: Int) {
        host.addView(view, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) })
    }
    private fun surface(fill: Int, line: Int, rounding: Int) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(rounding).toFloat()
        setStroke(dp(1), line)
    }

    /** Deterministic, screen-scaled chrome with no GPU, sensor or network dependency. */
    private class ChromeOrb(activity: Activity, private val purple: Boolean, private val allowMotion: () -> Boolean) : View(activity) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var moving = false
        private var pulse = false
        var lastDrawWasAnimated = false
            private set
        var drawSerial = 0L
            private set
        private var settleStart = -1L
        private var radius = 0f
        private var chrome: SweepGradient? = null
        private var shadow: RadialGradient? = null

        companion object {
            private val PURPLE = intArrayOf(
                0xff240a46.toInt(), 0xffcb73ff.toInt(), 0xff6924c9.toInt(), 0xfffbe5ff.toInt(),
                0xffa837f4.toInt(), 0xff260842.toInt(), 0xffe88aff.toInt(), 0xff240a46.toInt(),
            )
            private val SILVER = intArrayOf(
                0xff08090e.toInt(), 0xff2a303a.toInt(), 0xff07080b.toInt(), 0xffb4bccb.toInt(),
                0xff181c25.toInt(), 0xff030405.toInt(), 0xff798397.toInt(), 0xff08090e.toInt(),
            )
        }

        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

        fun motion(enabled: Boolean) { moving = enabled; invalidate() }
        fun setPulse(enabled: Boolean) { pulse = enabled; invalidate() }
        fun settle() {
            if (allowMotion() && ValueAnimator.areAnimatorsEnabled()) settleStart = SystemClock.uptimeMillis()
            invalidate()
        }
        override fun onWindowVisibilityChanged(visibility: Int) {
            super.onWindowVisibilityChanged(visibility)
            invalidate()
        }
        override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) {
            super.onSizeChanged(w, h, oldW, oldH)
            radius = minOf(w, h) * .40f
            if (radius > 0) {
                chrome = SweepGradient(w * .5f, h * .5f, if (purple) PURPLE else SILVER, null)
                shadow = RadialGradient(
                    w * .5f, h * .5f, radius, intArrayOf(0x00ffffff, 0x00ffffff, 0x99000000.toInt()),
                    floatArrayOf(0f, .60f, 1f), Shader.TileMode.CLAMP,
                )
            }
        }
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            var r = radius
            if (r <= 0f) return
            val x = width * .5f
            val y = height * .5f
            val now = SystemClock.uptimeMillis()
            val animate = moving && allowMotion() && ValueAnimator.areAnimatorsEnabled() && isShown && windowVisibility == VISIBLE
            val period = if (purple) (if (pulse) 1900L else 5200L) else 3800L
            val angle = if (animate) (now % period) * 360f / period else 36f
            if (animate && settleStart >= 0) {
                val ease = maxOf(0f, 1f - (now - settleStart) / 530f)
                r *= 1f + ease * .12f
            }
            paint.shader = chrome
            canvas.save()
            canvas.rotate(angle, x, y)
            canvas.drawCircle(x, y, r, paint)
            canvas.restore()
            paint.shader = shadow
            canvas.drawCircle(x, y, r, paint)
            paint.shader = null
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1f
            paint.color = if (purple) 0x99dc8cff.toInt() else 0x88b4bccb.toInt()
            canvas.drawCircle(x, y, r, paint)
            paint.style = Paint.Style.FILL
            lastDrawWasAnimated = animate
            drawSerial++
            if (animate) postInvalidateDelayed(32)
        }
    }

    private class PurpleStage : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun draw(canvas: Canvas) {
            val w = bounds.width().toFloat()
            val h = bounds.height().toFloat()
            if (w == 0f || h == 0f) return
            paint.shader = LinearGradient(0f, 0f, w, h, BASE, PANEL, Shader.TileMode.CLAMP)
            canvas.drawRect(bounds, paint)
            canvas.save()
            canvas.scale(w, h)
            paint.shader = RadialGradient(
                .92f, .21f, .72f, intArrayOf(0x8844245b.toInt(), 0x6644245b, 0x00aa61df, 0x339753d7, 0x0044245b),
                floatArrayOf(0f, .59f, .71f, .73f, 1f), Shader.TileMode.CLAMP,
            )
            canvas.drawRect(0f, 0f, 1f, 1f, paint)
            paint.shader = RadialGradient(
                .08f, .78f, .78f, intArrayOf(0xa4302047.toInt(), 0x70302047, 0x007e42c4, 0x307e42c4, 0x00302047),
                floatArrayOf(0f, .57f, .71f, .74f, 1f), Shader.TileMode.CLAMP,
            )
            canvas.drawRect(0f, 0f, 1f, 1f, paint)
            canvas.restore()
            paint.shader = null
        }

        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
        @Deprecated("Legacy Drawable format API") override fun getOpacity() = PixelFormat.OPAQUE
    }
}
