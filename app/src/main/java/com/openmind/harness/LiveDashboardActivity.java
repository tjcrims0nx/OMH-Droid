package com.openmind.harness;

import android.app.Activity;
import android.os.Bundle;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Toast;
import java.net.URI;

/** Displays the connected harness's OpenUI renderer and its live response stream. */
public final class LiveDashboardActivity extends Activity {
    private WebView dashboard;

    static URI address(String value) {
        URI url = URI.create(value.trim());
        boolean loopback = ("127.0.0.1".equals(url.getHost()) || (BuildConfig.DEBUG && "localhost".equals(url.getHost())))
                && "http".equalsIgnoreCase(url.getScheme());
        if ((!loopback && !"https".equalsIgnoreCase(url.getScheme())) || url.getHost() == null
                || url.getRawUserInfo() != null || url.getRawQuery() != null || url.getRawFragment() != null)
            throw new IllegalArgumentException("Invalid dashboard URL");
        return url;
    }

    private static int port(URI url) {
        if (url.getPort() != -1) return url.getPort();
        return "https".equalsIgnoreCase(url.getScheme()) ? 443 : 80;
    }

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        final URI origin = address(getIntent().getStringExtra("address"));
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        Button close = new Button(this);
        close.setText("Back to native chat");
        close.setOnClickListener(v -> finish());
        layout.addView(close);
        dashboard = new WebView(this);
        layout.addView(dashboard, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(layout);
        dashboard.getSettings().setAllowFileAccess(false);
        dashboard.getSettings().setAllowContentAccess(false);
        dashboard.getSettings().setJavaScriptEnabled(true);
        dashboard.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                try {
                    URI next = address(request.getUrl().toString());
                    return !origin.getScheme().equalsIgnoreCase(next.getScheme())
                            || !origin.getHost().equalsIgnoreCase(next.getHost()) || port(origin) != port(next);
                } catch (IllegalArgumentException e) { return true; }
            }
            @Override public boolean onRenderProcessGone(WebView view, android.webkit.RenderProcessGoneDetail detail) {
                layout.removeView(view);
                view.destroy();
                dashboard = null;
                Button retry = new Button(LiveDashboardActivity.this);
                retry.setText("Dashboard closed. Tap to reopen.");
                retry.setOnClickListener(v -> recreate());
                layout.addView(retry);
                return true;
            }
            @Override public void onReceivedError(WebView view, WebResourceRequest req, WebResourceError error) {
                if (req.isForMainFrame())
                    Toast.makeText(LiveDashboardActivity.this, "Could not reach the dashboard.", Toast.LENGTH_LONG).show();
            }
        });
        dashboard.loadUrl(origin.toASCIIString());
    }

    @Override protected void onDestroy() {
        if (dashboard != null) {
            dashboard.stopLoading();
            ((LinearLayout) dashboard.getParent()).removeView(dashboard);
            dashboard.destroy();
        }
        super.onDestroy();
    }
}
