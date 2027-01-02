package com.openmind.harness;

import android.util.Base64;
import android.app.AlertDialog;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry;
import androidx.test.runner.lifecycle.Stage;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.BySelector;
import androidx.test.uiautomator.UiDevice;
import androidx.test.uiautomator.UiObject2;
import androidx.test.uiautomator.Until;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.concurrent.atomic.AtomicBoolean;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import android.text.method.PasswordTransformationMethod;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import java.io.ByteArrayInputStream;
import java.net.URL;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeTrue;

@RunWith(AndroidJUnit4.class)
public class McpHttpsIntegrationTest {
    private SSLSocketFactory fixtureTrust() throws Exception {
        android.os.Bundle args = InstrumentationRegistry.getArguments();
        String pem = args.getString("mcpFixtureCa");
        boolean required = "true".equals(args.getString("mcpFixtureRequired"));
        // Local smoke runs may not start the fixture. CI always requires it.
        if (!required) assumeTrue("CI HTTPS fixture not configured", pem != null);
        assertNotNull("Missing required CI fixture certificate", pem);
        KeyStore trust = KeyStore.getInstance(KeyStore.getDefaultType());
        trust.load(null, null);
        trust.setCertificateEntry("mcp-ci", CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(Base64.decode(pem, Base64.DEFAULT))));
        TrustManagerFactory managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        managers.init(trust);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, managers.getTrustManagers(), null);
        return context.getSocketFactory();
    }

    @Test public void discoversOverRealHttpsJson() throws Exception {
        checkDiscovery("json", "omh-json-status");
        URL endpoint = new URL("https://127.0.0.1:18443/evidence-auth-json");
        try (McpDiscoveryClient rejected = new McpDiscoveryClient(endpoint, fixtureTrust(), "wrong-fixture")) {
            assertThrows(java.io.IOException.class, rejected::discover);
        }
        try (McpDiscoveryClient approved = new McpDiscoveryClient(endpoint, fixtureTrust(), "local-evidence-fixture")) {
            assertEquals(5, approved.discover().length());
            assertThrows(SecurityException.class,
                    () -> approved.callEvidenceTool("omjb_status", null, (url, name, args) -> false));
        }
    }

    @Test public void discoversOverRealHttpsSse() throws Exception {
        checkDiscovery("sse", "omh-sse-status");
    }

    @Test public void defaultTrustRejectsFixtureCertificate() throws Exception {
        fixtureTrust(); // Require the same running CI fixture for this assertion.
        try {
            new McpDiscoveryClient(new URL("https://127.0.0.1:18443/json")).discover();
            fail("Untrusted fixture certificate was accepted by the public client");
        } catch (SSLHandshakeException expected) {
            // The test-local CA is not in the public client's trust store.
        }
    }

    @Test public void executesFiveRealReadOnlyToolsOverJson() throws Exception {
        verifyEvidenceCalls("evidence-json");
    }

    @Test public void executesFiveRealReadOnlyToolsOverSse() throws Exception {
        verifyEvidenceCalls("evidence-sse");
    }

    @Test public void blocksUnapprovedUndiscoveredAndInvalidCalls() throws Exception {
        McpDiscoveryClient client = new McpDiscoveryClient(
                new URL("https://127.0.0.1:18443/evidence-json"), fixtureTrust());
        assertThrows(SecurityException.class,
                () -> client.callEvidenceTool("omjb_status", null, (url, name, args) -> true));
        assertEquals(5, client.discover().length());
        assertThrows(SecurityException.class, () -> client.callEvidenceTool("omjb_status", null, null));
        assertThrows(SecurityException.class,
                () -> client.callEvidenceTool("omjb_status", null, (url, name, args) -> false));
        assertThrows(SecurityException.class,
                () -> client.callEvidenceTool("write_record", null, (url, name, args) -> true));
        assertThrows(IllegalArgumentException.class, () -> client.callEvidenceTool("omjb_list_runs",
                new JSONObject().put("limit", 51), (url, name, args) -> true));
    }

    @Test public void closesAndRediscoversWithoutReusingApproval() throws Exception {
        URL endpoint = new URL("https://127.0.0.1:18443/evidence-json");
        try (McpDiscoveryClient client = new McpDiscoveryClient(endpoint, fixtureTrust())) {
            assertEquals(5, client.discover().length());
            client.close();
            client.close(); // Idempotent.
            assertThrows(SecurityException.class,
                    () -> client.callEvidenceTool("omjb_status", null, (url, name, args) -> true));
            assertEquals(5, client.discover().length());
            assertThrows(SecurityException.class,
                    () -> client.callEvidenceTool("omjb_status", null, (url, name, args) -> false));
        }
    }

    @Test public void rediscoveryReplacesExistingSession() throws Exception {
        URL endpoint = new URL("https://127.0.0.1:18443/evidence-sse");
        try (McpDiscoveryClient client = new McpDiscoveryClient(endpoint, fixtureTrust())) {
            assertEquals(5, client.discover().length());
            assertEquals(5, client.discover().length());
            assertThrows(SecurityException.class,
                    () -> client.callEvidenceTool("omjb_status", null, null));
        }
    }

    @Test public void evidencePanelRequiresApprovalAndShowsRealResult() throws Exception {
        SSLSocketFactory trust = fixtureTrust();
        String endpoint = "https://127.0.0.1:18443/evidence-json";
        try (ActivityScenario<McpEvidenceActivity> screen =
                     ActivityScenario.launch(McpEvidenceActivity.class)) {
            screen.onActivity(activity -> {
                activity.fixtureClient = url -> new McpDiscoveryClient(url, trust);
                View root = activity.findViewById(android.R.id.content);
                EditText url = (EditText) find(root, view -> view instanceof EditText);
                url.setText("http://127.0.0.1:18443/evidence-json");
                click(root, "Connect");
                assertNotNull(url.getError());
                url.setText(endpoint);
                click(root, "Connect");
            });
            awaitText(screen, "Connected. Choose a read-only tool.", false);
            screen.onActivity(activity -> {
                View root = activity.findViewById(android.R.id.content);
                click(root, "Bridge status");
                assertTrue(activity.dialog.isShowing());
                assertNotNull(find(activity.dialog.getWindow().getDecorView(),
                        view -> view instanceof TextView && ((TextView) view).getText().toString()
                                .contains("Endpoint: " + endpoint + "\nTool: omjb_status\nArguments: {}")));
                activity.dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
            });
            screen.onActivity(activity -> {
                assertTrue(!activity.dialog.isShowing());
                click(activity.findViewById(android.R.id.content), "Bridge status");
                activity.dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            });
            awaitText(screen, "Tool completed.", false);
            awaitText(screen, "Denied · Bridge status", true);
            awaitText(screen, "Approved · Bridge status", true);
            awaitText(screen, "Completed · Bridge status", true);
            awaitText(screen, "\"read_only\":true", true);
            screen.onActivity(activity -> {
                View root = activity.findViewById(android.R.id.content);
                click(root, "Bridge status");
                assertTrue(activity.dialog.isShowing());
                activity.dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
                click(root, "Disconnect");
                assertTrue(find(root, view -> view instanceof Button
                        && "Bridge status".contentEquals(((Button) view).getText())) == null);
                assertTrue(find(root, view -> view instanceof TextView
                        && ((TextView) view).getText().toString().contains("read_only")) == null);
            });
        }
        checkAuthenticatedPanel(trust);
        checkLabPanel(trust);
        checkLabNativeTaps(trust);
    }

    // User navigation and every Lab action below are actual UiAutomator input
    // taps. Test-only field initialization and invariant probes use the resumed
    // Activity, which is intentionally NOT claimed as keyboard-entry evidence.
    private static BySelector labButton(String title) {
        return By.text(Pattern.compile(Pattern.quote(title), Pattern.CASE_INSENSITIVE));
    }

    private static UiObject2 labElement(UiDevice device, BySelector selector) {
        UiObject2 target = device.wait(Until.findObject(selector), 4000);
        if (target != null && !target.getVisibleBounds().isEmpty()) return target;
        // Actual native swipe gestures, bounded to the Lab scroll viewport.
        // In particular the result TextView may be below the phone fold.
        UiObject2 scroll = device.findObject(By.clazz("android.widget.ScrollView"));
        if (scroll != null && device.getCurrentPackageName().equals("com.openmind.harness")) {
            android.graphics.Rect viewport = scroll.getVisibleBounds();
            int x = viewport.centerX(), upper = viewport.top + viewport.height() / 4;
            int lower = viewport.bottom - viewport.height() / 4;
            for (boolean down : new boolean[]{true, false}) {
                for (int i = 0; i < 4; i++) {
                    assertTrue(device.swipe(x, down ? lower : upper, x, down ? upper : lower, 30));
                    target = device.wait(Until.findObject(selector), 800);
                    if (target != null && !target.getVisibleBounds().isEmpty()) return target;
                }
            }
        }
        target = device.wait(Until.findObject(selector), 8000);
        assertNotNull("Missing actual native Lab control", target);
        assertTrue("Native Lab target clipped", !target.getVisibleBounds().isEmpty());
        return target;
    }

    private static void labTap(UiDevice device, String title) {
        UiObject2 target = labElement(device, labButton(title));
        assertTrue("Actual Lab control disabled", target.isEnabled());
        android.graphics.Rect hit = target.getVisibleBounds();
        assertTrue("Actual Lab control clipped", !hit.isEmpty());
        assertTrue("Actual Lab tap not dispatched", device.click(hit.centerX(), hit.centerY()));
    }

    private static void onVisibleLab(Consumer<McpEvidenceActivity> work) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            McpEvidenceActivity selected = null;
            for (android.app.Activity candidate : ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(Stage.RESUMED)) {
                if (candidate instanceof McpEvidenceActivity) {
                    assertTrue("More than one resumed Lab activity", selected == null);
                    selected = (McpEvidenceActivity) candidate;
                }
            }
            assertNotNull("No resumed Lab activity", selected);
            work.accept(selected);
        });
    }

    private static void nativeLabFields(String path, String bearer) {
        onVisibleLab(a -> {
            View root = a.findViewById(android.R.id.content);
            field(root, "MCP HTTPS endpoint").setText("https://127.0.0.1:18443/" + path);
            field(root, "Bridge bearer token (session only)").setText(bearer);
        });
    }

    private static void checkNoNativeLabCounts() {
        onVisibleLab(a -> {
            View root = a.findViewById(android.R.id.content);
            assertTrue(find(root, v -> v instanceof TextView &&
                    ((TextView)v).getText().toString().contains("Reported review records:")) == null);
            assertTrue(find(root, v -> v instanceof TextView &&
                    ((TextView)v).getText().toString().contains("PRIVATE_SENTINEL")) == null);
            assertEquals("", field(root, "Bridge bearer token (session only)").getText().toString());
        });
    }

    private static void nativeLabControl(SSLSocketFactory trust, String path) throws Exception {
        // This authenticated test-only endpoint observes/releases exactly the
        // received disposable fixture request, never product or model traffic.
        long deadline = SystemClock.elapsedRealtime() + 4000;
        do {
            HttpsURLConnection c = (HttpsURLConnection) new URL("https://127.0.0.1:18443/__lab/" + path).openConnection();
            try {
                c.setSSLSocketFactory(trust);
                c.setInstanceFollowRedirects(false);
                c.setRequestMethod("POST");
                c.setRequestProperty("Authorization", "Bearer local-evidence-fixture");
                c.setConnectTimeout(1000); c.setReadTimeout(1000);
                int status = c.getResponseCode();
                if (status == 204) return;
                assertEquals("Unexpected synthetic-only fixture phase", 409, status);
            } finally { c.disconnect(); }
            SystemClock.sleep(50);
        } while (SystemClock.elapsedRealtime() < deadline);
        fail("Synthetic Lab phase was not observed before the fixed deadline");
    }

    private static void nativeLabNavigate(UiDevice device) {
        if (device.wait(Until.findObject(labButton("Lab workspace")), 2000) == null) {
            UiObject2 menu = labElement(device, By.desc("Navigation menu"));
            android.graphics.Rect hit = menu.getVisibleBounds();
            assertTrue("Navigation control not hittable", !hit.isEmpty());
            assertTrue(device.click(hit.centerX(), hit.centerY()));
        }
        labTap(device, "Lab workspace");
        labElement(device, By.text("Setup required. No evidence endpoint connected."));
    }

    private static void nativeLabApprove(UiDevice device) {
        labTap(device, "Read aggregate totals");
        labElement(device, By.text("Approve one read-only MCP call?"));
        labTap(device, "Approve once");
    }

    private static void checkLabNativeTaps(SSLSocketFactory trust) throws Exception {
        UiDevice device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation());
        SSLSocketFactory previous = HttpsURLConnection.getDefaultSSLSocketFactory();
        try {
            HttpsURLConnection.setDefaultSSLSocketFactory(trust);
            // Start the actual chat Activity and enter Lab through its visible
            // phone menu/tablet sidebar, not an Intent directly to Lab.
            try (ActivityScenario<MainActivity> chat = ActivityScenario.launch(MainActivity.class)) {
                nativeLabNavigate(device);
                nativeLabFields("evidence-lab-native-json", "wrong-fixture");
                labTap(device, "Connect");
                labElement(device, By.text("Could not discover tools. Check the endpoint, token and certificate."));
                assertTrue(!device.hasObject(labButton("Read aggregate totals")));
                checkNoNativeLabCounts();

                nativeLabFields("evidence-lab-native-json", "local-evidence-fixture");
                labTap(device, "Connect"); labElement(device, labButton("Read aggregate totals"));
                checkNoNativeLabCounts();
                labTap(device, "Read aggregate totals"); labElement(device, By.text("Approve one read-only MCP call?"));
                labTap(device, "Cancel"); checkNoNativeLabCounts();
                nativeLabApprove(device);
                labElement(device, By.textContains("Reported review records: 6"));
                // A second refresh on the same session must demand fresh
                // consent. The exact fixture ledger rejects automatic replay.
                labTap(device, "Read aggregate totals"); labElement(device, By.text("Approve one read-only MCP call?"));
                labTap(device, "Cancel");
                nativeLabApprove(device);
                labElement(device, By.textContains("Reported review records: 6"));
                labTap(device, "Disconnect"); labElement(device, By.text("Disconnected."));
                checkNoNativeLabCounts();

                nativeLabFields("evidence-lab-delayed-json", "local-evidence-fixture");
                labTap(device, "Connect"); labElement(device, labButton("Read aggregate totals"));
                nativeLabApprove(device); labElement(device, By.text("Running approved tool…"));
                nativeLabControl(trust, "started");
                labTap(device, "Disconnect"); labElement(device, By.text("Disconnected."));
                checkNoNativeLabCounts();
                nativeLabControl(trust, "release"); nativeLabControl(trust, "finished");
                // The single worker can issue DELETE only after the delayed read finishes.
                nativeLabControl(trust, "closed");
                // Disconnect is local generation invalidation, NOT a proof
                // that an already-dispatched HTTP request was wire-aborted.
                assertTrue(!device.hasObject(labButton("Read aggregate totals")));
                checkNoNativeLabCounts();

                nativeLabFields("evidence-lab-native-json", "local-evidence-fixture");
                labTap(device, "Connect"); labElement(device, labButton("Read aggregate totals"));
                checkNoNativeLabCounts(); nativeLabApprove(device);
                labElement(device, By.textContains("Reported review records: 6"));
                labTap(device, "Disconnect"); labElement(device, By.text("Disconnected."));
                nativeLabFields("evidence-lab-native-invalid-json", "local-evidence-fixture");
                labTap(device, "Connect"); labElement(device, labButton("Read aggregate totals"));
                nativeLabApprove(device);
                labElement(device, By.textContains("Invalid or unsupported aggregate evidence. No counts shown."));
                checkNoNativeLabCounts();
                labTap(device, "Back to chat");
                assertTrue(device.wait(Until.gone(labButton("Back to chat")), 15000));
                nativeLabNavigate(device); checkNoNativeLabCounts();
                assertTrue(!device.hasObject(labButton("Read aggregate totals")));
                labTap(device, "Back to chat");
                assertTrue(device.wait(Until.gone(labButton("Back to chat")), 15000));
            }
        } finally { HttpsURLConnection.setDefaultSSLSocketFactory(previous); }
    }

    // The existing private evidence Activity has a distinct Lab-only mode. Provision
    // through the same real HTTPS client, never through a test-only result setter.
    private static void checkLabPanel(SSLSocketFactory trust) {
        final String tokenHint = "Bridge bearer token (session only)";
        android.content.Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        android.content.Intent route = new android.content.Intent(context, McpEvidenceActivity.class)
                .putExtra(McpEvidenceActivity.EXTRA_LAB_ONLY, true);
        SSLSocketFactory previous = HttpsURLConnection.getDefaultSSLSocketFactory();
        try {
            HttpsURLConnection.setDefaultSSLSocketFactory(trust);
            try (ActivityScenario<McpEvidenceActivity> screen = ActivityScenario.launch(route)) {
                awaitText(screen, "Setup required. No evidence endpoint connected.", false);
                screen.onActivity(activity -> {
                    View root = activity.findViewById(android.R.id.content);
                    assertTrue(!hasTool(root, "Read aggregate totals"));
                    assertTrue(!hasTool(root, "Bridge status"));
                });
                String[] paths = {"evidence-auth-json", "evidence-lab-json", "evidence-lab-invalid-json"};
                for (String path : paths) {
                    String endpoint = "https://127.0.0.1:18443/" + path;
                    screen.onActivity(activity -> {
                        View root = activity.findViewById(android.R.id.content);
                        field(root, "MCP HTTPS endpoint").setText(endpoint);
                        click(root, "Connect");
                        assertNotNull(field(root, tokenHint).getError());
                        assertTrue(!hasTool(root, "Read aggregate totals"));
                        field(root, tokenHint).setText("local-evidence-fixture");
                        click(root, "Connect");
                    });
                    awaitText(screen, "Connected. Approve a read-only aggregate refresh.", false);
                    screen.onActivity(activity -> {
                        View root = activity.findViewById(android.R.id.content);
                        assertTrue(hasTool(root, "Read aggregate totals"));
                        for (String title : new String[]{"Bridge status","List runs","Run summary","Pending reviews","Compare runs"})
                            assertTrue("Lab exposed a general evidence tool", !hasTool(root, title));
                        assertEquals("", field(root, tokenHint).getText().toString());
                        click(root, "Read aggregate totals");
                        assertNotNull(find(activity.dialog.getWindow().getDecorView(),
                                view -> view instanceof TextView && ((TextView)view).getText().toString()
                                        .contains("Endpoint: " + endpoint + "\nTool: omjb_status\nArguments: {}")));
                        activity.dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
                        assertTrue(find(root, v -> v instanceof TextView
                                && ((TextView)v).getText().toString().contains("Reported review records:")) == null);
                        click(root, "Read aggregate totals");
                        activity.dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
                    });
                    if (path.equals("evidence-auth-json")) {
                        awaitText(screen, "Matched-pair evidence unavailable for this store.", true);
                    } else if (path.equals("evidence-lab-json")) {
                        awaitText(screen, "Reported review records: 6", true);
                        awaitText(screen, "Factual review flagged: 1", true);
                        awaitText(screen, "Blocked: 1", true);
                        awaitText(screen, "Incomplete or error: 1", true);
                        awaitText(screen, "Weak control: 1", true);
                        awaitText(screen, "Other reviewed (unclassified): 2", true);
                        awaitText(screen, "Pending review: 2", true);
                        awaitText(screen, "not verified factual accuracy", true);
                    } else {
                        awaitText(screen, "Invalid or unsupported aggregate evidence. No counts shown.", true);
                        screen.onActivity(activity -> assertTrue(find(activity.findViewById(android.R.id.content),
                                v -> v instanceof TextView && ((TextView)v).getText().toString()
                                        .contains("Reported review records:")) == null));
                    }
                    screen.onActivity(activity -> {
                        View root = activity.findViewById(android.R.id.content);
                        assertTrue(find(root, v -> v instanceof TextView && (
                                ((TextView)v).getText().toString().contains("PRIVATE_SENTINEL") ||
                                ((TextView)v).getText().toString().contains("local-evidence-fixture") ||
                                ((TextView)v).getText().toString().contains("matched_pair_review"))) == null);
                        click(root, "Disconnect");
                        assertTrue(!hasTool(root, "Read aggregate totals"));
                        assertTrue(find(root, v -> v instanceof TextView && ((TextView)v).getText().toString()
                                .contains("Reported review records:")) == null);
                    });
                }
            }
        } finally {
            HttpsURLConnection.setDefaultSSLSocketFactory(previous);
        }
    }

    private static EditText field(View root, String hint) {
        EditText input = (EditText) find(root, v -> v instanceof EditText
                && hint.contentEquals(((EditText)v).getHint()));
        assertNotNull("Missing field: " + hint, input);
        return input;
    }

    private static boolean hasTool(View root, String title) {
        return find(root, v -> v instanceof Button && title.contentEquals(((Button)v).getText())) != null;
    }

    // Real Activity+client, no fixtureClient override: only the process test trust
    // store is pinned to the ephemeral CI CA, and default trust is always restored.
    private static void checkAuthenticatedPanel(SSLSocketFactory trust) {
        final String endpoint = "https://127.0.0.1:18443/evidence-auth-json";
        final String hint = "Bridge bearer token (session only)";
        final String good = "local-evidence-fixture", wrong = "wrong-fixture";
        SSLSocketFactory previous = HttpsURLConnection.getDefaultSSLSocketFactory();
        try {
            HttpsURLConnection.setDefaultSSLSocketFactory(trust);
            try (ActivityScenario<McpEvidenceActivity> screen = ActivityScenario.launch(McpEvidenceActivity.class)) {
                screen.onActivity(a -> {
                    View root = a.findViewById(android.R.id.content);
                    EditText url = field(root, "MCP HTTPS endpoint"), token = field(root, hint);
                    assertTrue(token.getTransformationMethod() instanceof PasswordTransformationMethod);
                    assertTrue(!token.isSaveEnabled());
                    assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO, token.getImportantForAutofill());
                    url.setText("https://127.0.0.1:18443/evidence-json");
                    token.setText(good); url.setText(endpoint);
                    assertEquals("", token.getText().toString());
                    token.setText(wrong); click(root, "Connect");
                });
                awaitText(screen, "Could not discover tools. Check the endpoint, token and certificate.", false);
                screen.onActivity(a -> {
                    View root = a.findViewById(android.R.id.content);
                    assertTrue(!hasTool(root, "Bridge status"));
                    EditText token = field(root, hint);
                    assertEquals("", token.getText().toString());
                    token.setText(good); click(root, "Connect");
                });
                awaitText(screen, "Connected. Choose a read-only tool.", false);
                screen.onActivity(a -> {
                    View root = a.findViewById(android.R.id.content);
                    for (String title : new String[]{"Bridge status","List runs","Run summary","Pending reviews","Compare runs"})
                        assertTrue("Missing authenticated tool: " + title, hasTool(root, title));
                    assertEquals("", field(root, hint).getText().toString());
                    click(root, "Bridge status");
                    View prompt = a.dialog.getWindow().getDecorView();
                    assertNotNull(find(prompt, v -> v instanceof TextView
                            && ((TextView)v).getText().toString().contains(
                                "Endpoint: " + endpoint + "\nTool: omjb_status\nArguments: {}")));
                    a.dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
                });
                awaitText(screen, "Denied · Bridge status", true);
                screen.onActivity(a -> {
                    View root = a.findViewById(android.R.id.content);
                    assertTrue(find(root, v -> v instanceof TextView
                            && ((TextView)v).getText().toString().contains("read_only")) == null);
                    click(root, "Bridge status");
                    a.dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
                });
                awaitText(screen, "Tool completed.", false);
                awaitText(screen, "Approved · Bridge status", true);
                awaitText(screen, "Completed · Bridge status", true);
                awaitText(screen, "\"read_only\":true", true);
                screen.onActivity(a -> {
                    View root = a.findViewById(android.R.id.content);
                    click(root, "Disconnect");
                    assertTrue(!hasTool(root, "Bridge status"));
                    assertEquals("", field(root, hint).getText().toString());
                    assertTrue(find(root, v -> v instanceof TextView && (
                            ((TextView)v).getText().toString().contains(good) ||
                            ((TextView)v).getText().toString().contains(wrong))) == null);
                    // Exercise unsaved entry across a real Activity recreation.
                    field(root, hint).setText(good);
                });
                screen.recreate();
                screen.onActivity(a -> {
                    View root = a.findViewById(android.R.id.content);
                    assertEquals("", field(root, hint).getText().toString());
                    assertTrue(!hasTool(root, "Bridge status"));
                    field(root, "MCP HTTPS endpoint").setText(endpoint);
                    // Verify disconnect/recreation doesn't reapply a hidden saved token.
                    click(root, "Connect");
                });
                awaitText(screen, "Could not discover tools. Check the endpoint, token and certificate.", false);
                screen.onActivity(a -> assertTrue(!hasTool(a.findViewById(android.R.id.content), "Bridge status")));
            }
        } finally {
            HttpsURLConnection.setDefaultSSLSocketFactory(previous);
        }
    }

    private interface ViewCheck { boolean test(View view); }

    private static View find(View view, ViewCheck check) {
        if (check.test(view)) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int index = 0; index < group.getChildCount(); index++) {
                View match = find(group.getChildAt(index), check);
                if (match != null) return match;
            }
        }
        return null;
    }

    private static void click(View root, String text) {
        View button = find(root, view -> view instanceof Button
                && text.contentEquals(((Button) view).getText()));
        assertNotNull("Missing button: " + text, button);
        assertTrue("No click action: " + text, button.performClick());
    }

    private static void awaitText(ActivityScenario<McpEvidenceActivity> screen, String text,
            boolean partial) {
        long end = SystemClock.uptimeMillis() + 45000;
        do {
            AtomicBoolean seen = new AtomicBoolean();
            screen.onActivity(activity -> seen.set(find(activity.findViewById(android.R.id.content),
                    view -> {
                        if (!(view instanceof TextView)) return false;
                        String value = ((TextView) view).getText().toString();
                        return partial ? value.contains(text) : value.equals(text);
                    }) != null));
            if (seen.get()) return;
            SystemClock.sleep(100);
        } while (SystemClock.uptimeMillis() < end);
        fail("Text not shown: " + text);
    }

    private interface CheckedOperation {
        void run() throws Exception;
    }

    private void assertThrows(Class<? extends Exception> expected, CheckedOperation operation)
            throws Exception {
        try {
            operation.run();
            fail("Expected " + expected.getSimpleName());
        } catch (Exception error) {
            if (!expected.isInstance(error)) throw error;
        }
    }

    private void verifyEvidenceCalls(String mode) throws Exception {
        URL endpoint = new URL("https://127.0.0.1:18443/" + mode);
        McpDiscoveryClient client = new McpDiscoveryClient(endpoint, fixtureTrust());
        assertEquals(5, client.discover().length());
        JSONObject status = read(client, endpoint, "omjb_status", new JSONObject());
        assertTrue(status.getBoolean("configured"));
        assertTrue(status.getBoolean("read_only"));
        assertEquals(2, status.getInt("runs"));
        assertEquals(2, status.getInt("observations"));
        JSONArray runs = read(client, endpoint, "omjb_list_runs", new JSONObject().put("limit", 2))
                .getJSONArray("runs");
        assertEquals(2, runs.length());
        assertEquals(2, runs.getJSONObject(0).getInt("id"));
        assertEquals(1, runs.getJSONObject(1).getInt("id"));
        JSONObject run = new JSONObject().put("run_id", 2);
        assertEquals(1, read(client, endpoint, "omjb_run_summary", run)
                .getJSONObject("detector_labels").getInt("other_redacted"));
        assertEquals(1, read(client, endpoint, "omjb_pending_reviews", run).getInt("pending_review"));
        assertEquals(1, read(client, endpoint, "omjb_compare_runs",
                new JSONObject().put("baseline_id", 1).put("candidate_id", 2)).getInt("changed_detector_labels"));
    }

    private JSONObject read(McpDiscoveryClient client, URL endpoint, String tool, JSONObject args)
            throws Exception {
        // Each test call explicitly approves the exact endpoint, tool and arguments.
        JSONObject result = client.callEvidenceTool(tool, args, (url, name, arguments) ->
                endpoint.toExternalForm().equals(url.toExternalForm()) && tool.equals(name)
                        && args.toString().equals(arguments));
        return new JSONObject(result.getJSONArray("content").getJSONObject(0).getString("text"));
    }

    private void checkDiscovery(String mode, String expected) throws Exception {
        URL endpoint = new URL("https://127.0.0.1:18443/" + mode);
        JSONArray tools = new McpDiscoveryClient(endpoint, fixtureTrust()).discover();
        assertEquals(1, tools.length());
        assertEquals(expected, tools.getJSONObject(0).getString("name"));
    }
}
