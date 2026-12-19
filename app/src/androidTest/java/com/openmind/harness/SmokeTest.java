package com.openmind.harness;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.view.Surface;
import android.webkit.WebView;
import android.os.SystemClock;
import android.widget.TextView;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.UiDevice;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Emulator smoke tests for the OMH Android client.
 *
 * WHITE-BOX tests: they drive the app through its own Activity fields and
 * methods (same package, so package-private members are accessible)
 * instead of through UiAutomator/Espresso view lookups. The TCG software
 * emulator cannot support UI-automation frameworks at all — Espresso fails
 * on window focus (RootViewWithoutFocusException) and UiAutomator's
 * accessibility hierarchy never contains the views (30s polls find
 * nothing) — even though the app installs, launches, reaches RESUMED,
 * displays and never crashes. So these tests verify the app's real
 * behaviour directly: the dashboard view hierarchy exists with the right
 * title, provider config is stored (Keystore-encrypted key) and used,
 * the mock API replies arrive, credentials and conversations survive a
 * restart, rotation keeps the activity alive, and nothing crashes.
 * Screenshots still capture the real framebuffer.
 *
 * Covers: APK installation (implicit — the test runner installs the app),
 * cold startup, native dashboard, chat composer, custom provider
 * configuration, mock API response, credential persistence, conversation
 * recovery, screen rotation, and crash-free operation.
 *
 * The mock provider server (tests/mock-provider-server.py) must be running
 * on the CI host. The emulator reaches it at its own localhost:18080,
 * forwarded to the host by `adb reverse tcp:18080 tcp:18080` (the
 * 10.0.2.2 gateway refused connections even with the server alive).
 * NOTE: use the hostname "localhost", NOT the IP literal 127.0.0.1 —
 * Android's network security config treats them as different domains,
 * and only "localhost" (plus 10.0.2.2) is allowlisted for cleartext.
 * The app allows plain HTTP to 10.0.2.2/localhost in debug builds only.
 */
@RunWith(AndroidJUnit4.class)
public class SmokeTest {

    private static final String MOCK_URL = "http://localhost:18080";
    private static final String MOCK_KEY = "omh-test-mock-key";

    private UiDevice device;

    @Before
    public void setUp() {
        device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation());
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        ctx.getSharedPreferences("omh", Context.MODE_PRIVATE).edit().clear().commit();
    }

    /** Save a screenshot and upload it to the mock server on the host. */
    private void screenshot(String name) {
        try {
            Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
            File dir = ctx.getExternalFilesDir(null);
            if (dir == null) return;
            File png = new File(dir, name + ".png");
            device.takeScreenshot(png);
            // Upload to the mock server: Gradle uninstalls the app after the
            // test run, which deletes the external files dir, so adb pull
            // cannot retrieve screenshots. The mock server saves uploads
            // to ./uploads/ on the host, where CI collects them as artifacts.
            uploadToMockServer(png, name + ".png");
        } catch (Exception ignored) {
        }
    }

    /** POST a file's bytes to the mock server's /upload endpoint. */
    private void uploadToMockServer(File file, String name) {
        java.net.HttpURLConnection c = null;
        try {
            java.net.URL url = new java.net.URL(
                    MOCK_URL + "/upload?file=" + java.net.URLEncoder.encode(name, "UTF-8"));
            c = (java.net.HttpURLConnection) url.openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(10000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/octet-stream");
            byte[] bytes = java.nio.file.Files.readAllBytes(file.toPath());
            c.setFixedLengthStreamingMode(bytes.length);
            try (java.io.OutputStream out = c.getOutputStream()) {
                out.write(bytes);
            }
            // Drain the response so the connection completes.
            try (java.io.InputStream in = c.getInputStream()) {
                while (in.read() != -1) { /* drain */ }
            }
        } catch (Exception e) {
            // Log the failure (class + message only, never file content)
            // so a broken upload is diagnosable from logcat instead of
            // silently losing the screenshot.
            android.util.Log.w("SmokeTest",
                    "Screenshot upload failed for " + name + ": " + e);
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** Run a block on the main thread against the live activity and return a value. */
    private <T> T onActivity(ActivityScenario<MainActivity> scenario,
                             java.util.function.Function<MainActivity, T> block) {
        AtomicReference<T> out = new AtomicReference<>();
        scenario.onActivity(a -> out.set(block.apply(a)));
        return out.get();
    }

    /** Poll the real launch WebView rather than the detached fallback controls. */
    private void untilHome(ActivityScenario<MainActivity> scenario, String expression) {
        long end = SystemClock.uptimeMillis() + 25000;
        do {
            java.util.concurrent.ArrayBlockingQueue<String> result = new java.util.concurrent.ArrayBlockingQueue<>(1);
            scenario.onActivity(a -> {
                OpenUiHome home = a.openUi;
                if (home == null) result.offer("fallback");
                else home.evaluateJavascript(expression, answer -> result.offer(answer == null ? "null" : answer));
            });
            try {
                String answer = result.poll(3, java.util.concurrent.TimeUnit.SECONDS);
                if ("true".equals(answer)) return;
                if ("fallback".equals(answer)) throw new AssertionError("OpenUI used the native fallback");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
            SystemClock.sleep(100);
        } while (SystemClock.uptimeMillis() < end);
        throw new AssertionError("OpenUI did not reach: " + expression);
    }

    private void assertDashboard(ActivityScenario<MainActivity> scenario) {
        untilHome(scenario, "location.href.endsWith('/index.html') && !!document.querySelector('#composer') "
                + "&& document.querySelectorAll('#provider option').length === 2 "
                + "&& getComputedStyle(document.querySelector('aside')).display === (innerWidth >= 700 ? 'block' : 'none')");
    }

    /**
     * Configure the provider exactly as the Settings dialog does: store the
     * URL + model in SharedPreferences and the key Keystore-encrypted.
     * The prefix follows the spinner selection (openai / anthropic).
     */
    private void configureProvider(ActivityScenario<MainActivity> scenario,
                                   String url, String model, String key) {
        onActivity(scenario, a -> {
            try {
                String p = a.prefix();
                // Key format MUST match the app exactly: prefix + "url" /
                // "model" / "key" with NO dot (e.g. "openaiurl"). The app
                // reads p+"url" in submit()/configure(); dotted keys are
                // never read, so submit() would find empty config and open
                // the Settings dialog instead of calling the API.
                a.prefs.edit()
                        .putString(p + "url", url)
                        .putString(p + "model", model)
                        .putString(p + "key", a.encrypt(key))
                        .commit();
            } catch (Exception e) {
                throw new AssertionError("Failed to store provider config", e);
            }
            return null;
        });
    }

    /** Type a message in the composer and submit it (the real send path). */
    private void sendMessage(ActivityScenario<MainActivity> scenario, String text) {
        onActivity(scenario, a -> {
            a.submit(text);
            return null;
        });
    }

    /** Poll the persisted conversation history until it contains the text. */
    private void waitForHistory(ActivityScenario<MainActivity> scenario,
                                String text, long timeoutMs) {
        long end = SystemClock.uptimeMillis() + timeoutMs;
        while (true) {
            String h = onActivity(scenario, a -> a.history.toString());
            if (h != null && h.contains(text)) return;
            if (SystemClock.uptimeMillis() > end) {
                throw new AssertionError("Timed out waiting for history to contain: " + text
                        + " (history: " + h + ")");
            }
            SystemClock.sleep(500);
        }
    }

    /** Read a persisted preference (main thread). */
    private String pref(ActivityScenario<MainActivity> scenario, String key) {
        return onActivity(scenario, a -> a.prefs.getString(key, null));
    }

    @Test
    public void onlyApprovalGatedMcpActivityIsRegistered() throws Exception {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        android.content.pm.PackageManager pm = ctx.getPackageManager();
        android.content.ComponentName approved = new android.content.ComponentName(ctx, McpEvidenceActivity.class);
        android.content.pm.ActivityInfo info = pm.getActivityInfo(approved, 0);
        org.junit.Assert.assertTrue("Approval activity must be enabled", info.enabled);
        org.junit.Assert.assertFalse("Approval activity must not be exported", info.exported);
        android.content.ComponentName obsolete = new android.content.ComponentName(
                ctx.getPackageName(), ctx.getPackageName() + ".McpSettingsActivity");
        try {
            pm.getActivityInfo(obsolete, android.content.pm.PackageManager.MATCH_DISABLED_COMPONENTS);
            org.junit.Assert.fail("Obsolete MCP activity must not be registered, even disabled");
        } catch (android.content.pm.PackageManager.NameNotFoundException expected) {
            // The old ungated activity must not be available through an Intent.
        }
    }

    @Test
    public void dashboardComposerAndKeyboard() {
        try (ActivityScenario<MainActivity> scenario =
                     ActivityScenario.launch(MainActivity.class)) {
            // Cold startup + native dashboard.
            assertDashboard(scenario);
            untilHome(scenario, "document.querySelector('#startup').hidden "
                    + "&& getComputedStyle(document.querySelector('.stage')).backgroundColor === 'rgb(16, 13, 23)' "
                    + "&& !!document.querySelector('.composer .orb-black[aria-hidden=true]') "
                    + "&& document.querySelector('.hero .brand').naturalWidth > 0");
            untilHome(scenario, "(() => { const b = [...document.querySelectorAll('.suggestions button')]"
                    + ".find(el => el.textContent.includes('Plan a project')); if (!b) return false; b.click(); return true })()");
            untilHome(scenario, "document.querySelector('#composer').value === 'Plan a project'");
            // Exercise the actual React composer, not a detached native widget.
            untilHome(scenario, "(() => { const t = document.querySelector('#composer'); "
                    + "Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype,'value').set.call(t,'Hello smoke test'); "
                    + "t.dispatchEvent(new Event('input', {bubbles:true})); return true })()");
            untilHome(scenario, "document.querySelector('#composer').value === 'Hello smoke test' "
                    + "&& !document.querySelector('button[aria-label=Send]').disabled");
            screenshot("01-dashboard-composer");
        }
    }

    @Test
    public void providerConfigurationAndMockOpenAIReply() {
        try (ActivityScenario<MainActivity> scenario =
                     ActivityScenario.launch(MainActivity.class)) {
            assertDashboard(scenario);
            // Custom provider configuration (OpenAI-compatible, the default).
            configureProvider(scenario, MOCK_URL, "mock-openai-model", MOCK_KEY);
            screenshot("02-provider-configured");
            // Mock API response.
            sendMessage(scenario, "Hello mock OpenAI");
            waitForHistory(scenario, "mock openai reply", 30000);
            screenshot("03-openai-reply");
        }
    }

    @Test
    public void openUiLaunchSendsThroughBridgeAndKeepsChatsSeparate() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            assertDashboard(scenario);
            configureProvider(scenario, MOCK_URL, "mock-openai-model", MOCK_KEY);
            untilHome(scenario, "(() => { const t = document.querySelector('#composer'); "
                    + "Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype,'value').set.call(t,'Hello OpenUI'); "
                    + "t.dispatchEvent(new Event('input', {bubbles:true})); return true })()");
            untilHome(scenario, "(() => { const b = document.querySelector('button[aria-label=Send]'); "
                    + "if (b.disabled) return false; b.click(); return true })()");
            untilHome(scenario, "document.querySelector('.assistant .bubble')?.textContent.includes('mock openai reply') "
                    + "&& document.querySelector('#composer').value === ''");
            untilHome(scenario, "document.querySelectorAll('article.assistant .orb-purple[data-drifting=true]').length === 1 "
                    + "&& !document.querySelector('.assistant-waiting') && !!document.querySelector('.composer .orb-black')");
            screenshot("08-openui-native-launch-reply");
            untilHome(scenario, "(() => { const menu = document.querySelector('.menu-trigger'); "
                    + "if (innerWidth < 700 && menu.getAttribute('aria-expanded') !== 'true') menu.click(); "
                    + "const b = Array.from(document.querySelectorAll('.new-chat')).find(x => x.offsetWidth > 0); "
                    + "if (!b || b.disabled) return false; b.click(); return true })()");
            untilHome(scenario, "!!document.querySelector('.hero') && !document.querySelector('.bubble')");
        }
    }

    @Test
    public void providerConfigurationAndMockAnthropicReply() {
        try (ActivityScenario<MainActivity> scenario =
                     ActivityScenario.launch(MainActivity.class)) {
            assertDashboard(scenario);
            // Select Anthropic in the provider spinner, then configure it.
            onActivity(scenario, a -> {
                a.selectProvider(1);
                return null;
            });
            String p = onActivity(scenario, MainActivity::prefix);
            if (!"anthropic".equals(p)) {
                throw new AssertionError("Provider prefix wrong after selecting Anthropic: " + p);
            }
            configureProvider(scenario, MOCK_URL, "mock-anthropic-model", MOCK_KEY);
            // Mock API response (Anthropic protocol).
            sendMessage(scenario, "Hello mock Anthropic");
            waitForHistory(scenario, "mock anthropic reply", 30000);
            screenshot("04-anthropic-reply");
        }
    }

    @Test
    public void credentialPersistenceAndConversationRecovery() {
        ActivityScenario<MainActivity> scenario =
                ActivityScenario.launch(MainActivity.class);
        assertDashboard(scenario);
        configureProvider(scenario, MOCK_URL, "mock-openai-model", MOCK_KEY);
        sendMessage(scenario, "Hello mock OpenAI");
        waitForHistory(scenario, "mock openai reply", 30000);
        // Full restart: close and relaunch the activity.
        scenario.close();
        scenario = ActivityScenario.launch(MainActivity.class);
        // Conversation recovery: the earlier exchange is still shown.
        waitForHistory(scenario, "Hello mock OpenAI", 10000);
        waitForHistory(scenario, "mock openai reply", 10000);
        // Credential persistence: the stored key still decrypts, and the
        // URL + model are still in SharedPreferences.
        String url = pref(scenario, "openaiurl");
        String model = pref(scenario, "openaimodel");
        if (!MOCK_URL.equals(url)) {
            throw new AssertionError("Persisted URL wrong: " + url);
        }
        if (!"mock-openai-model".equals(model)) {
            throw new AssertionError("Persisted model wrong: " + model);
        }
        String key = onActivity(scenario, a -> {
            try {
                return a.decrypt(a.prefs.getString("openaikey", ""));
            } catch (Exception e) {
                throw new AssertionError("Stored key does not decrypt", e);
            }
        });
        if (!MOCK_KEY.equals(key)) {
            throw new AssertionError("Persisted key wrong");
        }
        screenshot("05-persistence-recovery");
        scenario.close();
    }

    private void assertRotationLayout(ActivityScenario<MainActivity> scenario, boolean landscape) {
        int expected = landscape ? Configuration.ORIENTATION_LANDSCAPE : Configuration.ORIENTATION_PORTRAIT;
        long deadline = SystemClock.uptimeMillis() + 10000;
        while (onActivity(scenario, a -> a.getResources().getConfiguration().orientation) != expected) {
            if (SystemClock.uptimeMillis() > deadline) {
                throw new AssertionError("Android never reached the requested orientation: " + expected);
            }
            SystemClock.sleep(100);
        }
        assertDashboard(scenario);
        untilHome(scenario, "(() => { "
                + "const viewport = window.visualViewport; "
                + "const visible = (selector) => { "
                + "const el = document.querySelector(selector); if (!el) return false; "
                + "const r = el.getBoundingClientRect(); "
                + "return r.width > 0 && r.height > 0 && r.left >= -1 && r.top >= -1 "
                + "&& r.right <= viewport.width + 1 && r.bottom <= viewport.height + 1; }; "
                + "return matchMedia('(orientation: " + (landscape ? "landscape" : "portrait") + ")').matches "
                + "&& document.querySelector('#composer').value === 'Rotation draft' "
                + "&& visible('header') && visible('#provider') && visible('.settings') "
                + "&& visible('.composer') && visible('#composer') && visible('button.send') "
                + "&& (innerWidth >= 700 ? visible('aside') && !visible('.menu-trigger') "
                + ": !visible('aside') && visible('.menu-trigger')); })()");
    }

    private Bitmap settledRotationFrame(ActivityScenario<MainActivity> scenario, boolean landscape)
            throws Exception {
        long deadline = SystemClock.uptimeMillis() + 20000;
        do {
            java.util.concurrent.ArrayBlockingQueue<android.graphics.Point> point =
                    new java.util.concurrent.ArrayBlockingQueue<>(1);
            scenario.onActivity(a -> {
                WebView web = a.openUi;
                int[] location = new int[2];
                web.getLocationOnScreen(location);
                int width = web.getWidth();
                web.evaluateJavascript("(() => { const b = document.querySelector('button.send'); "
                        + "if (!b || b.disabled) return null; const r = b.getBoundingClientRect(); "
                        + "return [(r.left + r.width * .24) / innerWidth, "
                        + "(r.top + r.height * .28) / innerWidth]; })()", value -> {
                    try {
                        org.json.JSONArray position = new org.json.JSONArray(value);
                        point.offer(new android.graphics.Point(location[0] + (int) (width * position.getDouble(0)),
                                location[1] + (int) (width * position.getDouble(1))));
                    } catch (org.json.JSONException ignored) {
                        point.offer(new android.graphics.Point(-1, -1));
                    }
                });
            });
            android.graphics.Point p = point.poll(3, TimeUnit.SECONDS);
            Bitmap frame = InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
            if (frame != null) {
                if (p != null && p.x >= 0 && p.y >= 0
                        && p.x < frame.getWidth() && p.y < frame.getHeight()
                        && landscape == (frame.getWidth() > frame.getHeight())) {
                    // The desktop enabled send button is #d5a4ff. Require its filled pixels at the
                    // new viewport position, not just an orientation-correct screenshot size.
                    int pixel = frame.getPixel(p.x, p.y);
                    if (Math.abs(android.graphics.Color.red(pixel) - 213) < 12
                            && Math.abs(android.graphics.Color.green(pixel) - 164) < 12
                            && Math.abs(android.graphics.Color.blue(pixel) - 255) < 12) {
                        return frame;
                    }
                }
                frame.recycle();
            }
            SystemClock.sleep(250);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError("Send button never appeared at its expected position in the emulator framebuffer");
    }

    private void captureRotation(ActivityScenario<MainActivity> scenario, boolean landscape, String stage)
            throws Exception {
        CountDownLatch drawn = new CountDownLatch(1);
        scenario.onActivity(a -> a.openUi.postVisualStateCallback(0, new WebView.VisualStateCallback() {
            @Override public void onComplete(long requestId) {
                a.openUi.postOnAnimation(() -> a.openUi.postOnAnimation(drawn::countDown));
            }
        }));
        org.junit.Assert.assertTrue("WebView did not draw after rotation", drawn.await(10, TimeUnit.SECONDS));
        assertRotationLayout(scenario, landscape);
        String name = "rotation-" + stage + "-" + (landscape ? "landscape" : "portrait") + ".png";
        Bitmap frame = settledRotationFrame(scenario, landscape);
        try {
            org.junit.Assert.assertEquals("Screenshot is still in the old orientation",
                    landscape, frame.getWidth() > frame.getHeight());
            HttpURLConnection upload = (HttpURLConnection) new URL(MOCK_URL + "/upload?file=" + name).openConnection();
            try {
                upload.setConnectTimeout(10000);
                upload.setReadTimeout(10000);
                upload.setRequestMethod("POST");
                upload.setDoOutput(true);
                upload.setRequestProperty("Content-Type", "application/octet-stream");
                java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
                org.junit.Assert.assertTrue(frame.compress(Bitmap.CompressFormat.PNG, 100, bytes));
                upload.setFixedLengthStreamingMode(bytes.size());
                try (java.io.OutputStream out = upload.getOutputStream()) {
                    bytes.writeTo(out);
                }
                org.junit.Assert.assertEquals("Could not upload " + name, 200, upload.getResponseCode());
            } finally {
                upload.disconnect();
            }
        } finally {
            frame.recycle();
        }
    }


    @Test
    public void openUiRendererFailureRetryPreservesChatsAndCredentials() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            assertDashboard(scenario);
            configureProvider(scenario, MOCK_URL, "mock-openai-model", MOCK_KEY);
            sendMessage(scenario, "Before renderer failure");
            waitForHistory(scenario, "mock openai reply", 30000);
            untilHome(scenario, "document.querySelector('.assistant .bubble')?.textContent.includes('mock openai reply')");
            String history = pref(scenario, "history");
            String threads = pref(scenario, "nativeChatThreads");
            String encryptedKey = pref(scenario, "openaikey");
            org.junit.Assert.assertNotNull(threads);
            org.junit.Assert.assertNotNull(encryptedKey);
            org.junit.Assert.assertNotEquals(MOCK_KEY, encryptedKey);
            // Exercise the actual WebView renderer-loss callback, not a direct
            // invocation of the recovery screen. Both CI emulators run API 34.
            onActivity(scenario, a -> {
                org.junit.Assert.assertTrue("Renderer termination requires API 29+", android.os.Build.VERSION.SDK_INT >= 29);
                android.webkit.WebViewRenderProcess renderer = a.openUi.getWebViewRenderProcess();
                org.junit.Assert.assertNotNull("No separate WebView renderer", renderer);
                org.junit.Assert.assertTrue("Renderer termination failed", renderer.terminate());
                return null;
            });
            long deadline = SystemClock.uptimeMillis() + 20000;
            while (!onActivity(scenario, a -> a.openUi == null)) {
                if (SystemClock.uptimeMillis() > deadline) throw new AssertionError("Renderer failure callback never arrived");
                SystemClock.sleep(100);
            }
            android.graphics.Point retry = onActivity(scenario, a -> {
                android.view.ViewGroup content = a.findViewById(android.R.id.content);
                org.junit.Assert.assertEquals(1, content.getChildCount());
                org.junit.Assert.assertTrue(content.getChildAt(0) instanceof android.widget.LinearLayout);
                android.widget.LinearLayout screen = (android.widget.LinearLayout) content.getChildAt(0);
                org.junit.Assert.assertEquals("Recovery must not expose chat fields", 2, screen.getChildCount());
                org.junit.Assert.assertEquals(2, screen.getChildCount());
                org.junit.Assert.assertEquals("OpenUI unavailable. Your saved chats are unchanged.",
                        ((TextView) screen.getChildAt(0)).getText().toString());
                android.widget.Button button = (android.widget.Button) screen.getChildAt(1);
                org.junit.Assert.assertEquals("Retry OpenUI", button.getText().toString());
                org.junit.Assert.assertTrue(button.isShown() && button.isEnabled());
                android.graphics.Rect bounds = new android.graphics.Rect();
                org.junit.Assert.assertTrue(button.getGlobalVisibleRect(bounds));
                return new android.graphics.Point(bounds.centerX(), bounds.centerY());
            });
            org.junit.Assert.assertEquals(history, pref(scenario, "history"));
            org.junit.Assert.assertEquals(threads, pref(scenario, "nativeChatThreads"));
            org.junit.Assert.assertEquals(encryptedKey, pref(scenario, "openaikey"));
            org.junit.Assert.assertTrue("Retry tap failed", device.click(retry.x, retry.y));
            deadline = SystemClock.uptimeMillis() + 20000;
            while (!onActivity(scenario, a -> a.openUi != null)) {
                if (SystemClock.uptimeMillis() > deadline) throw new AssertionError("Retry did not create OpenUI");
                SystemClock.sleep(100);
            }
            assertDashboard(scenario);
            untilHome(scenario, "Array.from(document.querySelectorAll('.bubble')).some(e => e.textContent === 'Before renderer failure') "
                    + "&& document.querySelector('.assistant .bubble')?.textContent.includes('mock openai reply')");
            org.junit.Assert.assertEquals(history, pref(scenario, "history"));
            org.junit.Assert.assertEquals(threads, pref(scenario, "nativeChatThreads"));
            org.junit.Assert.assertEquals(encryptedKey, pref(scenario, "openaikey"));
            org.junit.Assert.assertEquals(MOCK_URL, pref(scenario, "openaiurl"));
            org.junit.Assert.assertEquals("mock-openai-model", pref(scenario, "openaimodel"));
            onActivity(scenario, a -> {
                try { org.junit.Assert.assertEquals(MOCK_KEY, a.decrypt(a.prefs.getString("openaikey", ""))); }
                catch (Exception failure) { throw new AssertionError("Credential unusable after retry", failure); }
                return null;
            });
            untilHome(scenario, "(() => { const t = document.querySelector('#composer'); "
                    + "Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype,'value').set.call(t,'After renderer recovery'); "
                    + "t.dispatchEvent(new Event('input', {bubbles:true})); return true })()");
            untilHome(scenario, "(() => { const b = document.querySelector('button[aria-label=Send]'); "
                    + "if (b.disabled) return false; b.click(); return true })()");
            untilHome(scenario, "Array.from(document.querySelectorAll('.user .bubble')).some(e => e.textContent === 'After renderer recovery') "
                    + "&& document.querySelectorAll('.assistant .bubble').length === 2 "
                    + "&& Array.from(document.querySelectorAll('.assistant .bubble')).every(e => e.textContent.includes('mock openai reply'))");
        }
    }

    @Test
    public void screenRotation() throws Exception {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            device.setOrientationNatural();
            try {
                assertDashboard(scenario);
                // Pixel Tablet's natural orientation is landscape, unlike the Pixel phone.
                // Display rotation, not the assumption that ROTATION_0 means portrait,
                // determines which direction each device will turn.
                untilHome(scenario, "(() => { const t = document.querySelector('#composer'); "
                        + "Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype,'value').set.call(t,'Rotation draft'); "
                        + "t.dispatchEvent(new Event('input', {bubbles:true})); return true })()");
                boolean naturalLandscape = onActivity(scenario, a -> {
                    int rotation = a.getWindowManager().getDefaultDisplay().getRotation();
                    boolean landscape = a.getResources().getConfiguration().orientation
                            == Configuration.ORIENTATION_LANDSCAPE;
                    return (rotation == Surface.ROTATION_0 || rotation == Surface.ROTATION_180)
                            ? landscape : !landscape;
                });
                assertRotationLayout(scenario, naturalLandscape);
                captureRotation(scenario, naturalLandscape, "start");
                device.setOrientationLeft();
                assertRotationLayout(scenario, !naturalLandscape);
                captureRotation(scenario, !naturalLandscape, "turned");
                device.setOrientationNatural();
                assertRotationLayout(scenario, naturalLandscape);
                captureRotation(scenario, naturalLandscape, "returned");
            } finally {
                device.unfreezeRotation();
            }
        }
    }
}
