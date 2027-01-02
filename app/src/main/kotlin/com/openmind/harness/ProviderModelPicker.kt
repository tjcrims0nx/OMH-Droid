package com.openmind.harness

import android.app.Activity
import android.app.AlertDialog
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/** This picker only edits the existing settings form. Its catalog never changes the saved model. */
internal class ProviderModelPicker(
    private val owner: Activity, private val form: LinearLayout,
    private val provider: PersonalProvider, private val uriField: EditText?, private val model: EditText,
    private val credential: EditText, private val parent: AlertDialog, private val savedKey: (String) -> String
) {
    private val discover = Button(owner).apply { text = "Discover models" }
    private val choose = Button(owner).apply { text = "Choose a discovered model" }
    private val notice = TextView(owner).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    private var call: ProviderModels.Call? = null
    private var revision = 0
    private var results: List<String> = emptyList()
    // A restored selection belongs to the saved account just like a popup
    // choice. A manually entered replacement may precede the new key.
    private var pickedModel: String? = model.text.toString().takeIf { it.isNotEmpty() }
    private var modal: AlertDialog? = null
    private var closed = false

    private fun uri() = provider.fixedBase ?: uriField?.text?.toString().orEmpty()
    private fun route() = ProviderModels.Destination.resolve(provider, uri())
    private fun current(at: Int) = !closed && at == revision && parent.isShowing && !owner.isDestroyed && !owner.isFinishing

    private var pending: Runnable? = null
    private fun unschedule() {
        pending?.let { form.removeCallbacks(it) }
        pending = null
    }
    private fun schedule(delay: Long) {
        unschedule()
        val at = revision
        val work = Runnable {
            if (!current(at) || call != null) return@Runnable
            val site = route() ?: return@Runnable
            val key = try { credential.text.toString().ifEmpty { savedKey(uri()) } } catch (_: Exception) { "" }
            if (key.isEmpty()) notice.text = "Enter the API key for this provider and URL."
            else load(site, key, at)
        }
        pending = work
        form.postDelayed(work, delay)
    }
    private fun reset() {
        unschedule()
        revision++
        val old = call
        call = null
        if (old != null) old.cancel()
        modal?.dismiss()
        modal = null
        results = emptyList()
        choose.visibility = View.GONE
        val site = route()
        discover.isEnabled = site != null
        notice.text = if (site == null) "Automatic lookup is unavailable for this URL. Enter the model ID manually."
            else "Models load automatically using this key at " + site.target(null).authority + ". You can also enter a model ID."
    }

    private fun watch(field: EditText, changed: () -> Unit) = field.addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = changed()
        override fun afterTextChanged(s: Editable?) {}
    })

    init {
        form.addView(discover); form.addView(choose); form.addView(notice)
        watch(credential) {
            if (model.text.toString() == pickedModel) model.setText("")
            pickedModel = null
            reset()
            // Clearing a temporary replacement restores only the exact saved account.
            schedule(850)
        }
        if (uriField != null) watch(uriField) {
            // A newly typed key or a model from the old URI must not follow an address edit.
            if (credential.length() > 0) credential.setText("")
            pickedModel = null
            if (model.length() > 0) model.setText("")
            reset()
            schedule(850)
        }
        reset()
        schedule(300)
        choose.setOnClickListener {
            if (results.isEmpty() || closed) return@setOnClickListener
            val at = revision
            val snapshot = results.toTypedArray()
            modal = AlertDialog.Builder(owner).setTitle(provider.label + " · " + route()?.target(null)?.authority)
                .setSingleChoiceItems(snapshot, snapshot.indexOf(model.text.toString())) { dialog, i ->
                    dialog.dismiss()
                    if (current(at) && i in snapshot.indices) {
                        pickedModel = snapshot[i]
                        model.setText(snapshot[i]); model.setSelection(model.length())
                        notice.text = "Selected " + snapshot[i] + ". Tap Save to apply."
                    }
                }.setNegativeButton("Cancel", null).show().withCanonicalStage()
        }
        discover.setOnClickListener { schedule(0) }
    }

    private fun load(site: ProviderModels.Destination, key: String, at: Int) {
        val worker = ProviderModels.Call()
        call?.cancel(); call = worker
        results = emptyList(); choose.visibility = View.GONE
        discover.isEnabled = false; notice.text = "Looking up models…"
        Thread({
            var found: ProviderModels.Result? = null
            val message = try {
                val r = worker.run(site, key)
                found = r
                if (r.ids.isEmpty()) "No matching models were returned. Enter a model ID manually."
                else (if (r.partial) "Showing a partial list: " else "Listed by this provider: ") +
                    r.ids.size + ". Choose a model or enter its ID. Listing does not guarantee chat access or free use."
            } catch (e: ProviderModels.Status) {
                when (e.code) {
                    401, 403 -> "The provider declined catalog access. Check this key’s permissions or enter a model ID."
                    404, 405 -> "This endpoint does not offer a model catalog. Enter the model ID manually."
                    429, 503 -> "Model lookup is temporarily unavailable (HTTP " + e.code + "). Retry later or enter a model ID."
                    else -> "Model lookup was not accepted (HTTP " + e.code + "). Enter a model ID manually."
                }
            } catch (_: Exception) { "Couldn’t read this provider’s model list. Retry or enter a model ID manually." }
            owner.runOnUiThread {
                if (current(at) && call === worker) {
                    call = null
                    results = found?.ids.orEmpty()
                    choose.visibility = if (results.isEmpty()) View.GONE else View.VISIBLE
                    discover.isEnabled = true
                    notice.text = message
                }
            }
        }, "omh-model-catalog").start()
    }

    fun close() {
        closed = true; revision++
        unschedule()
        call?.cancel(); call = null
        modal?.dismiss(); modal = null; results = emptyList()
    }
}
