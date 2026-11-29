package com.openmind.harness;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.assertTrue;

/**
 * Seeds v0.1.0-alpha.1-format data using the OLD app's own code
 * (white-box). This file lives in the NEW branch only as a resource
 * (tests/seed-old-app/); it is NOT compiled by the new branch. The CI
 * workflow copies it into a worktree of the old v0.1.0-alpha.1 commit
 * (ee44ac3), builds the old test APK there, and runs ONLY this test
 * against the installed old APK. The new build is then installed over
 * it and the suite's aMigrationFromV010Alpha1 verifies the seeded
 * credentials + history survived the upgrade.
 *
 * White-box (not UiAutomator): the old app's Views do not reliably
 * expose their text to the accessibility hierarchy on the TCG emulator
 * (the UiAutomator seed could never find the "Settings" button), and a
 * test APK must not touch the Keystore directly (its own process has
 * its own Keystore). Calling the old MainActivity's own methods via
 * onActivity runs in the APP process, so prefs + Keystore are written
 * exactly as a real user would create them.
 *
 * Values must match the SEED_* constants in the new branch's SmokeTest.
 */
@RunWith(AndroidJUnit4.class)
public class SeedTest {

    static final String MOCK_URL = "http://localhost:18080";
    static final String MOCK_KEY = "omh-test-mock-key";
    static final String SEED_MODEL = "migration-model";
    static final String SEED_USER_TEXT = "migration seed message";
    static final String SEED_ASSISTANT_TEXT = "mock openai reply";

    @Test
    public void seedOldAppData() {
        try (ActivityScenario<MainActivity> scenario =
                     ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(a -> {
                try {
                    boolean ok = a.prefs.edit()
                            .putString("openaiurl", MOCK_URL)
                            .putString("openaimodel", SEED_MODEL)
                            .putString("openaikey", a.encrypt(MOCK_KEY))
                            .putInt("selected", 0)
                            .commit();
                    assertTrue("Failed to commit seed provider data", ok);
                    a.add("user", SEED_USER_TEXT);
                    a.add("assistant", SEED_ASSISTANT_TEXT);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
        }
    }
}
