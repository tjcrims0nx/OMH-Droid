package com.openmind.harness;

import android.util.Base64;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import javax.net.ssl.SSLContext;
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
