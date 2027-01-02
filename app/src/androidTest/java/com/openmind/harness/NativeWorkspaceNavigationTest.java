package com.openmind.harness;

import android.app.Activity;
import android.app.Application;
import android.app.Instrumentation;
import android.content.Context;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.TextView;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.BySelector;
import androidx.test.uiautomator.UiDevice;
import androidx.test.uiautomator.UiObject2;
import androidx.test.uiautomator.Until;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class NativeWorkspaceNavigationTest {
    private static final String STARTUP = "OpenMind Harness\n› Restoring local workspace…";
    private static final String SAVED = "Restored native transcript acceptance";
    private static final int WAIT_MS = 15000;
    private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
    private final Context context = instrumentation.getTargetContext();
    private final UiDevice device = UiDevice.getInstance(instrumentation);

    @Before public void cleanWorkspace() {
        assertTrue(context.getSharedPreferences("omh", Context.MODE_PRIVATE).edit().clear().commit());
    }

    /** Observe the actual Activity draw traversal, not a manually created screen or sleep. */
    @Test public void startupStatusTerminalPaintsBeforeRestoredNativeWorkspace() throws Exception {
        int launcherIcon = context.getPackageManager().getApplicationInfo(context.getPackageName(), 0).icon;
        assertNotEquals("The launcher must not fall back to Android's generic app icon", 0, launcherIcon);
        try (java.io.InputStream launcher = context.getResources().openRawResource(launcherIcon);
             java.io.InputStream artwork = context.getAssets().open("brand/openmind-harness-mark.webp")) {
            android.graphics.Bitmap icon = android.graphics.BitmapFactory.decodeStream(launcher);
            android.graphics.Bitmap original = android.graphics.BitmapFactory.decodeStream(artwork);
            assertNotNull(icon);
            assertNotNull(original);
            assertTrue("Use the existing OpenMind mark unchanged", icon.sameAs(original));
        }
        JSONArray thread = new JSONArray().put(new JSONObject().put("role", "user").put("content", SAVED));
        final String other = "Different local history fixture";
        JSONArray second = new JSONArray().put(new JSONObject().put("role", "user").put("content", other));
        assertTrue(context.getSharedPreferences("omh", Context.MODE_PRIVATE).edit()
                .putString("nativeChatThreads", new JSONArray().put(thread).put(second).toString()).commit());
        Application app = (Application) context.getApplicationContext();
        AtomicReference<String> firstDraw = new AtomicReference<>();
        CountDownLatch observed = new CountDownLatch(1);
        Application.ActivityLifecycleCallbacks lifecycle = new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityPostCreated(Activity activity, Bundle state) {
                if (!(activity instanceof MainActivity)) return;
                View decor = activity.getWindow().getDecorView();
                ViewTreeObserver observer = decor.getViewTreeObserver();
                observer.addOnDrawListener(new ViewTreeObserver.OnDrawListener() {
                    @Override public void onDraw() {
                        if (observed.getCount() == 0) return;
                        View startup = decor.findViewWithTag(NativeChatScreen.TAG_STARTUP);
                        View composer = decor.findViewWithTag(NativeChatScreen.TAG_COMPOSER);
                        Rect bounds = new Rect();
                        if (!(startup instanceof TextView) || !startup.isShown()
                                || !startup.getGlobalVisibleRect(bounds) || bounds.isEmpty()) {
                            firstDraw.set("The first Activity draw had no visible startup terminal");
                        } else if (!STARTUP.contentEquals(((TextView) startup).getText())
                                || !Typeface.MONOSPACE.equals(((TextView) startup).getTypeface())) {
                            firstDraw.set("The first Activity draw did not show the terminal status");
                        } else if (composer == null || composer.isShown()) {
                            firstDraw.set("Workspace controls were not held until restoration");
                        }
                        observed.countDown();
                        decor.post(() -> {
                            ViewTreeObserver current = decor.getViewTreeObserver();
                            if (current.isAlive()) current.removeOnDrawListener(this);
                        });
                    }
                });
            }
            @Override public void onActivityCreated(Activity a, Bundle b) {}
            @Override public void onActivityStarted(Activity a) {}
            @Override public void onActivityResumed(Activity a) {}
            @Override public void onActivityPaused(Activity a) {}
            @Override public void onActivityStopped(Activity a) {}
            @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
            @Override public void onActivityDestroyed(Activity a) {}
        };
        instrumentation.runOnMainSync(() -> app.registerActivityLifecycleCallbacks(lifecycle));
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            assertTrue("Observe the startup screen's first real draw traversal", observed.await(15, TimeUnit.SECONDS));
            assertNull("First Activity frame: " + firstDraw.get(), firstDraw.get());
            require(By.text(SAVED));
            assertTrue(device.wait(Until.gone(By.text(STARTUP)), WAIT_MS));
            scenario.onActivity(a -> {
                View decor = a.getWindow().getDecorView();
                assertFalse(decor.findViewWithTag(NativeChatScreen.TAG_STARTUP).isShown());
                assertTrue(decor.findViewWithTag(NativeChatScreen.TAG_COMPOSER).isShown());
                assertNotNull("Saved message is in the native transcript, not merely its sidebar title",
                        visibleText(decor.findViewWithTag(NativeChatScreen.TAG_HISTORY), SAVED));
            });
            assertFalse(device.hasObject(By.text("Start Workspace")));
            capture("native-restored-after-startup");
            // Enter the actual history surface. On phones it lives in navigation; on tablets in the sidebar.
            if (visible(scenario, NativeChatScreen.TAG_SIDEBAR)) {
                tap(scenario, NativeChatScreen.TAG_SIDEBAR, "Search chats");
            } else {
                tap(scenario, NativeChatScreen.TAG_MENU);
                click("Search chats");
            }
            require(By.text("Chat history"));
            UiObject2 search = require(By.clazz("android.widget.EditText"));
            search.setText("does-not-exist-in-either-history");
            require(By.text("No matching chats"));
            search.setText("restored native");
            androidx.test.espresso.Espresso.closeSoftKeyboard();
            UiObject2 list = require(By.clazz("android.widget.ListView"));
            UiObject2 found = list.wait(Until.findObject(By.text(SAVED)), WAIT_MS);
            assertNotNull("Positive match on real history row", found);
            assertNull("Unrelated chat excluded", list.findObject(By.text(other)));
            found.longClick();
            require(By.text("★ " + SAVED)).click();
            assertTrue(device.wait(Until.gone(By.text("Chat history")), WAIT_MS));
            final String prior = context.getSharedPreferences("omh", Context.MODE_PRIVATE)
                    .getString("nativeChatThreads", "");
            scenario.onActivity(a -> {
                View root = a.getWindow().getDecorView();
                android.widget.EditText draft = root.findViewWithTag(NativeChatScreen.TAG_COMPOSER);
                View edit = visibleText(root.findViewWithTag(NativeChatScreen.TAG_HISTORY), "Edit as draft");
                assertNotNull("Visible edit action on the user message", edit);
                assertTrue(edit.performClick());
                assertEquals(SAVED, draft.getText().toString());
                draft.setText("Keep my own draft");
                assertTrue(edit.performClick());
                assertEquals("Keep my own draft", draft.getText().toString());
                assertNotNull("Existing draft is protected", draft.getError());
                assertFalse("Editing must not send", a.busy);
                assertEquals(prior, a.prefs.getString("nativeChatThreads", ""));
                assertTrue(a.prefs.getStringSet("pinnedChats", java.util.Collections.emptySet()).contains("0"));
            });
        } finally {
            instrumentation.runOnMainSync(() -> app.unregisterActivityLifecycleCallbacks(lifecycle));
        }
    }

    /** Pixel-coordinate taps on the native window plus real Android dialog/activity routing. */
    @Test public void visiblePhoneTabletNavigationAndAllSettingsRoutes() throws Exception {
        device.setOrientationNatural();
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            require(By.text("What can I help you build?"));
            AtomicReference<Boolean> wideState = new AtomicReference<>();
            scenario.onActivity(a -> {
                View root = a.getWindow().getDecorView().findViewWithTag(NativeChatScreen.TAG_SCREEN);
                wideState.set(root.getWidth() >= Math.round(a.getResources().getDisplayMetrics().density * 700));
            });
            boolean wide = wideState.get();
            assertEquals("Sidebar is visible only at the wide breakpoint", wide,
                    visible(scenario, NativeChatScreen.TAG_SIDEBAR));
            assertEquals(wide, visible(scenario, NativeChatScreen.TAG_SETTINGS));
            assertEquals(wide, visible(scenario, NativeChatScreen.TAG_PROVIDER));
            scenario.onActivity(a -> {
                View root = a.getWindow().getDecorView();
                int target = Math.round(a.getResources().getDisplayMetrics().density * 48);
                for (String tag : new String[]{NativeChatScreen.TAG_MENU, NativeChatScreen.TAG_NEW_CHAT}) {
                    View action = root.findViewWithTag(tag);
                    assertTrue("Toolbar touch target must remain accessible", action.getWidth() >= target && action.getHeight() >= target);
                    assertNotNull("Icon-only action needs an accessible name", action.getContentDescription());
                }
                View prompt = root.findViewWithTag(NativeChatScreen.TAG_SUGGESTION);
                View history = root.findViewWithTag(NativeChatScreen.TAG_HISTORY);
                assertTrue("Prompt actions wrap text, not the viewport", prompt.getWidth() < history.getWidth());
                assertTrue("Suggestion keeps its minimum touch target", prompt.getHeight() >= target);
            });
            capture(wide ? "native-clean-chat-tablet" : "native-clean-chat-phone");
            tap(scenario, NativeChatScreen.TAG_MENU);
            if (wide) {
                require(By.desc("Show sidebar"));
                assertFalse(visible(scenario, NativeChatScreen.TAG_SIDEBAR));
                tap(scenario, NativeChatScreen.TAG_MENU);
                require(By.desc("Hide sidebar"));
                assertTrue(visible(scenario, NativeChatScreen.TAG_SIDEBAR));
                capture("native-tablet-sidebar");
                tap(scenario, NativeChatScreen.TAG_SIDEBAR, "Settings");
            } else {
                require(By.text("Chat navigation"));
                require(By.text("+ New chat"));
                require(By.text("Check runtime"));
                require(By.text("Settings"));
                capture("native-phone-navigation");
                UiObject2 settingsItem = require(By.clazz("android.widget.ListView")).findObject(By.text("Settings"));
                assertNotNull("Settings route contained in phone navigation", settingsItem);
                settingsItem.click();
            }
            require(By.text("Pair native chat runtime"));
            // UiAutomator may not acknowledge a transient native dialog dismissal
            // via an accessibility event. Assert the actual visible outcome.
            device.pressBack();
            assertTrue("System Back closes the navigation Settings dialog",
                    device.wait(Until.gone(By.text("Pair native chat runtime")), WAIT_MS));
            require(By.text("What can I help you build?"));

            if (wide) {
                tap(scenario, NativeChatScreen.TAG_PROVIDER);
            } else {
                tap(scenario, NativeChatScreen.TAG_MENU);
                require(By.textStartsWith("Provider: ")).click();
            }
            require(By.text("Model provider"));
            click("Anthropic-compatible");
            if (!wide) awaitProviderDialogFocusReturn(scenario);
            verifyProvider(scenario, wide);

            openSettings(scenario);
            capture("native-all-settings-routes");
            click("Provider settings");
            require(By.text("https://api.anthropic.com/v1"));
            click("Cancel");

            openSettings(scenario);
            click("MCP evidence");
            require(By.text("Read-only tools. Every request needs your approval."));
            click("Back to chat");
            assertTrue("MCP's visible Back to chat button closes the evidence activity",
                    device.wait(Until.gone(By.text("Read-only tools. Every request needs your approval.")), WAIT_MS));
            verifyProvider(scenario, wide);

            // Dedicated Lab entry in the tablet sidebar and phone navigation.
            if (!wide) tap(scenario, NativeChatScreen.TAG_MENU);
            click("Lab workspace");
            require(By.text("Setup required. No evidence endpoint connected."));
            require(By.text("Aggregate evidence from your own trusted HTTPS MCP endpoint. On-device Lab storage is not included."));
            click("Back to chat");
            assertTrue("Lab closes back to the original chat",
                    device.wait(Until.gone(By.text("Setup required. No evidence endpoint connected.")), WAIT_MS));
            verifyProvider(scenario, wide);

            openSettings(scenario);
            click("Open paired workspace");
            require(By.text("Connect to live dashboard"));
            click("Cancel");

            openSettings(scenario);
            click("Pair native chat runtime");
            require(By.text("Connect only to your own trusted Harness. Provider keys stay separate."));
            runtimeTokenDoesNotFollowAddress("Trusted HTTPS origin", "Runtime access token", "Connect");
            require(By.text(Pattern.compile("Connect", Pattern.CASE_INSENSITIVE)));
            click("Cancel");

            openSettings(scenario);
            click("Runtime discovery");
            runtimeTokenDoesNotFollowAddress("HTTPS runtime address", "Discovery token", "Check");
            // The list row and dialog title share a label; check a unique control.
            require(By.text(Pattern.compile("Check", Pattern.CASE_INSENSITIVE)));
            click("Close");
            assertTrue(visible(scenario, NativeChatScreen.TAG_COMPOSER));
            verifyProvider(scenario, wide);
            // Drive the same Gemini choice available to a real tester; do not call the cloud API.
            if (wide) tap(scenario, NativeChatScreen.TAG_PROVIDER);
            else { tap(scenario, NativeChatScreen.TAG_MENU); require(By.textStartsWith("Provider: ")).click(); }
            require(By.text("Model provider"));
            click("Gemini");
            if (!wide) awaitProviderDialogFocusReturn(scenario);
            openSettings(scenario);
            click("Provider settings");
            require(By.text("Gemini settings"));
            require(By.text("https://generativelanguage.googleapis.com/v1beta"));
            click("Cancel");
        } finally { device.unfreezeRotation(); }
    }

    private static View visibleText(View view, String text) {
        if (view == null || !view.isShown()) return null;
        if (view instanceof TextView && text.contentEquals(((TextView) view).getText())
                && view.getGlobalVisibleRect(new Rect())) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = visibleText(group.getChildAt(i), text);
                if (found != null) return found;
            }
        }
        return null;
    }

    /** Wait for the actual activity window to receive input again after the provider dialog closes. */
    private void awaitProviderDialogFocusReturn(ActivityScenario<MainActivity> scenario) {
        assertTrue("Provider dialog visibly dismissed before reopening the phone menu",
                device.wait(Until.gone(By.text("Model provider")), WAIT_MS));
        long deadline = android.os.SystemClock.uptimeMillis() + WAIT_MS;
        boolean wasFocused = false;
        do {
            AtomicReference<Boolean> focused = new AtomicReference<>(false);
            scenario.onActivity(a -> {
                View menu = a.getWindow().getDecorView().findViewWithTag(NativeChatScreen.TAG_MENU);
                focused.set(a.hasWindowFocus() && menu != null && menu.hasWindowFocus()
                        && menu.isEnabled() && menu.isShown() && menu.getGlobalVisibleRect(new Rect()));
            });
            // A disjoint frame later, the same target must still belong to the focused app window.
            if (focused.get() && wasFocused) return;
            wasFocused = focused.get();
            android.os.SystemClock.sleep(80);
        } while (android.os.SystemClock.uptimeMillis() < deadline);
        throw new AssertionError("Phone menu did not regain real window focus after the provider dialog closed");
    }

    private void verifyProvider(ActivityScenario<MainActivity> scenario, boolean wide) {
        if (wide) {
            require(By.desc("Provider: Anthropic-compatible"));
        } else {
            tap(scenario, NativeChatScreen.TAG_MENU);
            require(By.text("Provider: Anthropic-compatible"));
            click("Close");
            require(By.desc("Navigation menu"));
        }
    }

    // Use the real dialogs without establishing a connection or transmitting a credential.
    private void runtimeTokenDoesNotFollowAddress(String addressHint, String tokenHint, String dialogAction) {
        // Wait for the unique real dialog control, then bind both interactions
        // to its dialog root, never the stale underlying Activity window.
        require(By.text(Pattern.compile(Pattern.quote(dialogAction),Pattern.CASE_INSENSITIVE)));
        androidx.test.espresso.ViewInteraction address = androidx.test.espresso.Espresso.onView(
            org.hamcrest.Matchers.allOf(androidx.test.espresso.matcher.ViewMatchers.withHint(addressHint),
                androidx.test.espresso.matcher.ViewMatchers.isDisplayed()))
            .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog());
        androidx.test.espresso.ViewInteraction token = androidx.test.espresso.Espresso.onView(
            org.hamcrest.Matchers.allOf(androidx.test.espresso.matcher.ViewMatchers.withHint(tokenHint),
                androidx.test.espresso.matcher.ViewMatchers.isDisplayed()))
            .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog());
        address.check(androidx.test.espresso.assertion.ViewAssertions.matches(
            androidx.test.espresso.matcher.ViewMatchers.isDisplayed()));
        token.check((view,missing)->{
            if(missing!=null) throw missing;
            assertTrue(view instanceof android.widget.EditText);
            assertTrue(((android.widget.EditText)view).getTransformationMethod() instanceof android.text.method.PasswordTransformationMethod);
            assertFalse(view.isSaveEnabled());
            assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO,view.getImportantForAutofill());
        });
        address.perform(androidx.test.espresso.action.ViewActions.replaceText("https://first.invalid"));
        token.perform(androidx.test.espresso.action.ViewActions.replaceText("fixture-only"));
        token.check(androidx.test.espresso.assertion.ViewAssertions.matches(
            androidx.test.espresso.matcher.ViewMatchers.withText("fixture-only")));
        address.perform(androidx.test.espresso.action.ViewActions.replaceText("https://second.invalid"),
            androidx.test.espresso.action.ViewActions.closeSoftKeyboard());
        token.check(androidx.test.espresso.assertion.ViewAssertions.matches(
            androidx.test.espresso.matcher.ViewMatchers.withText("")));
    }

    private void openSettings(ActivityScenario<MainActivity> scenario) {
        if (visible(scenario, NativeChatScreen.TAG_SETTINGS)) {
            tap(scenario, NativeChatScreen.TAG_SETTINGS);
        } else {
            tap(scenario, NativeChatScreen.TAG_MENU);
            require(By.text("Settings")).click();
        }
        for (String row : new String[]{"Provider settings", "MCP evidence", "Open paired workspace",
                "Pair native chat runtime", "Runtime discovery"}) require(By.text(row));
    }

    private void click(String label) {
        require(By.text(Pattern.compile(Pattern.quote(label), Pattern.CASE_INSENSITIVE))).click();
    }

    private UiObject2 require(BySelector selector) {
        UiObject2 object = device.wait(Until.findObject(selector), WAIT_MS);
        assertNotNull("Missing visible Android element: " + selector, object);
        return object;
    }

    private boolean visible(ActivityScenario<MainActivity> scenario, String tag) {
        AtomicReference<Boolean> value = new AtomicReference<>(false);
        scenario.onActivity(a -> {
            View v = a.getWindow().getDecorView().findViewWithTag(tag);
            value.set(v != null && v.isShown() && v.getGlobalVisibleRect(new Rect()));
        });
        return value.get();
    }

    private void tap(ActivityScenario<MainActivity> scenario, String tag) {
        tap(scenario, tag, null);
    }

    private void tap(ActivityScenario<MainActivity> scenario, String tag, String childText) {
        AtomicReference<Rect> hit = new AtomicReference<>();
        scenario.onActivity(a -> {
            View v = a.getWindow().getDecorView().findViewWithTag(tag);
            if (childText != null) v = visibleText(v, childText);
            Rect bounds = new Rect();
            if (v != null && v.isShown() && v.isEnabled() && v.getGlobalVisibleRect(bounds)) {
                int[] screen = new int[2], window = new int[2];
                a.getWindow().getDecorView().getLocationOnScreen(screen);
                a.getWindow().getDecorView().getLocationInWindow(window);
                bounds.offset(screen[0] - window[0], screen[1] - window[1]);
                hit.set(bounds);
            }
        });
        assertNotNull("Native control is clipped/unavailable: " + tag, hit.get());
        assertTrue("Native control tap was sent: " + tag,
                device.click(hit.get().centerX(), hit.get().centerY()));
    }

    private void capture(String name) throws Exception {
        File file = new File(context.getCacheDir(), name + ".png");
        assertTrue("Capture real device display: " + name, device.takeScreenshot(file));
        try {
            byte[] png = Files.readAllBytes(file.toPath());
            assertTrue("Nonempty device screenshot: " + name, png.length > 1024);
            HttpURLConnection upload = (HttpURLConnection) new URL(
                    "http://127.0.0.1:18080/upload?file=" + name + ".png").openConnection();
            try {
                upload.setConnectTimeout(5000);
                upload.setReadTimeout(10000);
                upload.setRequestMethod("POST");
                upload.setDoOutput(true);
                upload.setRequestProperty("Content-Type", "image/png");
                upload.setFixedLengthStreamingMode(png.length);
                try (OutputStream stream = upload.getOutputStream()) { stream.write(png); }
                assertEquals("Required device screenshot received: " + name, 200, upload.getResponseCode());
            } finally { upload.disconnect(); }
        } finally { Files.deleteIfExists(file.toPath()); }
    }
}
