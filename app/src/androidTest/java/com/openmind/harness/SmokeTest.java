package com.openmind.harness;

import android.content.Context;
import android.os.SystemClock;
import android.widget.Spinner;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.UiDevice;
import androidx.test.uiautomator.UiObject;
import androidx.test.uiautomator.UiObjectNotFoundException;
import androidx.test.uiautomator.UiSelector;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;

/**
 * Emulator smoke tests for the OMH Android client.
 *
 * Uses UiAutomator (NOT Espresso) for all UI interaction. Espresso's
 * RootViewPicker requires the activity window to have focus, and on the
 * slow TCG software emulator the window never gains focus within
 * Espresso's 10s timeout — every test failed with
 * RootViewWithoutFocusException on three consecutive TCG runs, even
 * though the app installed, launched, reached RESUMED and never crashed.
 * UiAutomator works through the accessibility framework and does not
 * require window focus, so the tests run reliably on TCG.
 *
 * Covers: APK installation (implicit — the test runner installs the app),
 * cold startup, native dashboard, chat composer + keyboard, custom provider
 * configuration, mock API response, credential persistence, conversation
 * recovery, screen rotation, and crash-free operation.
 *
 * The mock provider server (tests/mock-provider-server.py) must be running
 * on the CI host. The emulator reaches it at http://10.0.2.2:18080.
 * The app allows plain HTTP to 10.0.2.2/localhost in debug builds only.
 *
 * Note: an empty EditText's accessibility text is its hint, so fields are
 * found by hint text while empty (e.g. "Model ID", "API key"). The URL
 * field is prefilled with a URL, so it is found by its https text.
 */
@RunWith(AndroidJUnit4.class)
public class SmokeTest {

    private static final String MOCK_URL = "http://10.0.2.2:18080";
    private static final String MOCK_KEY = "omh-test-mock-key";
    private static final String COMPOSER_HINT = "Message OpenMind\u2026";

    private UiDevice device;

    @Before
    public void setUp() {
        device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation());
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        ctx.getSharedPreferences("omh", Context.MODE_PRIVATE).edit().clear().commit();
    }

    /** Save a screenshot to the app's external files dir (CI pulls it via adb). */
    private void screenshot(String name) {
        try {
            Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
            File dir = ctx.getExternalFilesDir(null);
            if (dir == null) return;
            device.takeScreenshot(new File(dir, name + ".png"));
        } catch (Exception ignored) {
        }
    }

    /** Find an object, waiting up to timeoutMs. Throws if it never appears. */
    private UiObject waitFor(UiSelector sel, long timeoutMs) {
        UiObject o = device.findObject(sel);
        if (o.waitForExists(timeoutMs)) return o;
        // Diagnostic: dump the accessibility hierarchy so CI can show
        // whether the tree is empty/stale or just missing this node.
        // TCG is so slow the dumps may time out or return an empty tree.
        try {
            Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
            File dir = ctx.getExternalFilesDir(null);
            if (dir != null) {
                device.dumpWindowHierarchy(new File(dir, "hierarchy-dump.xml"));
            }
        } catch (Exception ignored) {
        }
        throw new AssertionError("Object not found: " + sel);
    }

    private UiObject byText(String text) {
        return waitFor(new UiSelector().text(text), 10000);
    }

    private UiObject byTextContains(String text) {
        return waitFor(new UiSelector().textContains(text), 10000);
    }

    private void clickText(String text) throws UiObjectNotFoundException {
        byText(text).click();
    }

    private void assertVisible(String text) {
        // Poll (do not check once): on slow TCG the accessibility tree lags
        // behind the activity actually drawing, so an immediate .exists()
        // fails even though the view appears a moment later.
        waitFor(new UiSelector().text(text), 30000);
    }

    private void assertVisibleContains(String text) {
        waitFor(new UiSelector().textContains(text), 30000);
    }

    /** Poll until text containing the given string appears. */
    private void waitForText(String text, long timeoutMs) {
        long end = SystemClock.uptimeMillis() + timeoutMs;
        while (true) {
            if (device.findObject(new UiSelector().textContains(text)).exists()) return;
            if (SystemClock.uptimeMillis() > end) {
                throw new AssertionError("Timed out waiting for text: " + text);
            }
            SystemClock.sleep(500);
        }
    }

    /** Wait until the Settings dialog has closed. */
    private void waitForDialogClosed() {
        long end = SystemClock.uptimeMillis() + 10000;
        while (device.findObject(new UiSelector().text("Provider settings")).exists()) {
            if (SystemClock.uptimeMillis() > end) {
                throw new AssertionError("Settings dialog did not close");
            }
            SystemClock.sleep(200);
        }
    }

    /** Open Settings and fill in the provider fields, then Save. */
    private void configureProvider(String url, String model, String key)
            throws UiObjectNotFoundException {
        clickText("Settings");
        byText("Provider settings");
        // URL field is prefilled with a URL; find it by its https text.
        UiObject urlField = byTextContains("https://");
        urlField.click();
        urlField.setText(url);
        // Model field is empty; its accessibility text is the hint.
        UiObject modelField = byText("Model ID");
        modelField.click();
        modelField.setText(model);
        // Key field is empty; its accessibility text is the hint "API key".
        UiObject keyField = byText("API key");
        keyField.click();
        keyField.setText(key);
        clickText("Save");
        waitForDialogClosed();
    }

    /** Type a message in the composer and send it. */
    private void sendMessage(String text) throws UiObjectNotFoundException {
        UiObject composer = byText(COMPOSER_HINT);
        composer.click();
        composer.setText(text);
        clickText("Send");
    }

    @Test
    public void dashboardComposerAndKeyboard() throws UiObjectNotFoundException {
        try (ActivityScenario<MainActivity> scenario =
                     ActivityScenario.launch(MainActivity.class)) {
            // Cold startup + native dashboard.
            assertVisible("OPENMIND / HARNESS");
            waitFor(new UiSelector().className(Spinner.class.getName()), 10000);
            assertVisible(COMPOSER_HINT);
            assertVisible("Send");
            // Chat composer + keyboard: type and verify the text lands.
            UiObject composer = byText(COMPOSER_HINT);
            composer.click();
            composer.setText("Hello smoke test");
            assertVisible("Hello smoke test");
            screenshot("01-dashboard-composer");
        }
    }

    @Test
    public void providerConfigurationAndMockOpenAIReply() throws UiObjectNotFoundException {
        try (ActivityScenario<MainActivity> scenario =
                     ActivityScenario.launch(MainActivity.class)) {
            assertVisible("OPENMIND / HARNESS");
            // Custom provider configuration (OpenAI-compatible, the default).
            configureProvider(MOCK_URL, "mock-openai-model", MOCK_KEY);
            screenshot("02-provider-configured");
            // Mock API response.
            sendMessage("Hello mock OpenAI");
            waitForText("mock openai reply", 30000);
            screenshot("03-openai-reply");
        }
    }

    @Test
    public void providerConfigurationAndMockAnthropicReply() throws UiObjectNotFoundException {
        try (ActivityScenario<MainActivity> scenario =
                     ActivityScenario.launch(MainActivity.class)) {
            assertVisible("OPENMIND / HARNESS");
            // Select Anthropic in the provider spinner, then configure it.
            UiObject spinner = waitFor(
                    new UiSelector().className(Spinner.class.getName()), 10000);
            spinner.click();
            clickText("Anthropic");
            configureProvider(MOCK_URL, "mock-anthropic-model", MOCK_KEY);
            // Mock API response (Anthropic protocol).
            sendMessage("Hello mock Anthropic");
            waitForText("mock anthropic reply", 30000);
            screenshot("04-anthropic-reply");
        }
    }

    @Test
    public void credentialPersistenceAndConversationRecovery()
            throws UiObjectNotFoundException {
        ActivityScenario<MainActivity> scenario =
                ActivityScenario.launch(MainActivity.class);
        assertVisible("OPENMIND / HARNESS");
        configureProvider(MOCK_URL, "mock-openai-model", MOCK_KEY);
        sendMessage("Hello mock OpenAI");
        waitForText("mock openai reply", 30000);
        // Full restart: close and relaunch the activity.
        scenario.close();
        scenario = ActivityScenario.launch(MainActivity.class);
        // Conversation recovery: the earlier exchange is still shown.
        assertVisibleContains("Hello mock OpenAI");
        assertVisibleContains("mock openai reply");
        // Credential persistence: reopen Settings; the key is still saved.
        clickText("Settings");
        byText("Provider settings");
        assertVisible("API key (saved)");
        assertVisibleContains("10.0.2.2");
        clickText("Cancel");
        waitForDialogClosed();
        screenshot("05-persistence-recovery");
        scenario.close();
    }

    @Test
    public void screenRotation() throws Exception {
        try (ActivityScenario<MainActivity> scenario =
                     ActivityScenario.launch(MainActivity.class)) {
            assertVisible("OPENMIND / HARNESS");
            // Rotate to landscape; the dashboard must survive.
            device.setOrientationLeft();
            assertVisible("OPENMIND / HARNESS");
            assertVisible(COMPOSER_HINT);
            screenshot("06-rotated-landscape");
            // Rotate back to portrait; still intact, no crash.
            device.setOrientationNatural();
            assertVisible("OPENMIND / HARNESS");
            screenshot("07-rotated-portrait");
        }
    }
}
