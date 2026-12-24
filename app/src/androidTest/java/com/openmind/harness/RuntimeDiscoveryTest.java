package com.openmind.harness;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.io.IOException;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class RuntimeDiscoveryTest {
    private static final String MOCK = "http://localhost:18080";
    @Test public void verifiesReadinessAndCapabilities() throws Exception {
        assertEquals("Connected to gateway · readiness and capabilities verified",
                RuntimeDiscovery.check(MOCK, "android-discovery-test-token-only-1234"));
    }
    @Test public void rejectsProviderCredential() throws Exception {
        try {
            RuntimeDiscovery.check(MOCK, "omh-test-mock-key");
            fail("Expected unauthorized discovery error");
        } catch (IOException expected) {
            assertEquals("Discovery token rejected.", expected.getMessage());
        }
    }
}
