package com.openmind.harness

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Bundle
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Toast
import java.net.URI

/** Explicit auxiliary view for the connected Harness OpenUI dashboard. Native chat is separate. */
class LiveDashboardActivity : Activity() {
    private var dashboard: WebView? = null

    companion object {
        @JvmStatic fun address(value: String): URI {
            val url = URI.create(value.trim())
            val loopback = (url.host == "127.0.0.1" || (BuildConfig.DEBUG && url.host == "localhost")) &&
                url.scheme.equals("http", ignoreCase = true)
            require((loopback || url.scheme.equals("https", ignoreCase = true)) && url.host != null &&
                url.rawUserInfo == null && url.rawQuery == null && url.rawFragment == null) {
                "Invalid dashboard URL"
            }
            return url
        }

        private fun port(url: URI): Int = if (url.port != -1) url.port
            else if (url.scheme.equals("https", ignoreCase = true)) 443 else 80
    }

    @SuppressLint("SetJavaScriptEnabled") // Required by this explicitly opened Harness dashboard.
    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        val origin = try {
            address(intent.getStringExtra("address") ?: "")
        } catch (_: IllegalArgumentException) {
            finish()
            return
        }
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; installCanonicalStage() }
        layout.addView(Button(this).apply {
            text = "Back to native chat"
            setOnClickListener { finish() }
        })
        val page = WebView(this)
        dashboard = page
        layout.addView(page, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(layout)
        page.settings.apply {
            allowFileAccess = false
            allowContentAccess = false
            javaScriptEnabled = true
        }
        page.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                try {
                    val next = address(request.url.toString())
                    !origin.scheme.equals(next.scheme, ignoreCase = true) ||
                        !origin.host.equals(next.host, ignoreCase = true) || port(origin) != port(next)
                } catch (_: IllegalArgumentException) { true }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                layout.removeView(view)
                view.destroy()
                dashboard = null
                layout.addView(Button(this@LiveDashboardActivity).apply {
                    text = "Dashboard closed. Tap to reopen."
                    setOnClickListener { recreate() }
                })
                return true
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) Toast.makeText(this@LiveDashboardActivity,
                    "Could not reach the dashboard.", Toast.LENGTH_LONG).show()
            }
        }
        page.loadUrl(origin.toASCIIString())
    }

    override fun onDestroy() {
        dashboard?.let { page ->
            page.stopLoading()
            (page.parent as? LinearLayout)?.removeView(page)
            page.destroy()
        }
        dashboard = null
        super.onDestroy()
    }
}
