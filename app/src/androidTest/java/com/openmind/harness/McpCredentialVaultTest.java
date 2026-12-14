package com.openmind.harness;

import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.UUID;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class McpCredentialVaultTest {
    @Test public void persistsOnlyCiphertextAndIsExactlyEndpointBound() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String alias = "omh-mcp-vault-test-" + UUID.randomUUID();
        File encrypted = new File(context.getNoBackupFilesDir(), alias + ".bin");
        URI endpoint = URI.create("https://bridge.example.org:8443/mcp");
        McpCredentialVault vault = new McpCredentialVault(context, alias);
        try {
            assertNull(vault.load(endpoint));
            vault.save(endpoint, "synthetic-credential-before-rotation");
            assertTrue(encrypted.isFile());
            assertFalse(new String(Files.readAllBytes(encrypted.toPath()), StandardCharsets.ISO_8859_1)
                    .contains("synthetic-credential-before-rotation"));
            McpCredentialVault reopened = new McpCredentialVault(context, alias);
            assertEquals("synthetic-credential-before-rotation", reopened.load(endpoint));
            assertNull(reopened.load(URI.create("https://other.example.org:8443/mcp")));
            assertNull(reopened.load(URI.create("https://bridge.example.org:8444/mcp")));
            assertNull(reopened.load(URI.create("https://bridge.example.org:8443/other")));
            assertThrows(IllegalArgumentException.class,
                    () -> reopened.save(URI.create("https://127.0.0.1:8443/mcp"), "synthetic-local"));
            reopened.save(endpoint, "synthetic-rotated-credential");
            assertEquals("synthetic-rotated-credential", vault.load(endpoint));
            reopened.forget();
            assertFalse(encrypted.exists());
            assertNull(new McpCredentialVault(context, alias).load(endpoint));
        } finally {
            vault.forget();
        }
    }
}
