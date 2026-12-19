package com.openmind.harness;

import android.net.Uri;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebMessage;
import android.webkit.WebMessagePort;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Collections;

import org.json.JSONObject;

/** Hosts only APK-bundled React code. The live remote dashboard never gets a native port. */
final class OpenUiHome extends WebView {
    private static final Uri ORIGIN = Uri.parse("https://appassets.androidplatform.net");
    static final String HOME = ORIGIN + "/index.html";
    private final MainActivity owner;
    private WebMessagePort nativePort;
    private boolean disposed;
    private boolean ready;

    OpenUiHome(MainActivity owner) {
        super(owner);
        this.owner = owner;
        setBackgroundColor(0xff100d17);
        getSettings().setJavaScriptEnabled(true);
        getSettings().setAllowFileAccess(false);
        getSettings().setAllowContentAccess(false);
        setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                String path = uri.getEncodedPath();
                if (!"GET".equals(request.getMethod()) || !ORIGIN.getScheme().equals(uri.getScheme())
                        || !ORIGIN.getEncodedAuthority().equals(uri.getEncodedAuthority()) || path == null
                        || uri.getEncodedQuery() != null
                        || (request.isForMainFrame() && !"/index.html".equals(path))
                        || (!"/index.html".equals(path) && !path.matches("/assets/[A-Za-z0-9][A-Za-z0-9_.-]*[.](js|css|woff2|svg|webp)"))) {
                    return denied();
                }
                String mime = path.endsWith(".js") ? "application/javascript"
                        : path.endsWith(".css") ? "text/css"
                        : path.endsWith(".woff2") ? "font/woff2"
                        : path.endsWith(".webp") ? "image/webp"
                        : path.endsWith(".svg") ? "image/svg+xml"
                        : path.endsWith(".html") ? "text/html" : "application/octet-stream";
                try {
                    return new WebResourceResponse(mime, "UTF-8", owner.getAssets().open("openui" + path));
                } catch (IOException missing) {
                    if (request.isForMainFrame()) view.post(owner::showOpenUiFailure);
                    return denied();
                }
            }

            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return true;
            }

            @Override public void onPageFinished(WebView view, String url) {
                if (disposed || !HOME.equals(url) || nativePort != null) return;
                try {
                    WebMessagePort[] channel = view.createWebMessageChannel();
                    nativePort = channel[0];
                    nativePort.setWebMessageCallback(new WebMessagePort.WebMessageCallback() {
                        @Override public void onMessage(WebMessagePort port, WebMessage message) {
                            if (!disposed) {
                                ready = true;
                                owner.handleHomeMessage(message.getData());
                            }
                        }
                    });
                    view.postWebMessage(new WebMessage("omh-home", new WebMessagePort[]{channel[1]}), ORIGIN);
                } catch (RuntimeException unavailable) {
                    owner.showOpenUiFailure();
                }
            }

            @Override public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                owner.showOpenUiFailure();
                return true;
            }

            @Override public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request.isForMainFrame()) owner.showOpenUiFailure();
            }
        });
    }

    void start() {
        loadUrl(HOME);
        postDelayed(() -> {
            if (!disposed && !ready) owner.showOpenUiFailure();
        }, 20000);
    }

    void publish(JSONObject state) {
        if (!disposed && nativePort != null) nativePort.postMessage(new WebMessage(state.toString()));
    }

    void dispose() {
        if (disposed) return;
        disposed = true;
        if (nativePort != null) { nativePort.close(); nativePort = null; }
        if (getParent() instanceof android.view.ViewGroup) ((android.view.ViewGroup) getParent()).removeView(this);
        destroy();
    }

    private static WebResourceResponse denied() {
        return new WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden",
                Collections.emptyMap(), new ByteArrayInputStream(new byte[0]));
    }
}
