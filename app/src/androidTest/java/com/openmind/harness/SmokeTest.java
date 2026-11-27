package com.openmind.harness;

import static androidx.test.espresso.Espresso.onData;
import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.action.ViewActions.replaceText;
import static androidx.test.espresso.action.ViewActions.typeText;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static androidx.test.espresso.matcher.RootMatchers.isDialog;
import static androidx.test.espresso.matcher.ViewMatchers.isDisplayed;
import static androidx.test.espresso.matcher.ViewMatchers.withClassName;
import static androidx.test.espresso.matcher.ViewMatchers.withHint;
import static androidx.test.espresso.matcher.ViewMatchers.withText;
import static org.hamcrest.CoreMatchers.allOf;
import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.CoreMatchers.instanceOf;
import static org.hamcrest.CoreMatchers.is;

import android.content.Context;
import android.os.SystemClock;
import android.widget.Spinner;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.UiDevice;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;

/**
 * Emulator smoke tests for the OMH Android client.
 *
 * Covers: APK installation (implicit — the test runner installs the app),
 * cold startup, native dashboard, chat composer + keyboard, custom provider
 * configuration, mock API response, credential persistence, conversation
 * recovery, screen rotation, and crash-free operation.
 *
 * The mock provider server (tests/mock-provider-server.py) must be running
 * on the CI host. The emulator reaches it at http://10.0.2.2:18080.
 * The app allows plain HTTP to 10.0.2.2/localhost in debug builds only.
 */
@RunWith(AndroidJUnit4.class)
public class SmokeTest {

    private static final String MOCK_URL = "http://10.0.2.2:18080";
    private static final String MOCK_KEY = "omh-test-mock-key";

    @Before
    public void clearPrefs() {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        ctx.getSharedPreferences("omh", Context.MODE_PRIVATE).edit().clear().commit();
    }

    /** Save a screenshot to the app's external files dir (CI pulls it via adb). */
    private void screenshot(String name) {
        try {
            UiDevice device = UiDevice.getInstance(
                    InstrumentationRegistry.getInstrumentation());
            Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
            File dir = ctx.getExternalFilesDir(null);
            if (dir == null) return;
            device.takeScreenshot(new File(dir, name + ".png"));
        } catch (Exception ignored) {
        }
    }

    /** Poll until a view containing the given text is displayed (mock reply wait). */
    private void waitForText(String text, long timeoutMs) {
        long end = SystemClock.uptimeMillis() + timeoutMs;
        while (true) {
            try {
                onView(withText(containsString(text))).check(matches(isDisplayed()));
                return;
            } catch (Exception e) {
                if (SystemClock.uptimeMillis() > end) {
                    throw new AssertionError("Timed out waiting for text: " + text, e);
                }
                SystemClock.sleep(500);
            }
        }
    }

    /** Open Settings and fill in the provider fields, then Save. */
    private void configureProvider(String url, String model, String key) {
        onView(withText("Settings")).perform(click());
        onView(withHint("HTTPS base URL")).inRoot(isDialog())
                .perform(replaceText(url));
        onView(withHint("Model ID")).inRoot(isDialog())
                .perform(replaceText(model));
        // The key field hint is "API key" when no key is saved yet.
        onView(withHint("API key")).inRoot(isDialog())
                .perform(replaceText(key));
        onView(withText("Save")).inRoot(isDialog()).perform(click());
    }

    /** Type a message in the composer and send it. */
    private void sendMessage(String text) {
        onView(withHint("Message OpenMind\u2026")).perform(click(), typeText(text));
        onView(withText("Send")).perform(click());
    }

    @Test
    public void dashboardComposerAndKeyboard() {
        try (ActivityScenario<MainActivity> scenario =
                     ActivityScenario.launch(MainActivity.class)) {
            // Cold startup + native dashboard.
            onView(withText("OPENMIND / HARNESS")).check(matches(isDisplayed()));
            onView(withClassName(is(Spinner.class.getName())))
                    .check(matches(isDisplayed()));
            onView(withHint("Message OpenMind\u2026")).check(matches(isDisplayed()));
            onView(withText("Send")).check(matches(isDisplayed()));
            // Chat composer + keyboard: type and verify the text lands.
            onView(withHint("Message OpenMind\u2026"))
                    .perform(click(), typeText("Hello smoke test"));
            onView(withHint("Message OpenMind\u2026"))
                    .check(matches(withText("Hello smoke test")));
            screenshot("01-dashboard-composer");
        }
    }

    @Test
    public void providerConfigurationAndMockOpenAIReply() {
        try (ActivityScenario<MainActivity> scenario =
                     ActivityScenario.launch(MainActivity.class)) {
            onView(withText("OPENMIND / HARNESS")).check(matches(isDisplayed()));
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
    public void providerConfigurationAndMockAnthropicReply() {
        try (ActivityScenario<MainActivity> scenario =
                     ActivityScenario.launch(MainActivity.class)) {
            onView(withText("OPENMIND / HARNESS")).check(matches(isDisplayed()));
            // Select Anthropic in the provider spinner, then configure it.
            onView(withClassName(is(Spinner.class.getName()))).perform(click());
            onData(allOf(is(instanceOf(String.class)), is("Anthropic")))
                    .perform(click());
            configureProvider(MOCK_URL, "mock-anthropic-model", MOCK_KEY);
            // Mock API response (Anthropic protocol).
            sendMessage("Hello mock Anthropic");
            waitForText("mock anthropic reply", 30000);
            screenshot("04-anthropic-reply");
        }
    }

    @Test
    public void credentialPersistenceAndConversationRecovery() {
        ActivityScenario<MainActivity> scenario =
                ActivityScenario.launch(MainActivity.class);
        onView(withText("OPENMIND / HARNESS")).check(matches(isDisplayed()));
        configureProvider(MOCK_URL, "mock-openai-model", MOCK_KEY);
        sendMessage("Hello mock OpenAI");
        waitForText("mock openai reply", 30000);
        // Full restart: close and relaunch the activity.
        scenario.close();
        scenario = ActivityScenario.launch(MainActivity.class);
        // Conversation recovery: the earlier exchange is still shown.
        onView(withText(containsString("Hello mock OpenAI")))
                .check(matches(isDisplayed()));
        onView(withText(containsString("mock openai reply")))
                .check(matches(isDisplayed()));
        // Credential persistence: reopen Settings; the key is still saved.
        onView(withText("Settings")).perform(click());
        onView(withHint("API key (saved)")).inRoot(isDialog())
                .check(matches(isDisplayed()));
        onView(withText("Cancel")).inRoot(isDialog()).perform(click());
        screenshot("05-persistence-recovery");
        scenario.close();
    }

    @Test
    public void screenRotation() throws Exception {
        UiDevice device = UiDevice.getInstance(
                InstrumentationRegistry.getInstrumentation());
        try (ActivityScenario<MainActivity> scenario =
                     ActivityScenario.launch(MainActivity.class)) {
            onView(withText("OPENMIND / HARNESS")).check(matches(isDisplayed()));
            // Rotate to landscape; the dashboard must survive.
            device.setOrientationLeft();
            onView(withText("OPENMIND / HARNESS")).check(matches(isDisplayed()));
            onView(withHint("Message OpenMind\u2026")).check(matches(isDisplayed()));
            screenshot("06-rotated-landscape");
            // Rotate back to portrait; still intact, no crash.
            device.setOrientationNatural();
            onView(withText("OPENMIND / HARNESS")).check(matches(isDisplayed()));
            screenshot("07-rotated-portrait");
        }
    }
}
