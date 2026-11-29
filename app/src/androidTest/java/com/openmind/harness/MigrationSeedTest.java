package com.openmind.harness;

import android.content.Context;
import android.content.Intent;
import android.widget.EditText;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.UiDevice;
import androidx.test.uiautomator.UiObject2;
import androidx.test.uiautomator.Until;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Seeds v0.1.0-alpha.1-format data by driving the OLD app's own UI
 * (UiAutomator), so the data is written by the old app's code in the app
 * process — SharedPreferences "omh" + Keystore alias "omh-key" exactly
 * as a real user would create them. Used by the CI migration flow: the
 * workflow installs the old v0.1.0-alpha.1 APK, runs ONLY this test
 * against it, then installs the new build over it (data preserved) and
 * the suite's migrationFromV010Alpha1 verifies the seeded credentials +
 * history survived the upgrade.
 *
 * This test deliberately does NOT touch the Keystore or SharedPreferences
 * directly: a test APK runs in its own process (com.openmind.harness.test)
 * with its own Keystore, so any key it generated would be invisible to
 * the app — and, worse, the direct-Keystore version of this test hung
 * indefinitely (no output for ~6h on both devices, runs 46176750302 and
 * 46202252060). Driving the old app's UI keeps all storage in the app
 * process, where it belongs.
 *
 * The seeded values are distinctive ("migration-model",
 * "migration seed message") so the verification test can tell seeded
 * data apart from anything the new build wrote itself. The assistant
 * reply is the mock server's genuine OpenAI reply ("mock openai reply"),
 * produced by sending the seed message through the old app. This test
 * is EXCLUDED from the normal suite run (workflow passes notClass) so
 * it cannot re-seed data after the upgrade and mask a real failure.
 */
@RunWith(AndroidJUnit4.class)
public class MigrationSeedTest {

    static final String MOCK_URL = "http://localhost:18080";
    static final String MOCK_KEY = "omh-test-mock-key";
    static final String SEED_MODEL = "migration-model";
    static final String SEED_USER_TEXT = "migration seed message";
    // The assistant reply comes from the mock server (see
    // tests/mock-provider-server.py), not from a seed string.
    static final String SEED_ASSISTANT_TEXT = "mock openai reply";

    @Test
    public void seedOldAppData() {
        UiDevice device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation());
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        // Launch the old app.
        Intent launch = ctx.getPackageManager().getLaunchIntentForPackage("com.openmind.harness");
        assertNotNull("No launch intent for old app", launch);
        launch.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK);
        ctx.startActivity(launch);
        // Let the UI settle before querying the accessibility hierarchy:
        // on the loaded TCG emulator the hierarchy can lag the displayed
        // activity, and a lookup issued too early returns null even
        // though the dashboard is on screen. Then allow a full minute
        // for the Settings button to appear.
        device.waitForIdle(15000);
        UiObject2 settings = device.wait(Until.findObject(By.text("Settings")), 60000);
        assertNotNull("Old app dashboard did not appear (no Settings button)", settings);
        settings.click();
        // Wait for the provider settings dialog.
        UiObject2 dialogTitle = device.wait(Until.findObject(By.text("Provider settings")), 15000);
        assertNotNull("Provider settings dialog did not open", dialogTitle);
        // The dialog's Save button anchors the dialog fields: the three
        // EditTexts above it are URL, Model, API key (top to bottom).
        // The composer EditText sits below the dialog, so it is excluded.
        UiObject2 save = device.wait(Until.findObject(By.text("Save")), 15000);
        assertNotNull("Save button not found in dialog", save);
        int saveTop = save.getVisibleBounds().top;
        List<UiObject2> all = device.findObjects(By.clazz(EditText.class));
        List<UiObject2> fields = new ArrayList<>();
        for (UiObject2 f : all) {
            if (f.getVisibleBounds().centerY() < saveTop) fields.add(f);
        }
        fields.sort(Comparator.comparingInt(f -> f.getVisibleBounds().centerY()));
        assertEquals("Expected 3 provider fields in dialog", 3, fields.size());
        fields.get(0).setText(MOCK_URL);
        fields.get(1).setText(SEED_MODEL);
        fields.get(2).setText(MOCK_KEY);
        save.click();
        // Dialog should dismiss.
        assertTrue("Settings dialog did not dismiss after Save",
                device.wait(Until.gone(By.text("Provider settings")), 15000));
        // Send the seed message through the old app; the mock server
        // replies and the app stores both messages in history.
        UiObject2 composer = device.wait(Until.findObject(By.clazz(EditText.class)), 15000);
        assertNotNull("Composer not found", composer);
        composer.setText(SEED_USER_TEXT);
        UiObject2 send = device.wait(Until.findObject(By.text("Send")), 15000);
        assertNotNull("Send button not found", send);
        send.click();
        // Wait for the mock assistant reply to appear in the message list.
        UiObject2 reply = device.wait(Until.findObject(By.textContains(SEED_ASSISTANT_TEXT)), 60000);
        assertNotNull("Mock assistant reply did not appear after sending seed message", reply);
    }
}
