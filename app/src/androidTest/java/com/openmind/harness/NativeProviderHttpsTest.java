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
import android.widget.ListView;
import android.widget.TextView;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.UiDevice;
import androidx.test.uiautomator.Until;

import org.json.JSONArray;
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
import static androidx.test.espresso.Espresso.onData;
import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.action.ViewActions.longClick;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static androidx.test.espresso.matcher.RootMatchers.isDialog;
import static androidx.test.espresso.matcher.ViewMatchers.isDisplayed;
import static androidx.test.espresso.matcher.ViewMatchers.isDisplayingAtLeast;
import static androidx.test.espresso.matcher.ViewMatchers.withTagValue;
import static androidx.test.espresso.matcher.ViewMatchers.withContentDescription;
import static androidx.test.espresso.matcher.ViewMatchers.withText;
import static org.hamcrest.Matchers.equalTo;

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
        form(scenario, address, key, savedAddress, shouldSave, MODEL);
    }

    private static void form(ActivityScenario<MainActivity> scenario, String address, String key,
                             String savedAddress, boolean shouldSave, String selectedModel) {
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
            model.setText(selectedModel);
            if (key != null) secret.setText(key);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            assertEquals("Provider form acceptance", shouldSave, !dialog.isShowing());
            if (!shouldSave) {
                assertNotNull("Native URL error should explain rejection", endpoint.getError());
                dialog.dismiss();
            }
        });
    }

    private static boolean visibleExact(View root, String value) {
        java.util.ArrayList<View> found = new java.util.ArrayList<>();
        root.findViewsWithText(found, value, View.FIND_VIEWS_WITH_TEXT);
        return found.stream().anyMatch(v -> v.isShown() && v instanceof TextView &&
                value.contentEquals(((TextView)v).getText()));
    }

    // No provider network calls: use the real UI to configure distinct dummy keys on fresh CI state.
    private static void verifyNamedPresets(ActivityScenario<MainActivity> scenario) {
        String[][] expected = {
            {"OpenAI", "openai", "https://api.openai.com/v1"},
            {"Anthropic", "anthropic", "https://api.anthropic.com/v1"},
            {"Gemini", "gemini", "https://generativelanguage.googleapis.com/v1beta"},
            {"DeepSeek", "deepseek", "https://api.deepseek.com"},
            {"Groq", "groq", "https://api.groq.com/openai/v1"},
            {"Together", "together", "https://api.together.ai/v1"},
            {"OpenRouter", "openrouter", "https://openrouter.ai/api/v1"},
            {"GLM / Z.AI", "glm", "https://api.z.ai/api/paas/v4"},
            {"Kimi / Moonshot", "kimi", "https://api.moonshot.ai/v1"},
            {"Qwen", "qwen", "https://dashscope-intl.aliyuncs.com/compatible-mode/v1"},
        };
        java.util.List<PersonalProvider> providers = PersonalProviders.INSTANCE.getAll();
        {
            assertEquals(expected.length + 2, providers.size());
            assertEquals("OpenAI-compatible", providers.get(0).getLabel());
            assertEquals("Anthropic-compatible", providers.get(1).getLabel());
            assertEquals("openai", providers.get(0).getPrefix());
            assertEquals("anthropic", providers.get(1).getPrefix());
            java.util.Set<String> ids = new java.util.HashSet<>(), scopes = new java.util.HashSet<>();
            for (PersonalProvider p : providers) {
                assertTrue("Duplicate provider id", ids.add(p.getId()));
                assertTrue("Duplicate credential scope", scopes.add(p.getPrefix()));
            }
        }
        for (String[] row : expected) {
            scenario.onActivity(a -> {
                int index = -1;
                for (int i = 2; i < providers.size(); i++) if (row[1].equals(providers.get(i).getId())) index = i;
                assertTrue("Missing preset: "+row[0], index >= 2);
                PersonalProvider profile = providers.get(index);
                assertEquals(row[0], profile.getLabel());
                assertEquals(row[2], profile.getFixedBase());
                assertEquals("anthropic".equals(row[1]), profile.getAnthropic());
                assertEquals(row[0]+" returned HTTP 404. In Settings, check that the model ID is available to your API key.",
                        profile.notFoundMessage());
                assertEquals("", profile.configuredBase(""));
                assertEquals("", profile.configuredBase("https://elsewhere.invalid/v1"));
                assertEquals(row[2], profile.configuredBase(row[2]));
                try {
                    if ("gemini".equals(row[1])) {
                        assertEquals("", profile.configuredBase(row[2]+"/openai"));
                        assertEquals(row[2]+"/models/gemini-3.5-flash-lite:streamGenerateContent?alt=sse",
                            GeminiWire.INSTANCE.endpoint(row[2], "").toString());
                    } else {
                        String expectedPost = row[2] + (profile.getAnthropic() ? "/messages" : "/chat/completions");
                        assertEquals(expectedPost, NativeChatTransport.personalEndpoint(row[2],profile.getAnthropic(),false).toString());
                        assertEquals(expectedPost, NativeChatTransport.personalEndpoint(expectedPost,profile.getAnthropic(),false).toString());
                    }
                } catch (Exception e) { throw new AssertionError("Unexpected URL construction error",e); }
                a.selectProvider(index);
                String prefix = "preset-"+row[1]+"-";
                assertEquals(prefix,a.prefix());
                AlertDialog dialog = a.configure(); assertNotNull(dialog);
                View decor = dialog.getWindow().getDecorView();
                assertNull("Named endpoint is not editable", field(decor,"HTTPS base URL"));
                assertTrue("Exact named destination must be visible",visibleExact(decor,row[2]));
                EditText model = field(decor,"Model ID"), secret = field(decor,"API key");
                assertNotNull(model); assertNotNull(secret); assertEquals(0,secret.length());
                assertTrue("Key must be password-masked",secret.getTransformationMethod() instanceof android.text.method.PasswordTransformationMethod);
                assertFalse("Never save key field in instance state",secret.isSaveEnabled());
                String id="ci-"+row[1], key="synthetic-not-a-credential-"+row[1];
                if ("gemini".equals(row[1])) assertEquals("gemini-3.5-flash-lite", model.getText().toString());
                model.setText(id);
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
                assertTrue("First save cannot borrow any other provider's key",dialog.isShowing());
                assertFalse(a.prefs.contains(prefix+"key"));
                secret.setText(key); dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
                assertFalse("Saved "+row[0], dialog.isShowing());
                assertEquals(row[2], a.prefs.getString(prefix+"url",""));
                assertEquals(id, a.prefs.getString(prefix+"model",""));
                String stored=a.prefs.getString(prefix+"key","");
                assertFalse(stored.isEmpty()); assertFalse(stored.contains(key));
            });
        }
        for (PersonalProvider p : providers) {
            if (p.getFixedBase()==null) continue;
            scenario.onActivity(a -> {
                a.selectProvider(providers.indexOf(p));
                try { assertTrue("Wrong credential for "+p.getLabel(),("synthetic-not-a-credential-"+p.getId()).equals(a.decrypt(a.prefs.getString(p.getPrefix()+"key","")))); }
                catch (Exception e) { throw new AssertionError("Credential could not be recovered",e); }
                AlertDialog dialog=a.configure(); View decor=dialog.getWindow().getDecorView();
                assertEquals("ci-"+p.getId(),field(decor,"Model ID").getText().toString());
                assertEquals(0,field(decor,"API key (saved)").length());
                dialog.dismiss();
            });
        }
        scenario.onActivity(a -> {
            int gemini = -1;
            for (int i = 2; i < providers.size(); i++) if ("gemini".equals(providers.get(i).getId())) gemini = i;
            assertTrue(gemini >= 2);
            a.selectProvider(gemini);
            // Simulate the previous tested APK’s saved named Gemini slot. Never silently reuse its key.
            String prefix = "preset-gemini-";
            assertTrue(a.prefs.edit().putString(prefix+"url",GeminiWire.BASE+"/openai").commit());
            AlertDialog migrated = a.configure(); View root = migrated.getWindow().getDecorView();
            assertEquals("ci-gemini", field(root,"Model ID").getText().toString());
            assertEquals(0, field(root,"API key").length());
            migrated.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            assertTrue(migrated.isShowing());
            assertEquals(GeminiWire.BASE+"/openai", a.prefs.getString(prefix+"url",""));
            field(root,"API key").setText("inert-migration-fixture");
            field(root,"Model ID").setText("");
            migrated.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            assertFalse(migrated.isShowing());
            assertFalse(a.prefs.getBoolean(prefix+"retry503",false));
            assertEquals(GeminiWire.BASE, a.prefs.getString(prefix+"url",""));
            assertEquals(GeminiWire.DEFAULT_MODEL,a.prefs.getString(prefix+"model",""));
            a.configure().getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
        });
        // AlertDialog posts its neutral action on the main Looper; don't check before it runs.
        until(scenario,a -> !a.prefs.contains("preset-gemini-key"));
        scenario.onActivity(a -> {
            for (PersonalProvider p : providers) if (p.getFixedBase()!=null)
                assertEquals("Remove isolates provider credentials",!"gemini".equals(p.getId()),a.prefs.contains(p.getPrefix()+"key"));
            a.selectProvider(0);
        });
    }

    private static void verifySavedProfileSwitch(ActivityScenario<MainActivity> scenario) {
        boolean drawer = activity(scenario, a -> !a.getWindow().getDecorView()
                .findViewWithTag(NativeChatScreen.TAG_SETTINGS).isShown());
        scenario.onActivity(a -> {
            View root = a.getWindow().getDecorView();
            View trigger = root.findViewWithTag(drawer ? NativeChatScreen.TAG_MENU : NativeChatScreen.TAG_SETTINGS);
            assertTrue(trigger.isShown() && trigger.performClick());
        });
        if (drawer) onData(equalTo("Settings")).inRoot(isDialog()).perform(click());
        onData(equalTo("Saved profiles")).inRoot(isDialog()).perform(click());
        onData(equalTo("OpenAI · ci-openai")).inRoot(isDialog()).perform(click());
        awaitProfile(scenario, "OpenAI");
        assertEquals("openai", activity(scenario, a -> a.prefs.getString("selectedPersonalId", "")));
        scenario.onActivity(a -> a.selectProvider(0));
    }

    private static void awaitProfile(ActivityScenario<MainActivity> scenario,String label) {
        until(scenario,a -> {
            View picker=a.getWindow().getDecorView().findViewWithTag(NativeChatScreen.TAG_PROVIDER);
            return picker!=null && ("Provider: "+label).contentEquals(picker.getContentDescription()==null ?
                    "" : picker.getContentDescription());
        });
    }

    private static void verifySelectionMigration(ActivityScenario<MainActivity> scenario) {
        scenario.onActivity(a -> assertTrue(a.prefs.edit().remove("selectedPersonalId")
                .remove("selectedRuntimeId").putInt("selected",1).commit()));
        scenario.recreate();
        awaitProfile(scenario,"Anthropic-compatible");
        scenario.onActivity(a -> {
            java.util.List<PersonalProvider> all=PersonalProviders.INSTANCE.getAll();
            int index=-1;
            for (int i=0; i<all.size(); i++) if ("gemini".equals(all.get(i).getId())) index=i;
            assertTrue(index>=2);
            a.selectProvider(index);
            assertEquals("gemini",a.prefs.getString("selectedPersonalId",""));
            assertTrue("Reorder numeric slot, stable ID must win",a.prefs.edit().putInt("selected",1).commit());
        });
        scenario.recreate();
        awaitProfile(scenario,"Gemini");
        scenario.onActivity(a -> assertTrue(a.prefs.edit().remove("selectedPersonalId")
                .putInt("selected",0).putString("selectedRuntimeId","second")
                .putString("pairedCatalog","[{\"id\":\"first\",\"label\":\"First fixture\"},{\"id\":\"second\",\"label\":\"Second fixture\"}]"
                ).commit()));
        scenario.recreate();
        awaitProfile(scenario,"Harness · Second fixture");
        scenario.onActivity(a -> {
            assertNull("Paired runtime never opens personal credential form",a.configure());
            a.selectProvider(0);
            assertEquals("",a.prefs.getString("selectedRuntimeId",""));
            assertTrue(a.prefs.edit().remove("pairedCatalog").commit());
        });
    }

    // Exercise the Android serializer, TLS socket, headers and reply parser for every named
    // protocol mapping. Only this test builds the loopback URL; never contact a provider.
    private void wireContracts(SSLSocketFactory pinned, JSONObject baseline) throws Exception {
        for (PersonalProvider p : PersonalProviders.INSTANCE.getAll()) {
            if (p.getFixedBase()==null) continue;
            String fixtureRoot = ORIGIN+"/native-provider/contract/"+p.getId()+new URL(p.getFixedBase()).getPath();
            org.json.JSONArray messages = new org.json.JSONArray().put(new JSONObject()
                    .put("role","user").put("content","synthetic wire contract"));
            String answer;
            if ("gemini".equals(p.getId())) {
                NativeChatTransport transport = new NativeChatTransport(official -> {
                    assertEquals("https://generativelanguage.googleapis.com/v1beta/models/ci-gemini:streamGenerateContent?alt=sse",official.toString());
                    try { return (java.net.HttpURLConnection)new URL(ORIGIN+"/native-provider/contract/gemini"+official.getFile()).openConnection(); }
                    catch (java.io.IOException e) { throw new AssertionError(e); }
                });
                answer=transport.gemini(p.getFixedBase(),"synthetic-not-a-credential-gemini","ci-gemini",messages,false,text -> {});
            } else {
                answer=new NativeChatTransport().personal(fixtureRoot,p.getAnthropic(),
                    "synthetic-not-a-credential-"+p.getId(),"ci-"+p.getId(),messages,false,text -> {});
            }
            assertEquals("wire ok",answer);
        }
        JSONObject after = stats(pinned).getJSONObject("wire"), before = baseline.getJSONObject("wire");
        assertEquals("Every named profile reached its expected local fixture",10,after.length());
        for (PersonalProvider p : PersonalProviders.INSTANCE.getAll()) if (p.getFixedBase()!=null)
            assertEquals("One protocol request for "+p.getLabel(),before.optInt(p.getId())+1,after.getInt(p.getId()));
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

    private void chooseFromCatalog(ActivityScenario<MainActivity> scenario, SSLSocketFactory pinned,
                                   String savedAddress) throws Exception {
        JSONObject before = stats(pinned);
        AlertDialog dialog = activity(scenario, a -> {
            AlertDialog settings = a.configure();
            View root = settings.getWindow().getDecorView();
            EditText endpoint = field(root, "HTTPS base URL");
            assertEquals(savedAddress, endpoint.getText().toString());
            EditText key = field(root, "API key (saved)");
            assertEquals(0, key.length());
            assertEquals("compatible-fixture", field(root, "Model ID").getText().toString());
            key.setText("discard-on-address-edit");
            assertEquals("A new key must clear the restored account model before a URL edit", 0,
                         field(root, "Model ID").length());
            endpoint.setText(BASE);
            assertEquals(0, key.length());
            assertEquals(0, field(root, "Model ID").length());
            key.setText(KEY);
            return settings;
        });
        String title = "Choose a discovered model";
        until(scenario, a -> visibleExact(dialog.getWindow().getDecorView(), title));
        scenario.onActivity(a -> {
            View root = dialog.getWindow().getDecorView();
            assertEquals("Discovery must not choose for the user", 0, field(root, "Model ID").length());
            java.util.ArrayList<View> matches = new java.util.ArrayList<>();
            root.findViewsWithText(matches, title, View.FIND_VIEWS_WITH_TEXT);
            assertEquals(1, matches.size());
            assertTrue(matches.get(0).performClick());
        });
        androidx.test.espresso.Espresso.onView(androidx.test.espresso.matcher.ViewMatchers.withText(MODEL))
            .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
            .perform(androidx.test.espresso.action.ViewActions.click());
        scenario.onActivity(a -> {
            assertEquals(MODEL, field(dialog.getWindow().getDecorView(), "Model ID").getText().toString());
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            assertFalse(dialog.isShowing());
            assertEquals(MODEL, a.prefs.getString("openaimodel", ""));
        });
        JSONObject after = stats(pinned);
        assertEquals(before.getInt("catalogs") + 1, after.getInt("catalogs"));
        assertEquals("Catalog lookup cannot generate a reply", before.getInt("calls"), after.getInt("calls"));
    }

    private void replaceKeyWithoutSaving(ActivityScenario<MainActivity> scenario, SSLSocketFactory pinned)
            throws Exception {
        JSONObject before = stats(pinned);
        AlertDialog dialog = activity(scenario, MainActivity::configure);
        String title = "Choose a discovered model";
        until(scenario, a -> visibleExact(dialog.getWindow().getDecorView(), title));
        scenario.onActivity(a -> {
            View root = dialog.getWindow().getDecorView();
            assertEquals(MODEL, field(root, "Model ID").getText().toString());
            field(root, "API key (saved)").setText("replacement-fixture-only");
            assertEquals(0, field(root, "Model ID").length());
            assertFalse("Hide stale results immediately", visibleExact(root, title));
        });
        until(scenario, a -> visibleExact(dialog.getWindow().getDecorView(), title));
        scenario.onActivity(a -> {
            View root = dialog.getWindow().getDecorView();
            assertEquals("The new catalog requires explicit selection", 0, field(root, "Model ID").length());
            java.util.ArrayList<View> matches = new java.util.ArrayList<>();
            root.findViewsWithText(matches, title, View.FIND_VIEWS_WITH_TEXT);
            assertEquals(1, matches.size());
            assertTrue(matches.get(0).performClick());
        });
        androidx.test.espresso.Espresso.onView(androidx.test.espresso.matcher.ViewMatchers.withText(MODEL))
            .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
            .check(androidx.test.espresso.assertion.ViewAssertions.doesNotExist());
        androidx.test.espresso.Espresso.onView(androidx.test.espresso.matcher.ViewMatchers.withText("second-account-only"))
            .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
            .perform(androidx.test.espresso.action.ViewActions.click());
        scenario.onActivity(a -> {
            View root = dialog.getWindow().getDecorView();
            assertEquals("second-account-only", field(root, "Model ID").getText().toString());
            field(root, "API key (saved)").setText("");
            assertEquals(0, field(root, "Model ID").length());
            assertFalse("Immediately invalidate the second account", visibleExact(root, title));
        });
        until(scenario, a -> visibleExact(dialog.getWindow().getDecorView(), title));
        scenario.onActivity(a -> {
            View root = dialog.getWindow().getDecorView();
            java.util.ArrayList<View> matches = new java.util.ArrayList<>();
            root.findViewsWithText(matches, title, View.FIND_VIEWS_WITH_TEXT);
            assertEquals(1, matches.size());
            assertTrue(matches.get(0).performClick());
        });
        androidx.test.espresso.Espresso.onView(androidx.test.espresso.matcher.ViewMatchers.withText("second-account-only"))
            .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
            .check(androidx.test.espresso.assertion.ViewAssertions.doesNotExist());
        androidx.test.espresso.Espresso.onView(androidx.test.espresso.matcher.ViewMatchers.withText(MODEL))
            .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
            .perform(androidx.test.espresso.action.ViewActions.click());
        scenario.onActivity(a -> {
            assertEquals(MODEL, field(dialog.getWindow().getDecorView(), "Model ID").getText().toString());
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
            assertEquals(MODEL, a.prefs.getString("openaimodel", ""));
        });
        JSONObject after = stats(pinned);
        assertEquals(before.getInt("catalogs")+2, after.getInt("catalogs"));
        assertEquals(before.getInt("replacements")+1, after.getInt("replacements"));
        assertEquals(before.getInt("calls"), after.getInt("calls"));
    }

    private void chooseFromComposer(ActivityScenario<MainActivity> scenario, SSLSocketFactory pinned) throws Exception {
        JSONObject before = stats(pinned);
        UiDevice device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation());
        for (String id : new String[]{"a-different-model", MODEL}) {
            scenario.onActivity(a -> {
                View root = a.getWindow().getDecorView();
                EditText draft = root.findViewWithTag(NativeChatScreen.TAG_COMPOSER);
                draft.setText("Unsent draft");
                Button trigger = root.findViewWithTag(NativeChatScreen.TAG_MODEL_PICKER);
                assertTrue(trigger.isShown());
                assertSame(root.findViewWithTag(NativeChatScreen.TAG_ATTACHMENT).getParent(),trigger.getParent());
            });
            onView(withTagValue(equalTo((Object) NativeChatScreen.TAG_MODEL_PICKER))).perform(click());
            assertTrue(device.wait(Until.hasObject(By.text(id)), 15000L));
            String alt = "a-different-model";
            if (id.equals(alt)) {
                onView(withText(alt)).inRoot(isDialog()).perform(longClick());
                onView(withContentDescription("Favorite, " + alt)).inRoot(isDialog()).check(matches(isDisplayed()));
            } else {
                // Reopening the picker must preserve the star. Unstarring exposes the recent marker.
                onView(withContentDescription("Favorite, " + alt)).inRoot(isDialog()).perform(longClick());
                onView(withContentDescription("Recent, " + alt)).inRoot(isDialog()).check(matches(isDisplayed()));
            }
            assertEquals("Long press must not select a model", id.equals(alt) ? MODEL : alt,
                    activity(scenario, a -> a.prefs.getString("openaimodel", "")));
            // A long press rebuilds the adapter. Resolve the live row in the focused dialog,
            // then send one short device tap outside Espresso's main-thread gesture loop.
            AtomicReference<View> dialogRoot = new AtomicReference<>();
            int[] point = new int[2];
            onView(withText(id)).inRoot(isDialog()).check(matches(isDisplayingAtLeast(90)))
                    .check((row, missing) -> {
                        if (missing != null) throw missing;
                        assertTrue(row.hasWindowFocus() && row.isEnabled());
                        assertTrue(row.getParent() instanceof ListView);
                        ListView list = (ListView) row.getParent();
                        int position = list.getPositionForView(row);
                        assertTrue(position >= 0 && position < list.getCount());
                        assertTrue(list.isEnabled() && list.getAdapter().isEnabled(position));
                        assertEquals(id, list.getItemAtPosition(position));
                        dialogRoot.set(row.getRootView());
                        row.getLocationOnScreen(point);
                        point[0] += row.getWidth() / 2;
                        point[1] += row.getHeight() / 2;
                    });
            assertTrue("Inject model tap " + id, device.click(point[0], point[1]));
            until(scenario, a -> !dialogRoot.get().isAttachedToWindow() && a.hasWindowFocus());
            scenario.onActivity(a -> {
                View root = a.getWindow().getDecorView();
                EditText draft = root.findViewWithTag(NativeChatScreen.TAG_COMPOSER);
                assertEquals("Unsent draft",draft.getText().toString());
                assertEquals(BASE, a.prefs.getString("openaiurl", ""));
                assertEquals(id,a.prefs.getString("openaimodel",""));
                assertEquals("Selection must not toggle favorites",
                        id.equals(alt) ? java.util.Collections.singleton(alt) : java.util.Collections.emptySet(),
                        a.prefs.getStringSet("openaifavorites", null));
                assertTrue(((Button)root.findViewWithTag(NativeChatScreen.TAG_MODEL_PICKER)).getText().toString().contains(id));
                draft.setText("");
            });
            String recent = activity(scenario, a -> a.prefs.getString("openairecent", ""));
            assertEquals(id, new JSONArray(recent).getString(0));
        }
        JSONObject after = stats(pinned);
        assertEquals(before.getInt("catalogs")+2,after.getInt("catalogs"));
        assertEquals(before.getInt("calls"),after.getInt("calls"));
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
                awaitProfile(scenario,"OpenAI-compatible");
                verifyNamedPresets(scenario);
                verifySavedProfileSwitch(scenario);
                verifySelectionMigration(scenario);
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
                wireContracts(pinned,baseline);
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
                // A user may paste the completed path rather than the base. The on-wire
                // fixture accepts one exact route; double-appending must fail the test.
                String compat = ORIGIN+"/native-provider/v1beta/openai/chat/completions";
                form(scenario,compat,KEY,BASE,true,"unavailable-fixture");
                nativeSend(scenario,"Android compatibility recovery",false);
                scenario.onActivity(a -> {
                    View decor=a.getWindow().getDecorView();
                    assertTrue("Show actionable 404 diagnosis",visibleExact(decor,"Provider returned HTTP 404. In Settings, check the HTTPS base URL and model ID."));
                    java.util.ArrayList<View> leaks=new java.util.ArrayList<>();
                    decor.findViewsWithText(leaks,"SYNTHETIC_PRIVATE_PROVIDER_DETAIL",View.FIND_VIEWS_WITH_TEXT);
                    assertTrue("Suppress raw provider body, including embedded provider text",leaks.isEmpty());
                    assertFalse(a.history.toString().contains("SYNTHETIC_PRIVATE_PROVIDER_DETAIL"));
                });
                assertEquals(baseline.getInt("missingModel")+1, stats(pinned).getInt("missingModel"));
                form(scenario,compat,null,compat,true,"compatible-fixture");
                nativeSend(scenario,"Android compatibility recovery",true);
                assertEquals(baseline.getInt("compatCalls")+1, stats(pinned).getInt("compatCalls"));
                chooseFromCatalog(scenario,pinned,compat);
                replaceKeyWithoutSaving(scenario,pinned);
                chooseFromComposer(scenario,pinned);
                ciphertext=activity(scenario,a -> a.prefs.getString("openaikey",""));
                seedClipboard(scenario);
                nativeSend(scenario,INITIAL,true);
                assertEquals("Selected model reached the authenticated fixture exactly once",
                        baseline.getInt("calls") + 1, stats(pinned).getInt("calls"));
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
                assertEquals(MODEL,activity(scenario,a -> a.prefs.getString("openaimodel","")));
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

    /** Real local TLS only, exact source and later history checked by the dedicated fixture. */
    @Test public void stagedSourceRequiresConsentAndIsExcludedFromLaterChat() throws Exception {
        NativeLocalCodingWorkspaceTest.requireDisposable();
        final String project=NativeLocalCodingWorkspaceTest.uniqueProject();
        final String source="  {\"value\":1}\n", reply="{\"value\":2}\n";
        final String priorQuestion="Workspace ordinary prior question", priorAnswer="Workspace ordinary prior answer";
        final String followup="Workspace ordinary follow-up";
        android.content.SharedPreferences prefs=InstrumentationRegistry.getInstrumentation().getTargetContext().getSharedPreferences("omh",0);
        org.json.JSONArray seed=new org.json.JSONArray()
                .put(new JSONObject().put("role","user").put("content",priorQuestion))
                .put(new JSONObject().put("role","assistant").put("content",priorAnswer));
        assertTrue(prefs.edit().clear().putString("history",seed.toString())
                .putString("nativeChatThreads",new org.json.JSONArray().put(seed).toString()).commit());
        SSLSocketFactory pinned=fixture(),previous=HttpsURLConnection.getDefaultSSLSocketFactory();
        JSONObject baseline=stats(pinned);
        try {
            HttpsURLConnection.setDefaultSSLSocketFactory(pinned);
            try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class);
                NativeLocalCodingWorkspaceTest.Visit visit=new NativeLocalCodingWorkspaceTest.Visit()){
                awaitProfile(scenario,"OpenAI-compatible");
                until(scenario,a->a.history.toString().contains(priorQuestion));
                form(scenario,BASE,KEY,null,true);
                android.app.Activity local=visit.open(scenario);
                NativeLocalCodingWorkspaceTest.createProject(local,project);
                NativeLocalCodingWorkspaceTest.createFile(local,"source.txt");
                NativeLocalCodingWorkspaceTest.apply(local,source);
                NativeLocalCodingWorkspaceTest.ui(local,a->{
                    NativeLocalCodingWorkspaceTest.editor(a).setSelection(0,source.length());return null;
                });
                NativeLocalCodingWorkspaceTest.press(local,"Stage selected text in chat");
                NativeLocalCodingWorkspaceTest.dialogButton("Stage selection");
                until(scenario,a->{
                    EditText e=a.getWindow().getDecorView().findViewWithTag(NativeChatScreen.TAG_COMPOSER);
                    return e!=null&&source.contentEquals(e.getText())&&a.hasWindowFocus();
                });
                assertEquals(baseline.getInt("workspaceCalls"),stats(pinned).getInt("workspaceCalls"));
                scenario.onActivity(a->{
                    View send=a.getWindow().getDecorView().findViewWithTag(NativeChatScreen.TAG_SEND);
                    assertNotNull(send);assertTrue(send.isEnabled()&&send.performClick());
                });
                onView(withText("Send selected workspace source?")).inRoot(isDialog()).check(matches(isDisplayed()));
                onView(withText(org.hamcrest.Matchers.containsString(BASE+"/chat/completions"))).inRoot(isDialog()).check(matches(isDisplayed()));
                assertEquals(baseline.getInt("workspaceCalls"),stats(pinned).getInt("workspaceCalls"));
                NativeLocalCodingWorkspaceTest.dialogButton("Cancel");
                assertFalse(activity(scenario,a->a.busy));
                assertEquals(baseline.getInt("workspaceCalls"),stats(pinned).getInt("workspaceCalls"));
                assertEquals(source,activity(scenario,a->{
                    EditText e=a.getWindow().getDecorView().findViewWithTag(NativeChatScreen.TAG_COMPOSER);
                    return e.getText().toString();
                }));
                scenario.onActivity(a->assertTrue(a.getWindow().getDecorView().findViewWithTag(NativeChatScreen.TAG_SEND).performClick()));
                NativeLocalCodingWorkspaceTest.dialogButton("Send");
                until(scenario,a->!a.busy&&"completed".equals(a.phase));
                assertEquals(baseline.getInt("workspaceCalls")+1,stats(pinned).getInt("workspaceCalls"));
                scenario.onActivity(a->{
                    assertEquals(reply,a.history.optJSONObject(a.history.length()-1).optString("content"));
                    assertTrue(a.history.optJSONObject(a.history.length()-1).optBoolean("workspaceLocalOnly"));
                    assertEquals(source,a.history.optJSONObject(a.history.length()-2).optString("content"));
                    assertTrue(a.history.optJSONObject(a.history.length()-2).optBoolean("workspaceLocalOnly"));
                    for(String key:new String[]{"history","nativeChatThreads"}){
                        String saved=a.prefs.getString(key,"");
                        assertTrue(saved.contains(priorQuestion));
                        assertFalse(saved.contains("value"));
                    }
                });
                seedClipboard(scenario);
                scenario.onActivity(a->{
                    Button copy=replyCopyFor(a.getWindow().getDecorView(),reply);
                    assertNotNull("Copy belongs to exact source reply",copy);
                    copy.requestRectangleOnScreen(new android.graphics.Rect(0,0,copy.getWidth(),copy.getHeight()),true);
                    android.graphics.Rect bounds=new android.graphics.Rect();
                    assertTrue("Completed source reply Copy is actually visible",
                        copy.isShown()&&copy.getGlobalVisibleRect(bounds)&&!bounds.isEmpty());
                    assertTrue(copy.performClick());
                    assertClipboardText(clipboard(a).getPrimaryClip(),reply);
                });
                android.app.Activity reopened=visit.open(scenario);
                NativeLocalCodingWorkspaceTest.press(reopened,"Projects");
                onView(withText(project)).inRoot(isDialog()).perform(click());
                NativeLocalCodingWorkspaceTest.press(reopened,"source.txt");
                NativeLocalCodingWorkspaceTest.press(reopened,"Paste replacement");
                NativeLocalCodingWorkspaceTest.dialogButton("Stage draft");
                assertEquals(reply,NativeLocalCodingWorkspaceTest.draft(reopened));
                assertEquals(source,NativeLocalCodingWorkspaceTest.saved(project,"source.txt"));
                NativeLocalCodingWorkspaceTest.press(reopened,"Review & apply");
                NativeLocalCodingWorkspaceTest.dialogButton("Reject");
                assertEquals(source,NativeLocalCodingWorkspaceTest.saved(project,"source.txt"));
                NativeLocalCodingWorkspaceTest.press(reopened,"Review & apply");
                NativeLocalCodingWorkspaceTest.dialogButton("Apply");
                assertEquals(reply,NativeLocalCodingWorkspaceTest.saved(project,"source.txt"));
                NativeLocalCodingWorkspaceTest.press(reopened,"Close");
                until(scenario,MainActivity::hasWindowFocus);
                nativeSend(scenario,followup,true);
                JSONObject after=stats(pinned);
                assertEquals("Source must not be retried or forwarded",baseline.getInt("workspaceCalls")+1,after.getInt("workspaceCalls"));
                assertEquals(baseline.getInt("workspaceFollowups")+1,after.getInt("workspaceFollowups"));
                assertEquals("Only the two expected synthetic requests",baseline.getInt("unexpected"),after.getInt("unexpected"));
                scenario.onActivity(a->{
                    for(String key:new String[]{"history","nativeChatThreads"}){
                        String saved=a.prefs.getString(key,"");
                        assertFalse(saved.contains("value"));
                        assertTrue(saved.contains(priorQuestion)&&saved.contains(followup));
                    }
                    clipboard(a).setPrimaryClip(ClipData.newPlainText("CI",COPY_SENTINEL));
                });
            }
        } finally {
            HttpsURLConnection.setDefaultSSLSocketFactory(previous);
            NativeLocalCodingWorkspaceTest.deleteOwnFixture(project);
            prefs.edit().clear().commit();
        }
    }
}
