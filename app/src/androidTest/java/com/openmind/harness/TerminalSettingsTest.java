package com.openmind.harness;

import android.content.pm.PackageManager;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.UiDevice;
import androidx.test.uiautomator.UiObject2;
import androidx.test.uiautomator.Until;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Clean-emulator path: real Settings flow, explicit cancel, missing package, return to workspace. */
@RunWith(AndroidJUnit4.class)
public final class TerminalSettingsTest {
    private static UiObject2 button(UiDevice device, String text) {
        UiObject2 match = device.wait(Until.findObject(By.text(text)), 6000);
        if (match == null) match = device.wait(Until.findObject(By.text(text.toUpperCase(java.util.Locale.ROOT))), 2000);
        assertNotNull("Missing control: " + text, match);
        return match;
    }
    @Test public void termuxOperatorCancelAndAbsentPackage() {
        android.content.Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        try {
            context.getPackageManager().getApplicationInfo("com.termux", 0);
            fail("Use the clean phone/tablet lane with no Termux installed for this absence test.");
        } catch (PackageManager.NameNotFoundException expected) { }
        UiDevice device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation());
        try (ActivityScenario<MainActivity> scene = ActivityScenario.launch(MainActivity.class)) {
            for (String choice : new String[]{"Cancel", "Open"}) {
                assertTrue("Native workspace is ready", device.wait(Until.hasObject(By.desc("New chat")), 8000));
                if (device.hasObject(By.desc("Navigation menu"))) {
                    device.findObject(By.desc("Navigation menu")).click();
                }
                button(device, "Settings").click();
                button(device, "Open Termux").click();
                assertTrue(device.wait(Until.hasObject(By.text("Open Termux?")), 4000));
                button(device, choice).click();
                if ("Cancel".equals(choice)) {
                    assertTrue(device.wait(Until.gone(By.text("Open Termux?")), 4000));
                    assertFalse(device.hasObject(By.text("Termux unavailable")));
                }
            }
            assertTrue(device.wait(Until.hasObject(By.text("Termux unavailable")), 4000));
            button(device, "OK").click();
            assertTrue(device.wait(Until.gone(By.text("Termux unavailable")), 4000));
            assertEquals(context.getPackageName(), device.getCurrentPackageName());
        }
    }
}
