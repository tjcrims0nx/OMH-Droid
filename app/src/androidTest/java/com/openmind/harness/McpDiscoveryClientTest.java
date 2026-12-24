package com.openmind.harness;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.net.URL;
import static org.junit.Assert.fail;

@RunWith(AndroidJUnit4.class)
public class McpDiscoveryClientTest {
    @Test public void acceptsExplicitHttpsEndpoint() throws Exception {
        new McpDiscoveryClient(new URL("https://example.org/mcp"));
    }

    @Test public void rejectsCleartext() throws Exception {
        rejects("http://example.org/mcp");
    }

    @Test public void rejectsEmbeddedCredentials() throws Exception {
        rejects("https://user:password@example.org/mcp");
    }

    @Test public void rejectsFragments() throws Exception {
        rejects("https://example.org/mcp#fragment");
    }

    @Test public void rejectsMissingHost() throws Exception {
        rejects("https:/mcp");
    }

    private void rejects(String endpoint) throws Exception {
        try {
            new McpDiscoveryClient(new URL(endpoint));
            fail("Unsafe endpoint accepted");
        } catch (IllegalArgumentException expected) {
            // Rejected before opening a connection.
        }
    }
}
