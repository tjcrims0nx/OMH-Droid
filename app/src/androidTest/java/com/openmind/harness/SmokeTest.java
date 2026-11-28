package com.openmind.harness;

import android.content.Context;
import android.os.SystemClock;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.UiDevice;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Emulator smoke tests for the OMH Android client (Jetpack Compose UI).
 *
 * WHITE-BOX tests: they drive the app through its own Activity fields and
 * methods (same package, so public members are accessible) instead of
 * through UiAutomator/Espresso view lookups. The TCG software emulator
 * cannot support UI-automation frameworks at all — Espresso fails on
 * window focus (RootViewWithoutFocusException) and UiAutomator's
 * accessibility hierarchy never contains the views (30s polls find
 * nothing) — even though the app installs, launches, reaches RESUMED,
 * displays and never crashes. So these tests verify the app's real
 * behaviour directly: the Compose content is attached, the composer
 * state round-trips, provider config is stored (Keystore-encrypted key)
 * and used, the mock API replies arrive, credentials and conversations
 * survive a restart, rotation keeps the activity alive, and nothing
 * crashes. Screenshots still capture the real framebuffer.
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

    /**
     * Assert the Compose dashboard is attached: the content view holds an
     * AndroidComposeView once setContent has run in onCreate.
     */
    private void assertDashboard(ActivityScenario<MainActivity> scenario) {
        onActivity(scenario, a -> {
            android.view.View content = a.findViewById(android.R.id.content);
            if (content == null) {
                throw new AssertionError("No content view");
            }
            if (!(content instanceof android.view.ViewGroup)) {
                throw new AssertionError("Content view is not a ViewGroup");
            }
            android.view.ViewGroup root = (android.view.ViewGroup) content;
            if (root.getChildCount() == 0) {
                throw new AssertionError("Content view has no children (Compose not set)");
            }
            boolean hasCompose = false;
            for (int i = 0; i < root.getChildCount(); i++) {
                if (root.getChildAt(i).getClass().getName().contains("Compose")) hasCompose = true;
            }
            if (!hasCompose) {
                throw new AssertionError("No Compose view in content (found: "
                        + root.getChildAt(0).getClass().getName() + ")");
            }
            return null;
        });
    }

    /**
     * Configure the provider exactly as the Settings screen does: store the
     * URL + model in SharedPreferences and the key Keystore-encrypted.
     * The prefix follows the selected provider (openai / anthropic).
     */
    private void configureProvider(ActivityScenario<MainActivity> scenario,
                                   String url, String model, String key) {
        onActivity(scenario, a -> {
            try {
                String p = a.prefix();
                // Key format MUST match the app exactly: prefix + "url" /
                // "model" / "key" with NO dot (e.g. "openaiurl"). The app
                // reads p+"url" in submit(); dotted keys are never read,
                // so submit() would find empty config and open Settings
                // instead of calling the API.
                a.getPrefs().edit()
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
            a.setComposerText(text);
            a.submit();
            return null;
        });
    }

    /** Poll the persisted conversation history until it contains the text. */
    private void waitForHistory(ActivityScenario<MainActivity> scenario,
                                String text, long timeoutMs) {
        long end = SystemClock.uptimeMillis() + timeoutMs;
        while (true) {
            String h = onActivity(scenario, a -> a.getHistory().toString());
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
        return onActivity(scenario, a -> a.getPrefs().getString(key, null));
    }

    @Test
    public void dashboardComposerAndKeyboard() {
        try (ActivityScenario<MainActivity> scenario =
                     ActivityScenario.launch(MainActivity.class)) {
            // Cold startup + native Compose dashboard.
            assertDashboard(scenario);
            // Chat composer: type and verify the text lands in the composer.
            onActivity(scenario, a -> {
                a.setComposerText("Hello smoke test");
                return null;
            });
            String composerText = onActivity(scenario, a -> a.getComposerText());
            if (!"Hello smoke test".equals(composerText)) {
                throw new AssertionError("Composer text wrong: " + composerText);
            }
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
    public void providerConfigurationAndMockAnthropicReply() {
        try (ActivityScenario<MainActivity> scenario =
                     ActivityScenario.launch(MainActivity.class)) {
            assertDashboard(scenario);
            // Select Anthropic in the provider selector, then configure it.
            onActivity(scenario, a -> {
                a.setSelectedProvider(1);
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
                return a.decrypt(a.getPrefs().getString("openaikey", ""));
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

    @Test
    public void screenRotation() throws Exception {
        try (ActivityScenario<MainActivity> scenario =
                     ActivityScenario.launch(MainActivity.class)) {
            assertDashboard(scenario);
            // Rotate to landscape; the dashboard must survive.
            device.setOrientationLeft();
            assertDashboard(scenario);
            screenshot("06-rotated-landscape");
            // Rotate back to portrait; still intact, no crash.
            device.setOrientationNatural();
            assertDashboard(scenario);
            screenshot("07-rotated-portrait");
        }
    }
}
