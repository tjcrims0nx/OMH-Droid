package com.openmind.harness;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.os.SystemClock;
import android.util.Base64;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URL;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Predicate;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;

import static org.junit.Assert.*;

/** Real Android Activity, native provider settings, KeyStore and socket-backed TLS. */
@RunWith(AndroidJUnit4.class)
public class NativeProviderHttpsTest {
    private static final String ORIGIN = "https://127.0.0.1:18443";
    private static final String BASE = ORIGIN + "/native-provider/v1";
    private static final String MODEL = "android-https-fixture";
    private static final String KEY = "android-native-provider-fixture-key-not-a-credential";
    private static final String REJECTED_KEY = "android-native-provider-rejected-fixture-key";
    private static final String INITIAL = "Native HTTPS initial authenticated reply";
    private static final String RELAUNCH = "Native HTTPS after launch";
    private static final String COPY_SENTINEL = "CI clipboard unchanged before explicit Copy";

    private SSLSocketFactory fixture() throws Exception {
        String encoded = InstrumentationRegistry.getArguments().getString("mcpFixtureCa");
        assertNotNull("Required Android fixture CA was not provided", encoded);
        KeyStore trust = KeyStore.getInstance(KeyStore.getDefaultType());
        trust.load(null);
        trust.setCertificateEntry("omh-local-ci", CertificateFactory.getInstance("X.509")
               .generateCertificate(new ByteArrayInputStream(Base64.decode(encoded, Base64.DEFAULT))));
        TrustManagerFactory tm = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tm.init(trust);
        SSLContext tls = SSLContext.getInstance("TLS");
        tls.init(null, tm.getTrustManagers(), null);
        return tls.getSocketFactory();
    }

    private static <T> T activity(ActivityScenario<MainActivity> scenario, Function<MainActivity,T> fn) {
        AtomicReference<T> result = new AtomicReference<>();
        scenario.onActivity(a -> result.set(fn.apply(a)));
        return result.get();
    }

    private static void until(ActivityScenario<MainActivity> scenario, Predicate<MainActivity> predicate) {
        long stop = SystemClock.uptimeMillis() + 20_000;
        do {
            if (activity(scenario, predicate::test)) return;
            SystemClock.sleep(80);
        } while(SystemClock.uptimeMillis() < stop);
        fail("Expected native HTTPS provider state did not appear");
    }

    private static EditText field(View view, String hint) {
        if (view instanceof EditText && hint.contentEquals(((EditText)view).getHint())) return (EditText)view;
        if (view instanceof ViewGroup) {
            ViewGroup parent = (ViewGroup)view;
            for(int i = 0; i < parent.getChildCount(); i++) {
                EditText found = field(parent.getChildAt(i), hint);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void form(ActivityScenario<MainActivity> scenario, String address, String key,
                             String savedAddress, boolean shouldSave) {
        scenario.onActivity(a -> {
            AlertDialog dialog = a.configure(); // Same actual form invoked by Settings.
            assertNotNull(dialog);
            View decor = dialog.getWindow().getDecorView();
            EditText endpoint = field(decor,"HTTPS base URL");
            EditText model = field(decor,"Model ID");
            EditText secret = field(decor,a.prefs.contains("openaikey") ? "API key (saved)" : "API key");
            assertNotNull(endpoint);
            assertNotNull(model);
            assertNotNull(secret);
            assertEquals("Saved secrets must not refill the native field", 0, secret.getText().length());
            if (savedAddress != null) assertEquals(savedAddress, endpoint.getText().toString());
            endpoint.setText(address);
            model.setText(MODEL);
            if (key != null) secret.setText(key);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            assertEquals("Provider form acceptance", shouldSave, !dialog.isShowing());
            if (!shouldSave) {
                assertNotNull("Native URL error should explain rejection", endpoint.getError());
                dialog.dismiss();
            }
        });
    }

    private static void nativeSend(ActivityScenario<MainActivity> scenario,String text,boolean success) {
        scenario.onActivity(a -> {
            View root = a.getWindow().getDecorView();
            EditText composer = root.findViewWithTag(NativeChatScreen.TAG_COMPOSER);
            View send = root.findViewWithTag(NativeChatScreen.TAG_SEND);
            assertNotNull(composer);
            assertNotNull(send);
            assertTrue(composer.isShown() && send.isShown());
            composer.setText(text);
            assertTrue(send.isEnabled() && send.performClick());
        });
        until(scenario,a -> !a.busy && (success ? "completed" : "failed").equals(a.phase));
        assertEquals("Only a completed authorized TLS response reaches history",success,
                activity(scenario,a -> a.history.toString().contains("Verified native TLS: "+text)));
    }

    private static ClipboardManager clipboard(MainActivity a) {
        ClipboardManager manager = a.getSystemService(ClipboardManager.class);
        assertNotNull(manager);
        return manager;
    }

    private static void seedClipboard(ActivityScenario<MainActivity> scenario) {
        // This test runs on a disposable CI emulator. Never read a preexisting clipboard.
        until(scenario, MainActivity::hasWindowFocus);
        scenario.onActivity(a -> clipboard(a).setPrimaryClip(ClipData.newPlainText("CI", COPY_SENTINEL)));
    }

    private static void assertClipboardText(ClipData clip, String expected) {
        assertNotNull("Clipboard must contain the synthetic test text", clip);
        assertEquals("Only the response text is copied", 1, clip.getItemCount());
        CharSequence actual = clip.getItemAt(0).getText();
        assertNotNull(actual);
        assertTrue("Clipboard must equal the exact expected text", expected.contentEquals(actual));
        assertNull(clip.getItemAt(0).getUri());
        assertNull(clip.getItemAt(0).getIntent());
    }

    private static Button replyCopyFor(View view, String expected) {
        if (view instanceof Button && NativeChatScreen.TAG_COPY_REPLY.equals(view.getTag())) {
            // Find the copy action belonging to this response, not an older response in the same history.
            ViewGroup card = (ViewGroup) view.getParent();
            for (int i = 0; i < card.getChildCount(); i++) {
                View child = card.getChildAt(i);
                if (child != view && child instanceof TextView && expected.contentEquals(((TextView) child).getText())) {
                    return (Button) view;
                }
            }
        }
        Button match = null;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                Button candidate = replyCopyFor(group.getChildAt(i), expected);
                if (candidate != null) {
                    assertNull("One Copy action per exact fixture response", match);
                    match = candidate;
                }
            }
        }
        return match;
    }

    private static void copyReply(ActivityScenario<MainActivity> scenario, String prompt) {
        until(scenario, MainActivity::hasWindowFocus);
        scenario.onActivity(a -> {
            ClipboardManager manager = clipboard(a);
            try {
                assertClipboardText(manager.getPrimaryClip(), COPY_SENTINEL);
                String expected = "Verified native TLS: " + prompt;
                Button copy = replyCopyFor(a.getWindow().getDecorView(), expected);
                assertNotNull("Each completed assistant response must have a native Copy footer", copy);
                assertTrue(copy.isShown() && copy.isEnabled());
                assertEquals("Copy reply", copy.getContentDescription());
                assertTrue("Exercise the actual footer action", copy.performClick());
                assertEquals("Copied", copy.getText().toString());
                ClipData result = manager.getPrimaryClip();
                assertClipboardText(result, expected);
                assertTrue(result.getDescription().hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN));
                assertEquals("OpenMind reply", result.getDescription().getLabel());
                assertNotNull(result.getDescription().getExtras());
                assertTrue(result.getDescription().getExtras().getBoolean("android.content.extra.IS_SENSITIVE"));
            } finally {
                manager.setPrimaryClip(ClipData.newPlainText("CI", COPY_SENTINEL));
            }
        });
    }

    private JSONObject stats(SSLSocketFactory pinned) throws Exception {
        HttpsURLConnection c = (HttpsURLConnection)new URL(ORIGIN+"/native-provider/stats").openConnection();
        c.setSSLSocketFactory(pinned);
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(5000);
        c.setReadTimeout(5000);
        try {
            assertEquals(200,c.getResponseCode());
            try(InputStream in=c.getInputStream()) {
                return new JSONObject(NativeChatTransport.utf8(NativeChatTransport.readBounded(in,4096)));
            }
        } finally { c.disconnect(); }
    }

    @Test public void customProviderFormUsesKeystoreAndRealTlsWithoutForwardingBearer() throws Exception {
        assertTrue(InstrumentationRegistry.getInstrumentation().getTargetContext()
                .getSharedPreferences("omh",0).edit().clear().commit());
        SSLSocketFactory pinned=fixture();
        SSLSocketFactory previous=HttpsURLConnection.getDefaultSSLSocketFactory();
        JSONObject baseline=stats(pinned); // Prove the fixture is live, independently of app default trust.
        String ciphertext;
        try {
            try (ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
                until(scenario,a -> a.getWindow().getDecorView().findViewWithTag(NativeChatScreen.TAG_SEND)!=null);
                form(scenario,"https://username@127.0.0.1:18443/native-provider/v1",KEY,null,false);
                assertFalse(activity(scenario,a -> a.prefs.contains("openaikey")));
                form(scenario,BASE,KEY,null,true);
                ciphertext=activity(scenario,a -> a.prefs.getString("openaikey",""));
                assertFalse(ciphertext.isEmpty());
                assertFalse("Stored value cannot contain the API key",ciphertext.contains(KEY));
                nativeSend(scenario,"Native HTTPS untrusted certificate",false);
                assertEquals("No Authorization reaches an untrusted TLS peer",baseline.toString(),stats(pinned).toString());
                // Scope only trust of the ephemeral local CA to this instrumentation process.
                // Keep the stock hostname verifier and restore the regular TLS factory in finally.
                HttpsURLConnection.setDefaultSSLSocketFactory(pinned);
                form(scenario,BASE,REJECTED_KEY,BASE,true);
                nativeSend(scenario,"Native HTTPS rejected credential",false);
                scenario.onActivity(a -> {
                    java.util.ArrayList<View> notices = new java.util.ArrayList<>();
                    a.getWindow().getDecorView().findViewsWithText(notices,
                        "Provider authentication failed (HTTP 401). In Settings, check the HTTPS base URL and replace your API key.",
                        View.FIND_VIEWS_WITH_TEXT);
                    assertTrue("Visible, actionable authentication error", notices.stream().anyMatch(v ->
                        v.isShown() && v instanceof android.widget.TextView &&
                        ((android.widget.TextView)v).getText().toString().equals(
                            "Provider authentication failed (HTTP 401). In Settings, check the HTTPS base URL and replace your API key.")));
                });
                assertEquals(baseline.getInt("unauthorized")+1,stats(pinned).getInt("unauthorized"));
                assertTrue("Failed requests and user messages must not expose a reply Copy action",
                        activity(scenario,a -> a.getWindow().getDecorView().findViewWithTag(NativeChatScreen.TAG_COPY_REPLY)==null));
                form(scenario,BASE,KEY,BASE,true);
                ciphertext=activity(scenario,a -> a.prefs.getString("openaikey",""));
                seedClipboard(scenario);
                nativeSend(scenario,INITIAL,true);
                copyReply(scenario,INITIAL);
                form(scenario,ORIGIN+"/native-provider/redirect",null,BASE,false);
                assertEquals("Changing the destination requires keys to be re-entered",BASE,
                             activity(scenario,a -> a.prefs.getString("openaiurl","")));
                assertEquals(ciphertext,activity(scenario,a -> a.prefs.getString("openaikey","")));
            }
            try (ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
                until(scenario,a -> a.getWindow().getDecorView().findViewWithTag(NativeChatScreen.TAG_SEND)!=null);
                assertEquals(ciphertext,activity(scenario,a -> a.prefs.getString("openaikey","")));
                assertEquals(BASE,activity(scenario,a -> a.prefs.getString("openaiurl","")));
                seedClipboard(scenario);
                nativeSend(scenario,RELAUNCH,true);
                copyReply(scenario,RELAUNCH);
                form(scenario,"https://localhost:18443/native-provider/v1",KEY,BASE,true);
                nativeSend(scenario,"Native HTTPS wrong certificate hostname",false);
                form(scenario,ORIGIN+"/native-provider/redirect",KEY,
                    "https://localhost:18443/native-provider/v1",true);
                nativeSend(scenario,"Native HTTPS redirect",false);
            }
            JSONObject after=stats(pinned);
            assertEquals(baseline.getInt("calls")+2,after.getInt("calls"));
            assertEquals(baseline.getInt("unauthorized")+1,after.getInt("unauthorized"));
            assertEquals(baseline.getInt("redirect")+1,after.getInt("redirect"));
            assertEquals("Bearer did not reach the redirect target, a mismatched certificate, or any unexpected path",
                    baseline.getInt("unexpected"),after.getInt("unexpected"));
        } finally {
            HttpsURLConnection.setDefaultSSLSocketFactory(previous);
            InstrumentationRegistry.getInstrumentation().getTargetContext().getSharedPreferences("omh",0).edit().clear().commit();
        }
    }
}
