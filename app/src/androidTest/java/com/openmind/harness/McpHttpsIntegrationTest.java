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
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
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

    private void checkDiscovery(String mode, String expected) throws Exception {
        URL endpoint = new URL("https://127.0.0.1:18443/" + mode);
        JSONArray tools = new McpDiscoveryClient(endpoint, fixtureTrust()).discover();
        assertEquals(1, tools.length());
        assertEquals(expected, tools.getJSONObject(0).getString("name"));
    }
}
