package com.openmind.harness;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.view.Surface;
import android.os.SystemClock;
import android.widget.TextView;
import android.widget.EditText;
import android.view.View;
import android.view.ViewGroup;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.UiDevice;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.IOException;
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
    private ActivityScenario<MainActivity> movingScenario;
    private MainActivity movingActivity;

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
        if (scenario == movingScenario) {
            // ActivityScenario.onActivity waits for global main-queue idle before
            // dispatching. A slow, continuously animating tablet may never idle
            // and runs out the server-side text gate. Enqueue just this probe.
            MainActivity activity = movingActivity;
            java.util.concurrent.FutureTask<T> read = new java.util.concurrent.FutureTask<>(() -> {
                if (activity.isDestroyed() || activity.isFinishing())
                    throw new AssertionError("The animated activity ended before observation");
                return block.apply(activity);
            });
            android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
            org.junit.Assert.assertTrue("animated workspace main looper accepts the probe", main.post(read));
            try {
                return read.get(5, TimeUnit.SECONDS);
            } catch (java.util.concurrent.TimeoutException deadline) {
                read.cancel(false);
                throw new AssertionError("Animated workspace main looper did not run a probe within 5 seconds", deadline);
            } catch (java.util.concurrent.ExecutionException failure) {
                Throwable cause = failure.getCause();
                if (cause instanceof Error) throw (Error) cause;
                if (cause instanceof RuntimeException) throw (RuntimeException) cause;
                throw new AssertionError("Animated workspace probe failed", cause);
            } catch (InterruptedException stopped) {
                read.cancel(false);
                Thread.currentThread().interrupt();
                throw new AssertionError("Animated workspace probe interrupted", stopped);
            }
        }
        AtomicReference<T> out = new AtomicReference<>();
        scenario.onActivity(a -> out.set(block.apply(a)));
        return out.get();
    }

    private void untilNative(ActivityScenario<MainActivity> scenario,
                             java.util.function.Predicate<MainActivity> check, String expectation) {
        long end = SystemClock.uptimeMillis() + 25000;
        do {
            if (onActivity(scenario, check::test)) return;
            SystemClock.sleep(100);
        } while (SystemClock.uptimeMillis() < end);
        throw new AssertionError("Android native UI did not reach: " + expectation);
    }

    private static View screen(MainActivity activity) {
        return activity.getWindow().getDecorView().findViewWithTag(NativeChatScreen.TAG_SCREEN);
    }

    private static View tag(MainActivity activity, String tag) {
        View root = screen(activity);
        return root == null ? null : root.findViewWithTag(tag);
    }

    private static TextView withText(View parent, String expected) {
        if (parent instanceof TextView && expected.contentEquals(((TextView) parent).getText())) return (TextView) parent;
        if (parent instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) parent;
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView found = withText(group.getChildAt(i), expected);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static int countTag(View view, String tag) {
        if (view == null) return 0;
        int count = tag.equals(view.getTag()) ? 1 : 0;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) count += countTag(group.getChildAt(i), tag);
        }
        return count;
    }

    private static boolean containsButton(View view) {
        if (view instanceof android.widget.Button) return true;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) if (containsButton(group.getChildAt(i))) return true;
        }
        return false;
    }

    private static boolean visible(View view) {
        android.graphics.Rect frame = new android.graphics.Rect();
        return view != null && view.isShown() && view.getGlobalVisibleRect(frame)
                && frame.width() > 0 && frame.height() > 0;
    }

    private static boolean containsWebView(View node) {
        if (node instanceof android.webkit.WebView) return true;
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) if (containsWebView(group.getChildAt(i))) return true;
        }
        return false;
    }

    private void assertDashboard(ActivityScenario<MainActivity> scenario) {
        untilNative(scenario, a -> screen(a) != null && !containsWebView(screen(a))
                && visible(tag(a, NativeChatScreen.TAG_COMPOSER)) && visible(tag(a, NativeChatScreen.TAG_MENU))
                && visible(tag(a, NativeChatScreen.TAG_NEW_CHAT)) && visible(tag(a, NativeChatScreen.TAG_COMPOSER_ORB))
                && tag(a, NativeChatScreen.TAG_STARTUP).getVisibility() == View.GONE, "native Android chat ready");
    }

    private void typeNative(ActivityScenario<MainActivity> scenario, String words) {
        onActivity(scenario, a -> {
            ((EditText) tag(a, NativeChatScreen.TAG_COMPOSER)).setText(words);
            return null;
        });
    }

    private void tapNative(ActivityScenario<MainActivity> scenario, String id) {
        onActivity(scenario, a -> {
            View view = tag(a, id);
            org.junit.Assert.assertTrue("Control is visible and enabled: " + id, visible(view) && view.isEnabled());
            org.junit.Assert.assertTrue("Control has a native action: " + id, view.performClick());
            return null;
        });
    }

    private void awaitFrame(ActivityScenario<MainActivity> scenario) throws InterruptedException {
        CountDownLatch drawn = new CountDownLatch(1);
        scenario.onActivity(a -> {
            View ready = screen(a);
            org.junit.Assert.assertNotNull(ready);
            ready.postOnAnimation(() -> ready.postOnAnimation(drawn::countDown));
        });
        org.junit.Assert.assertTrue("Android native frame not presented", drawn.await(10, TimeUnit.SECONDS));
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
            assertDashboard(scenario);
            tapNative(scenario, NativeChatScreen.TAG_SUGGESTION);
            untilNative(scenario, a -> "Plan a project".contentEquals(((EditText) tag(a, NativeChatScreen.TAG_COMPOSER)).getText())
                    && tag(a, NativeChatScreen.TAG_COMPOSER).hasFocus(), "native suggestion fills and focuses composer");
            typeNative(scenario, "Hello smoke test");
            untilNative(scenario, a -> "Hello smoke test".contentEquals(((EditText) tag(a, NativeChatScreen.TAG_COMPOSER)).getText())
                    && tag(a, NativeChatScreen.TAG_SEND).isEnabled(), "native composer can send");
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
    public void nativeLaunchSendsThroughProviderAndKeepsChatsSeparate() throws Exception {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            assertDashboard(scenario);
            configureProvider(scenario, MOCK_URL, "mock-openai-model", MOCK_KEY);
            typeNative(scenario, "Hello OpenUI");
            tapNative(scenario, NativeChatScreen.TAG_SEND);
            untilNative(scenario, a -> withText(screen(a), "mock openai reply") != null
                    && ((EditText) tag(a, NativeChatScreen.TAG_COMPOSER)).length() == 0
                    && visible(tag(a, NativeChatScreen.TAG_REPLY))
                    && tag(a, NativeChatScreen.TAG_THINKING) == null, "provider response and native purple reply orb");
            awaitFrame(scenario);
            screenshot("08-openui-native-launch-reply");
            tapNative(scenario, NativeChatScreen.TAG_NEW_CHAT);
            untilNative(scenario, a -> withText(screen(a), "What can I help you build?") != null
                    && withText(screen(a), "mock openai reply") == null, "new native chat is separate");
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
        untilNative(scenario, a -> {
            View ui = screen(a);
            int threshold = Math.round(700 * a.getResources().getDisplayMetrics().density);
            return "Rotation draft".contentEquals(((EditText) tag(a, NativeChatScreen.TAG_COMPOSER)).getText())
                    && visible(tag(a, NativeChatScreen.TAG_SETTINGS)) == (ui.getWidth() >= threshold)
                    && visible(tag(a, NativeChatScreen.TAG_PROVIDER)) == (ui.getWidth() >= threshold)
                    && visible(tag(a, NativeChatScreen.TAG_SEND)) && visible(tag(a, NativeChatScreen.TAG_COMPOSER))
                    && visible(tag(a, NativeChatScreen.TAG_MENU))
                    && visible(tag(a, NativeChatScreen.TAG_SIDEBAR)) == (ui.getWidth() >= threshold);
        }, "native viewport and draft survive rotation");
    }

    private static void assertNativeComposerVectors(View attachment, View send) {
        org.junit.Assert.assertTrue("actual native attach control", attachment instanceof android.widget.ImageButton);
        org.junit.Assert.assertTrue("actual native send control", send instanceof android.widget.ImageButton);
        for (View view : new View[]{attachment,send}) {
            android.widget.ImageButton button = (android.widget.ImageButton)view;
            int side = Math.round(48 * button.getResources().getDisplayMetrics().density);
            org.junit.Assert.assertTrue("composer vector retains 48dp hit area", button.getWidth() >= side && button.getHeight() >= side);
            Bitmap icon = Bitmap.createBitmap(button.getWidth(),button.getHeight(),Bitmap.Config.ARGB_8888);
            try {
                button.draw(new android.graphics.Canvas(icon));
                int cx=icon.getWidth()/2, cy=icon.getHeight()/2;
                float scale=button.getDrawable().getIntrinsicWidth()/40f;
                org.junit.Assert.assertEquals("transparent vector corner",0,android.graphics.Color.alpha(icon.getPixel(1,1)));
                if(view==attachment) {
                    int inside=icon.getPixel(cx+(int)(10*scale),cy+(int)(10*scale));
                    int ring=icon.getPixel(cx+(int)(17*scale),cy);
                    int plus=icon.getPixel(cx,cy);
                    org.junit.Assert.assertEquals("hollow attach vector has no fill",0,android.graphics.Color.alpha(inside));
                    int opacity=button.isEnabled()?255:115;
                    org.junit.Assert.assertTrue("visible outline",Math.abs(android.graphics.Color.alpha(ring)-opacity)<=18);
                    org.junit.Assert.assertTrue("visible centered plus",Math.abs(android.graphics.Color.alpha(plus)-opacity)<=18);
                } else {
                    org.junit.Assert.assertTrue("solid send fill",isComposerSendFill(icon.getPixel(cx-(int)(12*scale),cy)));
                    int arrow=icon.getPixel(cx,cy-(int)(6*scale));
                    org.junit.Assert.assertTrue("white upward arrow",android.graphics.Color.red(arrow)>=240
                            && android.graphics.Color.green(arrow)>=240 && android.graphics.Color.blue(arrow)>=240);
                    org.junit.Assert.assertTrue("lower-right quadrant is fill, not a Stop square",
                            isComposerSendFill(icon.getPixel(cx+(int)(4*scale),cy+(int)(4*scale))));
                }
            } finally { icon.recycle(); }
        }
    }

    private Bitmap settledRotationFrame(ActivityScenario<MainActivity> scenario, boolean landscape)
            throws Exception {
        long deadline = SystemClock.uptimeMillis() + 20000;
        do {
            Rect button = onActivity(scenario, a -> {
                View v = tag(a, NativeChatScreen.TAG_SEND);
                if (v == null || !v.isEnabled() || v.getWidth() == 0 || v.getHeight() == 0) return null;
                int[] xy = new int[2]; v.getLocationOnScreen(xy);
                int side = Math.round(48 * a.getResources().getDisplayMetrics().density);
                org.junit.Assert.assertTrue("send hit target is at least 48dp", v.getWidth() >= side && v.getHeight() >= side);
                org.junit.Assert.assertEquals("send target remains circular", v.getWidth(), v.getHeight());
                View attachment=tag(a,NativeChatScreen.TAG_ATTACHMENT);
                if(attachment==null||attachment.getWidth()==0||attachment.getHeight()==0)return null;
                assertNativeComposerVectors(attachment,v);
                return new Rect(xy[0], xy[1], xy[0] + v.getWidth(), xy[1] + v.getHeight());
            });
            Bitmap frame = InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
            if (frame != null) {
                if (button != null && button.left >= 0 && button.top >= 0
                        && button.right <= frame.getWidth() && button.bottom <= frame.getHeight()
                        && landscape == (frame.getWidth() > frame.getHeight())) {
                    // New solid Harness-purple circle (#8b3ac4): sample inside the circular fill
                    // and outside its top-left arc in the real, rotated emulator framebuffer.
                    int fillX = button.left + button.width() / 4, fillY = button.centerY();
                    if (isComposerSendFill(frame.getPixel(fillX, fillY))
                            && !isComposerSendFill(frame.getPixel(button.left + 1, button.top + 1))) return frame;
                }
                frame.recycle();
            }
            SystemClock.sleep(250);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError("Send button never appeared at its expected position in the emulator framebuffer");
    }

    private static boolean isComposerSendFill(int pixel) {
        return Math.abs(android.graphics.Color.red(pixel) - 139) < 12
                && Math.abs(android.graphics.Color.green(pixel) - 58) < 12
                && Math.abs(android.graphics.Color.blue(pixel) - 196) < 12;
    }

    private static boolean sendControlLabel(MainActivity activity, String expected) {
        View send = tag(activity, NativeChatScreen.TAG_SEND);
        return send instanceof android.widget.ImageButton && expected.contentEquals(send.getContentDescription());
    }

    private void captureRotation(ActivityScenario<MainActivity> scenario, boolean landscape, String stage)
            throws Exception {
        awaitFrame(scenario);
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
    public void nativeRecoveryPreservesChatsAndCredentials() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            assertDashboard(scenario);
            configureProvider(scenario, MOCK_URL, "mock-openai-model", MOCK_KEY);
            typeNative(scenario, "Before native recovery");
            tapNative(scenario, NativeChatScreen.TAG_SEND);
            untilNative(scenario, a -> withText(screen(a), "mock openai reply") != null, "before recovery");
            String history = pref(scenario, "history"), threads = pref(scenario, "nativeChatThreads");
            String encryptedKey = pref(scenario, "openaikey");
            org.junit.Assert.assertNotNull(history);
            org.junit.Assert.assertNotNull(threads);
            org.junit.Assert.assertNotNull(encryptedKey);
            org.junit.Assert.assertNotEquals(MOCK_KEY, encryptedKey);
            // The workspace is native and has no separate renderer process to terminate.
            // Exercise its fail-closed recovery handler and tap the real Retry control.
            onActivity(scenario, a -> { a.showOpenUiFailure(); return null; });
            untilNative(scenario, a -> screen(a) == null
                    && withText(a.findViewById(android.R.id.content), "Retry OpenUI") != null,
                    "failure view shows Retry without a second chat");
            onActivity(scenario, a -> {
                org.junit.Assert.assertTrue(withText(a.findViewById(android.R.id.content), "Retry OpenUI").performClick());
                return null;
            });
            assertDashboard(scenario);
            untilNative(scenario, a -> withText(screen(a), "Before native recovery") != null
                    && withText(screen(a), "mock openai reply") != null, "saved conversation remains visible");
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
            typeNative(scenario, "After native recovery");
            tapNative(scenario, NativeChatScreen.TAG_SEND);
            untilNative(scenario, a -> !a.busy && withText(screen(a), "After native recovery") != null &&
                    a.history.toString().split("mock openai reply", -1).length == 3, "provider replies using unchanged credentials");
        }
    }

    private void nativeGate(String response, String step) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(MOCK_URL + "/native-stream/" + response + "/" + step).openConnection();
        try {
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(5000);
            org.junit.Assert.assertEquals("Could not release local SSE fixture phase", 200, connection.getResponseCode());
        } finally { connection.disconnect(); }
    }

    private void setAndroidMotionScale(ActivityScenario<MainActivity> scenario, float scale) throws Exception {
        android.app.UiAutomation automation = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        try (java.io.InputStream command = new android.os.ParcelFileDescriptor.AutoCloseInputStream(
                automation.executeShellCommand("settings put global animator_duration_scale " + scale))) {
            while (command.read() != -1) { /* Wait for the command to finish. */ }
        }
        untilNative(scenario, a -> android.animation.ValueAnimator.areAnimatorsEnabled() == (scale > 0),
                scale > 0 ? "system motion enabled" : "system reduced motion enabled");
    }

    private void nativeFrameEvidence(Bitmap bitmap, String name) throws IOException {
        HttpURLConnection upload = (HttpURLConnection) new URL(MOCK_URL + "/upload?file=" + name + ".png").openConnection();
        try {
            upload.setConnectTimeout(6000); upload.setReadTimeout(6000);
            upload.setRequestMethod("POST"); upload.setDoOutput(true);
            upload.setRequestProperty("Content-Type", "image/png");
            java.io.ByteArrayOutputStream data = new java.io.ByteArrayOutputStream();
            org.junit.Assert.assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, data));
            upload.setFixedLengthStreamingMode(data.size());
            try (java.io.OutputStream out = upload.getOutputStream()) { data.writeTo(out); }
            org.junit.Assert.assertEquals("required emulator screenshot " + name, 200, upload.getResponseCode());
        } finally { upload.disconnect(); }
    }

    private static final class ChromeFrame implements AutoCloseable {
        final Bitmap image;
        final android.graphics.Rect crop;

        ChromeFrame(Bitmap image, android.graphics.Rect crop) {
            this.image = image;
            this.crop = crop;
        }

        int[] pixels() {
            org.junit.Assert.assertTrue("orb crop inside the presented display frame", crop.left >= 0 && crop.top >= 0
                    && crop.right <= image.getWidth() && crop.bottom <= image.getHeight() && crop.width() >= 8);
            int[] colors = new int[crop.width() * crop.height()];
            image.getPixels(colors, 0, crop.width(), crop.left, crop.top, crop.width(), crop.height());
            // Do not accept a crop of flat background as proof of a static orb.
            int reference = colors[0];
            org.junit.Assert.assertTrue("chrome detail is present in the presented pixels",
                    java.util.Arrays.stream(colors).anyMatch(color -> color != reference));
            return colors;
        }

        @Override public void close() { image.recycle(); }
    }

    private static final java.util.concurrent.atomic.AtomicInteger PRESENTATION_SERIAL =
            new java.util.concurrent.atomic.AtomicInteger();

    /** Two opaque, instrument-only four-pixel marks outside the sampled orb interior.
     * The marks live in the orb's own view layer and change per capture, so a screenshot
     * containing them proves the new frame was presented, not just submitted. */
    private static final class ChromePresentation {
        final View orb;
        final long previousDraw;
        final int leftColor, rightColor;
        final android.graphics.drawable.ColorDrawable left, right;

        ChromePresentation(View orb) {
            this.orb = orb;
            previousDraw = NativeChatScreen.motionDrawSerial(orb);
            int sequence = PRESENTATION_SERIAL.incrementAndGet();
            leftColor = 0xff00ff00 | (sequence & 0xff);
            rightColor = 0xffff0000 | (sequence >>> 8 & 0xffff);
            left = new android.graphics.drawable.ColorDrawable(leftColor);
            right = new android.graphics.drawable.ColorDrawable(rightColor);
            left.setBounds(1, 1, 5, 5);
            right.setBounds(6, 1, 10, 5);
        }

        void markNextFrame() {
            orb.getOverlay().add(left);
            orb.getOverlay().add(right);
            orb.invalidate();
        }

        void remove() {
            orb.getOverlay().remove(left);
            orb.getOverlay().remove(right);
        }

        boolean isPresented(Bitmap frame, int x, int y) {
            return x >= 0 && y >= 0 && x + 8 < frame.getWidth() && y + 3 < frame.getHeight()
                    && frame.getPixel(x + 3, y + 3) == leftColor
                    && frame.getPixel(x + 8, y + 3) == rightColor;
        }
    }

    private ChromeFrame chromeFrame(ActivityScenario<MainActivity> scenario, String orb, boolean animated)
            throws Exception {
        ChromePresentation mark = onActivity(scenario, a -> {
            View view = tag(a, orb);
            org.junit.Assert.assertTrue("orb visible: " + orb, visible(view));
            org.junit.Assert.assertTrue("orb large enough for disjoint presentation and sample regions",
                    view.getWidth() >= 16 && view.getHeight() >= 20);
            ChromePresentation presentation = new ChromePresentation(view);
            presentation.markNextFrame();
            return presentation;
        });
        long deadline = SystemClock.uptimeMillis() + 12000;
        boolean drew = false;
        boolean framebufferReturned = false;
        try {
            do {
                int[] geometry = onActivity(scenario, a -> {
                    View view = tag(a, orb);
                    if (view != mark.orb || !visible(view)
                            || NativeChatScreen.motionDrawSerial(view) <= mark.previousDraw
                            || !NativeChatScreen.motionDrawMatches(view, animated)) return null;
                    int[] xy = new int[2]; view.getLocationOnScreen(xy);
                    return new int[]{xy[0], xy[1], view.getWidth(), view.getHeight()};
                });
                if (geometry != null) {
                    drew = true;
                    Bitmap frame = InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
                    if (frame != null) {
                        framebufferReturned = true;
                        int x = geometry[0], y = geometry[1], w = geometry[2], h = geometry[3];
                        if (mark.isPresented(frame, x, y)) {
                            int side = Math.min(w, h) / 2;
                            int left = x + (w - side) / 2;
                            int top = y + (h - side) / 2;
                            return new ChromeFrame(frame, new android.graphics.Rect(left, top, left + side, top + side));
                        }
                        frame.recycle();
                    }
                }
                SystemClock.sleep(40);
            } while (SystemClock.uptimeMillis() < deadline);
        } finally {
            onActivity(scenario, a -> { mark.remove(); return null; });
        }
        throw new AssertionError("No displayed " + (animated ? "animated" : "reduced-motion") + " chrome frame: "
                + orb + " (matching Canvas draw=" + drew + ", received screenshot=" + framebufferReturned + ")");
    }

    private void assertOrbMotion(ActivityScenario<MainActivity> scenario, String orb, boolean animated, String prefix)
            throws Exception {
        int[] initial;
        try (ChromeFrame first = chromeFrame(scenario, orb, animated)) {
            initial = first.pixels();
            nativeFrameEvidence(first.image, prefix + "-first");
        }
        for (int i = 0; i < 4; i++) {
            SystemClock.sleep(130);
            try (ChromeFrame nextFrame = chromeFrame(scenario, orb, animated)) {
                int[] next = nextFrame.pixels();
                org.junit.Assert.assertEquals(initial.length, next.length);
                int changed = 0;
                for (int p = 0; p < initial.length; p++) {
                    if (Math.abs(android.graphics.Color.red(initial[p]) - android.graphics.Color.red(next[p])) > 9
                            || Math.abs(android.graphics.Color.green(initial[p]) - android.graphics.Color.green(next[p])) > 9
                            || Math.abs(android.graphics.Color.blue(initial[p]) - android.graphics.Color.blue(next[p])) > 9) changed++;
                }
                if (animated && changed >= Math.max(5, initial.length / 12)) {
                    nativeFrameEvidence(nextFrame.image, prefix + "-changed");
                    return;
                }
                if (!animated) {
                    org.junit.Assert.assertArrayEquals("reduced-motion chrome must remain static", initial, next);
                    if (i == 3) nativeFrameEvidence(nextFrame.image, prefix + "-still");
                }
            }
        }
        if (animated) org.junit.Assert.fail("Chrome did not move in actual emulator pixels: " + orb);
    }

    /** Sample only unobstructed workspace pixels, never the moving chrome or a text cursor. */
    private void assertStageCurrents(ActivityScenario<MainActivity> scenario, boolean moving) throws Exception {
        StageSample sample = onActivity(scenario, a -> new StageSample(tag(a, NativeChatScreen.TAG_HISTORY)));
        int[] baseline;
        String prefix = moving ? "native-purple-currents" : "native-purple-currents-reduced";
        try (ChromeFrame first = chromeFrame(scenario, NativeChatScreen.TAG_COMPOSER_ORB, moving)) {
            // chromeFrame's disjoint compositor marks prove this is an actual newly presented screen.
            baseline = sample.colors(first.image);
            nativeFrameEvidence(first.image, prefix + "-first");
        }
        for (int attempt = 0; attempt < (moving ? 5 : 2); attempt++) {
            SystemClock.sleep(850);
            try (ChromeFrame next = chromeFrame(scenario, NativeChatScreen.TAG_COMPOSER_ORB, moving)) {
                int[] colors = sample.colors(next.image);
                if (!moving) {
                    org.junit.Assert.assertArrayEquals("Reduce Motion freezes the workspace, not just the orbs", baseline, colors);
                    if (attempt == 1) nativeFrameEvidence(next.image, prefix + "-still");
                } else {
                    int changed = 0;
                    for (int i = 0; i < colors.length; i++) {
                        int a = baseline[i], b = colors[i];
                        if (Math.abs((a & 255) - (b & 255)) >= 2
                                || Math.abs(((a >> 16) & 255) - ((b >> 16) & 255)) >= 2) changed++;
                    }
                    if (changed >= Math.max(8, colors.length / 90)) {
                        nativeFrameEvidence(next.image, prefix + "-changed");
                        return;
                    }
                }
            }
        }
        if (moving) org.junit.Assert.fail("The original purple lights never moved in the displayed workspace");
    }

    private static final class StageSample {
        private final java.util.ArrayList<android.graphics.Point> points = new java.util.ArrayList<>();
        private static android.graphics.Rect rect(View v) {
            int[] xy = new int[2]; v.getLocationOnScreen(xy);
            return new android.graphics.Rect(xy[0], xy[1], xy[0] + v.getWidth(), xy[1] + v.getHeight());
        }
        private static void excludeLeaves(View v, java.util.ArrayList<android.graphics.Rect> excludes) {
            if (!v.isShown()) return;
            if (v instanceof ViewGroup) {
                ViewGroup g = (ViewGroup)v;
                for (int i = 0; i < g.getChildCount(); i++) excludeLeaves(g.getChildAt(i), excludes);
            } else {
                android.graphics.Rect r = rect(v); r.inset(-4,-4); excludes.add(r);
            }
        }
        StageSample(View history) {
            org.junit.Assert.assertTrue("visible native chat history", visible(history));
            android.graphics.Rect area = rect((View)history.getParent());
            area.inset(12,12);
            java.util.ArrayList<android.graphics.Rect> excludes = new java.util.ArrayList<>();
            excludeLeaves(history, excludes);
            for (int y = area.top; y < area.bottom; y += Math.max(4,area.height()/48))
                for (int x = area.left; x < area.right; x += Math.max(4,area.width()/72)) {
                    boolean blank = true;
                    for (android.graphics.Rect r : excludes) if (r.contains(x,y)) { blank = false; break; }
                    if (blank) points.add(new android.graphics.Point(x,y));
                }
            org.junit.Assert.assertTrue("enough unobstructed backdrop samples", points.size() >= 128);
        }
        int[] colors(Bitmap frame) {
            int[] data = new int[points.size()];
            for (int i=0;i<data.length;i++) {
                android.graphics.Point p = points.get(i);
                data[i] = frame.getPixel(p.x,p.y);
            }
            org.junit.Assert.assertTrue("purple field has real color variation",
                    java.util.Arrays.stream(data).distinct().limit(3).count() == 3);
            return data;
        }
    }

    private static final class BlankTouchLane {
        final int left, center, right, y;
        BlankTouchLane(View history) {
            org.junit.Assert.assertTrue("native chat history is visible", visible(history));
            android.widget.ScrollView transcript = (android.widget.ScrollView) history.getParent();
            org.junit.Assert.assertFalse("new chat cannot scroll downward", transcript.canScrollVertically(1));
            org.junit.Assert.assertFalse("new chat cannot scroll upward", transcript.canScrollVertically(-1));
            ViewGroup content = (ViewGroup) history;
            org.junit.Assert.assertTrue("welcome and suggestions are rendered", content.getChildCount() > 0);
            android.graphics.Rect area = StageSample.rect(transcript);
            int afterWelcome = StageSample.rect(content.getChildAt(0)).bottom;
            int blankTop = Math.max(area.top + 12, afterWelcome + 12);
            org.junit.Assert.assertTrue("blank strip below welcome and above composer", area.bottom - blankTop >= 48);
            left = area.left + area.width() / 5;
            center = area.centerX();
            right = area.right - area.width() / 5;
            y = blankTop + (area.bottom - blankTop) / 2;
            // Exclude any painted or interactive content in the entire movement lane.
            java.util.ArrayList<android.graphics.Rect> protectedRects = new java.util.ArrayList<>();
            StageSample.excludeLeaves(history, protectedRects);
            for (android.graphics.Rect r : protectedRects) {
                org.junit.Assert.assertFalse("finger path crosses foreground content",
                        android.graphics.Rect.intersects(r, new android.graphics.Rect(left, y - 3, right + 1, y + 4)));
            }
        }
    }

    private static void putFinger(long start, int action, int x, int y) {
        android.view.MotionEvent.PointerProperties finger = new android.view.MotionEvent.PointerProperties();
        finger.id = 0; finger.toolType = android.view.MotionEvent.TOOL_TYPE_FINGER;
        android.view.MotionEvent.PointerCoords coords = new android.view.MotionEvent.PointerCoords();
        coords.x = x; coords.y = y;
        coords.pressure = action == android.view.MotionEvent.ACTION_UP || action == android.view.MotionEvent.ACTION_CANCEL ? 0f : 1f;
        coords.size = .1f;
        android.view.MotionEvent event = android.view.MotionEvent.obtain(
                start, SystemClock.uptimeMillis(), action, 1,
                new android.view.MotionEvent.PointerProperties[]{finger},
                new android.view.MotionEvent.PointerCoords[]{coords},
                0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
        try {
            org.junit.Assert.assertTrue("device input dispatcher accepted finger action " + action,
                    InstrumentationRegistry.getInstrumentation().getUiAutomation().injectInputEvent(event, true));
        } finally { event.recycle(); }
    }

    private static class StagePixels {
        final int[] colors;
        final long time;
        StagePixels(int[] colors, long time) { this.colors = colors; this.time = time; }
    }

    private static final class PresentedStage extends StagePixels implements AutoCloseable {
        final ChromeFrame displayed;
        PresentedStage(ChromeFrame displayed, StageSample sample) {
            super(sampleDisplayed(displayed, sample), SystemClock.uptimeMillis());
            this.displayed = displayed;
        }
        private static int[] sampleDisplayed(ChromeFrame displayed, StageSample sample) {
            try { return sample.colors(displayed.image); }
            catch (RuntimeException | Error problem) { displayed.close(); throw problem; }
        }
        @Override public void close() { displayed.close(); }
    }

    private static final class SamePhaseBackdrop {
        final StagePixels live, before, after;

        SamePhaseBackdrop(StagePixels live, StagePixels before, StagePixels after) {
            this.live = live;
            this.before = before;
            this.after = after;
            org.junit.Assert.assertTrue("matching native ambient reads bracket the live installed draw, ms="
                            + (after.time - before.time), before.time <= live.time && live.time <= after.time
                            && after.time - before.time < 240);
        }

        double delta(int i, int shift) {
            int low = (before.colors[i] >>> shift) & 255, high = (after.colors[i] >>> shift) & 255;
            int observed = (live.colors[i] >>> shift) & 255;
            double fraction = (double)(live.time - before.time) / Math.max(1, after.time - before.time);
            return observed - (low + (high - low) * fraction);
        }

        int changedFromIdle() {
            int changed = 0;
            for (int i = 0; i < live.colors.length; i++) {
                for (int shift = 0; shift <= 16; shift += 8) {
                    if (Math.abs(delta(i, shift)) >= 2) { changed++; break; }
                }
            }
            return changed;
        }

        double bracketNoise() {
            double noise = 0;
            for (int i = 0; i < live.colors.length; i++) {
                for (int shift = 0; shift <= 16; shift += 8) {
                    noise += Math.abs(((before.colors[i] >>> shift) & 255) - ((after.colors[i] >>> shift) & 255));
                }
            }
            return noise / (live.colors.length * 3);
        }
    }

    private static StagePixels rasterNativeDrawable(android.graphics.drawable.Drawable drawable, Bitmap raster,
                                                     StageSample sample, int[] origin) {
        raster.eraseColor(0);
        long time = SystemClock.uptimeMillis();
        drawable.draw(new android.graphics.Canvas(raster));
        int[] colors = new int[sample.points.size()];
        for (int i = 0; i < colors.length; i++) {
            android.graphics.Point point = sample.points.get(i);
            colors[i] = raster.getPixel(point.x - origin[0], point.y - origin[1]);
        }
        org.junit.Assert.assertTrue("native backdrop sample is not flat",
                java.util.Arrays.stream(colors).distinct().limit(3).count() == 3);
        return new StagePixels(colors, time);
    }

    private SamePhaseBackdrop renderAgainstUntouched(ActivityScenario<MainActivity> scenario, StageSample sample) {
        return onActivity(scenario, a -> {
            View workspace = screen(a);
            org.junit.Assert.assertTrue("sampled installed native workspace is visible and focused",
                    visible(workspace) && workspace.hasWindowFocus() && workspace.getBackground() != null);
            int[] origin = new int[2];
            workspace.getLocationOnScreen(origin);
            Bitmap raster = Bitmap.createBitmap(workspace.getWidth(), workspace.getHeight(), Bitmap.Config.ARGB_8888);
            try {
                android.graphics.drawable.Drawable live = workspace.getBackground();
                Class<?> stage = live.getClass();
                org.junit.Assert.assertEquals("reference is the installed stage renderer", "PurpleStage", stage.getSimpleName());
                java.lang.reflect.Constructor<?> ctor = stage.getDeclaredConstructor();
                ctor.setAccessible(true);
                android.graphics.drawable.Drawable idle = (android.graphics.drawable.Drawable) ctor.newInstance();
                idle.setBounds(live.getBounds());
                // Both controls use the actual CSS stage column beside the tablet sidebar.
                // Copy geometry only, never either light's touch state.
                java.lang.reflect.Field stageInset = stage.getDeclaredField("stageInset");
                stageInset.setAccessible(true);
                stageInset.setInt(idle, stageInset.getInt(live));
                // Set only the independent control's ambient clocks. Never edit the attached
                // background or either pull state. An unwired control cannot schedule UI draws.
                for (String fieldName : new String[]{"start", "elapsed"}) {
                    java.lang.reflect.Field field = stage.getDeclaredField(fieldName);
                    field.setAccessible(true);
                    field.setLong(idle, field.getLong(live));
                }
                StagePixels before = rasterNativeDrawable(idle, raster, sample, origin);
                StagePixels during = rasterNativeDrawable(live, raster, sample, origin);
                StagePixels after = rasterNativeDrawable(idle, raster, sample, origin);
                return new SamePhaseBackdrop(during, before, after);
            } catch (ReflectiveOperationException error) {
                throw new AssertionError("Could not build the exact untouched installed-renderer control", error);
            } finally { raster.recycle(); }
        });
    }

    /** Compare residual color displacement, not screenshots taken at unrelated ambient phases. */
    private static double directedExcursion(SamePhaseBackdrop left, SamePhaseBackdrop right, SamePhaseBackdrop returnLeft) {
        double sum = 0;
        for (int i = 0; i < right.live.colors.length; i++) {
            for (int shift = 0; shift <= 16; shift += 8) {
                double expected = (left.delta(i, shift) + returnLeft.delta(i, shift)) * .5;
                sum += Math.abs(right.delta(i, shift) - expected);
            }
        }
        return sum / (right.live.colors.length * 3);
    }

    private static int directionalPixelsChanged(SamePhaseBackdrop first, SamePhaseBackdrop second) {
        int changed = 0;
        for (int i = 0; i < second.live.colors.length; i++) {
            for (int shift = 0; shift <= 16; shift += 8) {
                if (Math.abs(second.delta(i, shift) - first.delta(i, shift)) >= 2) {
                    changed++;
                    break;
                }
            }
        }
        return changed;
    }

    private PresentedStage presentedStage(ActivityScenario<MainActivity> scenario, StageSample sample,
                                          boolean animate) throws Exception {
        return new PresentedStage(chromeFrame(scenario, NativeChatScreen.TAG_COMPOSER_ORB, animate), sample);
    }

    private static int stagePixelsChanged(StagePixels a, StagePixels b) {
        int changed = 0;
        for (int i = 0; i < a.colors.length; i++) {
            for (int shift = 0; shift <= 16; shift += 8) {
                if (Math.abs((a.colors[i] >>> shift & 255) - (b.colors[i] >>> shift & 255)) >= 2) {
                    changed++;
                    break;
                }
            }
        }
        return changed;
    }

    private void assertFluidFollowsRealDeviceTouch(ActivityScenario<MainActivity> scenario, boolean animate)
            throws Exception {
        BlankTouchLane lane = onActivity(scenario, a -> new BlankTouchLane(tag(a, NativeChatScreen.TAG_HISTORY)));
        StageSample sample = onActivity(scenario, a -> new StageSample(tag(a, NativeChatScreen.TAG_HISTORY)));
        final int fingerPause = 110;
        final SamePhaseBackdrop baseline = renderAgainstUntouched(scenario, sample);
        try (PresentedStage before = presentedStage(scenario, sample, animate)) {
            nativeFrameEvidence(before.displayed.image, animate ? "native-fluid-before-touch" : "native-fluid-before-reduced-touch");
        }
        org.junit.Assert.assertTrue("untouched live stage matches same-phase untouched control",
                baseline.changedFromIdle() <= Math.max(8, baseline.live.colors.length / 120));
        long touchAt = SystemClock.uptimeMillis();
        boolean fingerReleased = false;
        putFinger(touchAt, android.view.MotionEvent.ACTION_DOWN, lane.center, lane.y);
        try {
            SystemClock.sleep(fingerPause);
            final SamePhaseBackdrop heldContact = renderAgainstUntouched(scenario, sample);
            try (PresentedStage down = presentedStage(scenario, sample, animate)) {
                putFinger(touchAt, android.view.MotionEvent.ACTION_MOVE, lane.left, lane.y);
                SystemClock.sleep(fingerPause);
                final SamePhaseBackdrop leftNative = renderAgainstUntouched(scenario, sample);
                try (PresentedStage left = presentedStage(scenario, sample, animate)) {
                    putFinger(touchAt, android.view.MotionEvent.ACTION_MOVE, lane.right, lane.y);
                    SystemClock.sleep(fingerPause);
                    final SamePhaseBackdrop rightNative = renderAgainstUntouched(scenario, sample);
                    try (PresentedStage right = presentedStage(scenario, sample, animate)) {
                        putFinger(touchAt, android.view.MotionEvent.ACTION_MOVE, lane.left, lane.y);
                        SystemClock.sleep(fingerPause);
                        final SamePhaseBackdrop returnLeftNative = renderAgainstUntouched(scenario, sample);
                        try (PresentedStage returnLeft = presentedStage(scenario, sample, animate)) {
                            putFinger(touchAt, android.view.MotionEvent.ACTION_UP, lane.left, lane.y);
                            fingerReleased = true;
                            final long downAge = heldContact.live.time - touchAt;
                            final double directed = directedExcursion(leftNative, rightNative, returnLeftNative);
                            final double nativeNoise = Math.max(leftNative.bracketNoise(),
                                    Math.max(rightNative.bracketNoise(), returnLeftNative.bracketNoise()));
                            final int changedToRight = directionalPixelsChanged(leftNative, rightNative);
                            final int changedToLeft = directionalPixelsChanged(rightNative, returnLeftNative);
                            android.util.Log.i("FluidProof", "viewport=" + down.displayed.image.getWidth() + "x"
                                    + down.displayed.image.getHeight() + " lane=" + lane.left + "," + lane.center
                                    + "," + lane.right + "@" + lane.y + " sampled=" + sample.points.size()
                                    + " animation=" + animate + " heldNativeDownMs=" + downAge
                                    + " presentedDownMs=" + (down.time - touchAt)
                                    + " leftToRightPresentedMs=" + (right.time - left.time)
                                    + " rightToLeftPresentedMs=" + (returnLeft.time - right.time)
                                    + " heldChanges=" + heldContact.changedFromIdle()
                                    + " directionalPixels=" + changedToRight + "/" + changedToLeft
                                    + " samePhaseDirectional=" + directed + " ambientBracketNoise=" + nativeNoise);
                            SystemClock.sleep(250);
                            try (PresentedStage after = presentedStage(scenario, sample, animate)) {
                                nativeFrameEvidence(after.displayed.image, animate ? "native-fluid-after-release"
                                        : "native-fluid-after-reduced-touch");
                            }
                            if (animate) {
                                // Always preserve the composited evidence before asserting metrics.
                                nativeFrameEvidence(down.displayed.image, "native-fluid-contact-down");
                                nativeFrameEvidence(left.displayed.image, "native-fluid-drag-left");
                                nativeFrameEvidence(right.displayed.image, "native-fluid-drag-right");
                                nativeFrameEvidence(returnLeft.displayed.image, "native-fluid-return-left");
                                final int minimum = Math.max(12, left.colors.length / 60);
                                org.junit.Assert.assertTrue("installed renderer samples active DOWN before 1.1s, actual="
                                                + downAge, downAge > 0 && downAge < 1100);
                                org.junit.Assert.assertTrue("before lift-off, installed renderer differs from same-phase untouched control",
                                        heldContact.changedFromIdle() >= minimum);
                                org.junit.Assert.assertTrue("client renderer follows position beyond same-phase bracket noise, idle="
                                                + nativeNoise + ", real=" + directed,
                                        directed >= Math.max(.17, nativeNoise * 1.3)
                                                && changedToRight >= minimum && changedToLeft >= minimum);
                                org.junit.Assert.assertTrue("both directions visibly move the actual composited colors",
                                        stagePixelsChanged(left, right) >= minimum
                                                && stagePixelsChanged(right, returnLeft) >= minimum);
                            } else {
                                nativeFrameEvidence(right.displayed.image, "native-fluid-reduced-motion-touch");
                                org.junit.Assert.assertArrayEquals("Reduce Motion freezes before UP",
                                        baseline.live.colors, heldContact.live.colors);
                                org.junit.Assert.assertArrayEquals("Reduce Motion freezes native left", baseline.live.colors, leftNative.live.colors);
                                org.junit.Assert.assertArrayEquals("Reduce Motion freezes native right", baseline.live.colors, rightNative.live.colors);
                                org.junit.Assert.assertArrayEquals("Reduce Motion freezes through drag left", down.colors, left.colors);
                                org.junit.Assert.assertArrayEquals("Reduce Motion freezes through drag right", down.colors, right.colors);
                                org.junit.Assert.assertArrayEquals("Reduce Motion freezes through reverse", down.colors, returnLeft.colors);
                            }
                        }
                    }
                }
            }
        } finally {
            if (!fingerReleased) {
                try { putFinger(touchAt, android.view.MotionEvent.ACTION_CANCEL, lane.left, lane.y); }
                catch (RuntimeException | AssertionError ignored) {
                    android.util.Log.w("SmokeTest", "Could not release the failed gesture");
                }
            }
        }
        onActivity(scenario, a -> {
            EditText composer = (EditText)tag(a, NativeChatScreen.TAG_COMPOSER);
            org.junit.Assert.assertEquals("blank touch is not delivered as text input", 0, composer.length());
            org.junit.Assert.assertFalse("blank touch did not open a new prompt or submit one", a.busy);
            org.junit.Assert.assertTrue("suggestion still exists after touching the background",
                    visible(tag(a, NativeChatScreen.TAG_SUGGESTION)));
            return null;
        });
    }

    private void assertFluidLeavesNativeSuggestionClickable(ActivityScenario<MainActivity> scenario) {
        android.graphics.Rect hit = onActivity(scenario, a -> {
            View suggestion = tag(a, NativeChatScreen.TAG_SUGGESTION);
            org.junit.Assert.assertTrue("suggestion has native coordinates", visible(suggestion));
            return StageSample.rect(suggestion);
        });
        long start = SystemClock.uptimeMillis();
        putFinger(start, android.view.MotionEvent.ACTION_DOWN, hit.centerX(), hit.centerY());
        putFinger(start, android.view.MotionEvent.ACTION_UP, hit.centerX(), hit.centerY());
        untilNative(scenario, a -> "Plan a project".contentEquals(
                ((EditText)tag(a, NativeChatScreen.TAG_COMPOSER)).getText()) && !a.busy,
                "real suggestion tap still populates the native draft without sending");
    }

    @Test
    public void nativeOpenUIShowsThinkingThenPartialThenInlineCard() throws Exception {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            assertDashboard(scenario);
            configureProvider(scenario, MOCK_URL, "mock-openai-model", MOCK_KEY);
            float originalMotion = onActivity(scenario, a -> android.provider.Settings.Global.getFloat(
                    a.getContentResolver(), android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f));
            // Capture the exact Activity once, before enabling continuous animation.
            movingActivity = onActivity(scenario, a -> a);
            movingScenario = scenario;
            try {
                setAndroidMotionScale(scenario, 1f);
                assertStageCurrents(scenario, true);
                assertFluidFollowsRealDeviceTouch(scenario, true);
                setAndroidMotionScale(scenario, 0f);
                assertStageCurrents(scenario, false);
                assertFluidFollowsRealDeviceTouch(scenario, false);
                assertFluidLeavesNativeSuggestionClickable(scenario);
                setAndroidMotionScale(scenario, 1f);
                typeNative(scenario, "Native streaming card");
                tapNative(scenario, NativeChatScreen.TAG_SEND);
                untilNative(scenario, a -> a.busy && visible(tag(a, NativeChatScreen.TAG_THINKING))
                        && withText(screen(a), "Thinking…") != null, "thinking before the first provider text delta");
                assertOrbMotion(scenario, NativeChatScreen.TAG_THINKING, true, "native-thinking-motion");
                assertOrbMotion(scenario, NativeChatScreen.TAG_COMPOSER_ORB, true, "native-silver-composer-motion");
                nativeGate("card", "start");
                untilNative(scenario, a -> a.busy && visible(tag(a, NativeChatScreen.TAG_REPLY))
                        && withText(screen(a), "root = Stack([card])\ncard = Card([") != null
                        && tag(a, NativeChatScreen.TAG_OPENUI) == null, "real partial SSE text before completion");
                assertOrbMotion(scenario, NativeChatScreen.TAG_REPLY, true, "native-partial-motion");
                nativeGate("card", "preview");
                untilNative(scenario, a -> {
                    View pending = tag(a, NativeChatScreen.TAG_PENDING);
                    return a.busy && pending != null
                            && visible(pending.findViewWithTag(NativeChatScreen.TAG_OPENUI))
                            && visible(pending.findViewWithTag(NativeChatScreen.TAG_REPLY))
                            && withText(pending, "Native completion") != null
                            && withText(pending, "Task") != null && withText(pending, "Build") != null
                            && withText(pending, "State") != null && withText(pending, "Passed") != null
                            && !containsButton(pending) && !a.history.toString().contains("Native completion");
                }, "read-only native card and table while real SSE is still open and uncommitted");
                assertOrbMotion(scenario, NativeChatScreen.TAG_REPLY, true, "native-pending-card-motion");
                nativeGate("card", "end");
                untilNative(scenario, a -> !a.busy && visible(tag(a, NativeChatScreen.TAG_OPENUI))
                        && countTag(screen(a), NativeChatScreen.TAG_OPENUI) == 1
                        && tag(a, NativeChatScreen.TAG_PENDING) == null
                        && withText(screen(a), "Native completion") != null
                        && withText(screen(a), "Task") != null && withText(screen(a), "Build") != null
                        && withText(screen(a), "State") != null && withText(screen(a), "Passed") != null
                        && !containsWebView(screen(a)), "settled native read-only card and table");
                assertOrbMotion(scenario, NativeChatScreen.TAG_REPLY, true, "native-finished-reply-motion");
                setAndroidMotionScale(scenario, 0f);
                assertOrbMotion(scenario, NativeChatScreen.TAG_REPLY, false, "native-reduced-purple");
                assertOrbMotion(scenario, NativeChatScreen.TAG_COMPOSER_ORB, false, "native-reduced-silver");

                typeNative(scenario, "Native streaming unsafe tail");
                tapNative(scenario, NativeChatScreen.TAG_SEND);
                nativeGate("unsafe", "start");
                nativeGate("unsafe", "preview");
                untilNative(scenario, a -> {
                    View pending = tag(a, NativeChatScreen.TAG_PENDING);
                    return a.busy && pending != null && countTag(pending, NativeChatScreen.TAG_OPENUI) == 1
                            && visible(pending.findViewWithTag(NativeChatScreen.TAG_OPENUI)) && !containsButton(pending);
                }, "safe preview appears before the unsupported suffix");
                nativeGate("unsafe", "end");
                String literal = "root = Stack([card])\ncard = Card([CardHeader(\"Native completion\", \"Real partial stream\"), "
                        + "Table([Col(\"Task\", [\"Build\"]), Col(\"State\", [\"Passed\"])])])"
                        + "\nunsafe = Button(\"Must remain text\", @action(\"unavailable\"))";
                untilNative(scenario, a -> {
                    View pending = tag(a, NativeChatScreen.TAG_PENDING);
                    return a.busy && pending != null && withText(pending, literal) != null
                            && countTag(pending, NativeChatScreen.TAG_OPENUI) == 0 && !containsButton(pending);
                }, "a later unsupported action invalidates the preview and stays literal and non-interactive");
                nativeGate("unsafe", "finish");
                untilNative(scenario, a -> !a.busy && tag(a, NativeChatScreen.TAG_PENDING) == null
                        && withText(screen(a), literal) != null
                        && countTag(screen(a), NativeChatScreen.TAG_OPENUI) == 1,
                        "unsupported settled response is text, not an executable card");
            } finally {
                try {
                    nativeGate("card", "start"); nativeGate("card", "preview"); nativeGate("card", "end");
                    nativeGate("unsafe", "start"); nativeGate("unsafe", "preview");
                    nativeGate("unsafe", "end"); nativeGate("unsafe", "finish");
                } finally {
                    try { setAndroidMotionScale(scenario, originalMotion); }
                    finally { movingScenario = null; movingActivity = null; }
                }
            }
        }
    }

    @Test
    public void nativeStopCancelsPartialAndSuppressesLateProviderFrames() throws Exception {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            assertDashboard(scenario);
            configureProvider(scenario, MOCK_URL, "mock-openai-model", MOCK_KEY);
            try {
                typeNative(scenario, "Native streaming stop");
                tapNative(scenario, NativeChatScreen.TAG_SEND);
                nativeGate("stop", "start");
                untilNative(scenario, a -> a.busy && withText(screen(a), "Partial response before Stop.") != null
                        && sendControlLabel(a, "Stop") && tag(a, NativeChatScreen.TAG_SEND).isEnabled(), "stop is available during a real provider stream");
                tapNative(scenario, NativeChatScreen.TAG_SEND);
                untilNative(scenario, a -> !a.busy && sendControlLabel(a, "Send")
                        && tag(a, NativeChatScreen.TAG_THINKING) == null, "cancel returns controls to idle");
                nativeGate("stop", "end");
                // Sending a second fixture request ensures late provider callbacks cannot overwrite it.
                typeNative(scenario, "Hello after cancel");
                tapNative(scenario, NativeChatScreen.TAG_SEND);
                untilNative(scenario, a -> !a.busy && withText(screen(a), "mock openai reply") != null,
                        "next response completes after stop");
                org.junit.Assert.assertFalse(onActivity(scenario, a -> a.history.toString().contains("LATE FIXTURE FRAME")));
                awaitFrame(scenario); screenshot("native-chat-after-stop");
            } finally {
                nativeGate("stop", "start"); nativeGate("stop", "end");
            }
        }
    }

    @Test
    public void nativeProviderErrorRestoresSendWithoutShowingProviderBody() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            assertDashboard(scenario);
            configureProvider(scenario, MOCK_URL, "mock-openai-model", MOCK_KEY);
            typeNative(scenario, "Native provider error");
            tapNative(scenario, NativeChatScreen.TAG_SEND);
            untilNative(scenario, a -> !a.busy && a.history.toString().contains("Native provider error")
                    && sendControlLabel(a, "Send") && tag(a, NativeChatScreen.TAG_THINKING) == null,
                    "failed provider returns composer to idle");
            org.junit.Assert.assertFalse(onActivity(scenario, a -> a.history.toString().contains("TEST ONLY")));
            screenshot("native-chat-provider-error");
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
                typeNative(scenario, "Rotation draft");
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
