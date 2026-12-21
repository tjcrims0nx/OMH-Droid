package com.openmind.harness;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.app.Instrumentation;
import androidx.test.uiautomator.BySelector;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.UiDevice;
import androidx.test.uiautomator.UiObject2;
import androidx.test.uiautomator.Until;
import java.security.SecureRandom;
import java.util.regex.Pattern;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Only on a disposable emulator with a separately installed, verified F-Droid APK. */
@RunWith(AndroidJUnit4.class)
public class InstalledTermuxTest {
    private static final String TERMUX = "com.termux";
    private static UiObject2 control(UiDevice d, String name) {
        UiObject2 item = d.wait(Until.findObject(By.text(Pattern.compile(Pattern.quote(name), Pattern.CASE_INSENSITIVE))), 8000);
        assertNotNull("Missing control: " + name, item); return item;
    }
    @Test public void userOpensSignedTermuxAndUsesInteractiveShell() {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        UiDevice d = UiDevice.getInstance(instrumentation);
        try (ActivityScenario<MainActivity> scene = ActivityScenario.launch(MainActivity.class)) {
            assertTrue("Native workspace is ready", d.wait(Until.hasObject(By.desc("New chat")), 8000));
            if (d.hasObject(By.desc("Navigation menu"))) {
                d.findObject(By.desc("Navigation menu")).click();
            }
            control(d,"Settings").click();
            control(d,"Open Termux").click();
            assertTrue(d.wait(Until.hasObject(By.text("Open Termux?")), 6000));
            control(d,"Open").click();
            // Dismiss only the stock old-target informational dialog. Never grant
            // storage, location, external command or other app permissions.
            if (d.wait(Until.hasObject(By.pkg("android").textContains("older version of Android")), 3000)) {
                UiObject2 ok=d.findObject(By.res("android","button1")); assertNotNull(ok); ok.click();
            }
            UiObject2 deny=d.wait(Until.findObject(By.res("com.android.permissioncontroller","permission_deny_button")), 2000);
            if (deny!=null) deny.click();
            assertTrue("Real Termux activity did not open",d.wait(Until.hasObject(By.pkg(TERMUX)),20000));

            // The real Termux TerminalView publishes the current transcript to
            // its accessibility description. A fresh shell prompt proves bootstrap.
            Pattern prompt=Pattern.compile("(?s).*[$#]\\s*$");
            BySelector ready=By.res(TERMUX,"terminal_view").desc(prompt);
            UiObject2 tty=d.wait(Until.findObject(ready),120000);
            assertNotNull("No ready, accessibility-visible shell prompt",tty); tty.click();
            int a=101+new SecureRandom().nextInt(90), b=251+new SecureRandom().nextInt(90);
            String input="echo OMH-$(( "+a+" + "+b+" ))";
            String expected="OMH-"+(a+b);
            assertFalse(input.contains(expected));
            KeyEvent[] keys=KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(input.toCharArray());
            assertNotNull("Test keyboard cannot encode the fixed arithmetic expression",keys);
            assertEquals(TERMUX, d.getCurrentPackageName());
            for (int index = 0; index < keys.length; index++) {
                KeyEvent key = keys[index];
                // KeyCharacterMap timestamps the batch at once; later synchronous arrivals can expire.
                // Mirror Android Instrumentation.sendStringSync's refresh before each real key event.
                KeyEvent fresh = KeyEvent.changeTimeRepeat(key, SystemClock.uptimeMillis(), key.getRepeatCount());
                assertTrue("Operator keyboard event " + (index + 1) + "/" + keys.length
                    + " rejected: " + KeyEvent.keyCodeToString(fresh.getKeyCode()),
                    instrumentation.getUiAutomation().injectInputEvent(fresh, true));
            }
            assertTrue(d.pressEnter());
            BySelector answer=By.res(TERMUX,"terminal_view").descContains(expected);
            assertTrue("The real shell did not produce the independent answer", d.wait(Until.hasObject(answer),20000));
            // Return to the existing task, equivalent to selecting its launcher icon.
            Context ctx=instrumentation.getTargetContext();
            ctx.startActivity(Intent.makeMainActivity(new ComponentName(ctx,MainActivity.class))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            assertTrue(d.wait(Until.hasObject(By.pkg(ctx.getPackageName())),8000));
            assertEquals(ctx.getPackageName(),d.getCurrentPackageName());
        }
    }
}
