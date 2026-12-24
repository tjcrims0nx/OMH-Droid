package com.openmind.harness;

import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.webkit.WebView;
import android.view.View;
import android.view.ViewGroup;
import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class LiveDashboardTest {
    private static WebView findWeb(View view) {
        if (view instanceof WebView) return (WebView)view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup)view;
            for (int i = 0; i < group.getChildCount(); i++) {
                WebView web = findWeb(group.getChildAt(i));
                if (web != null) return web;
            }
        }
        return null;
    }

    private static void until(ActivityScenario<LiveDashboardActivity> scenario, String js) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 60000;
        do {
            ArrayBlockingQueue<String> result = new ArrayBlockingQueue<>(1);
            scenario.onActivity(a -> findWeb(a.findViewById(android.R.id.content))
                    .evaluateJavascript(js, value -> result.offer(value == null ? "null" : value)));
            if ("true".equals(result.poll(5, TimeUnit.SECONDS))) return;
            SystemClock.sleep(150);
        } while (SystemClock.elapsedRealtime() < deadline);
        fail("Timed out waiting for dashboard condition: " + js);
    }

    private static void capture(ActivityScenario<LiveDashboardActivity> scenario, String name) throws Exception {
        // A DOM update can be visible to JavaScript one frame before the
        // compositor presents it. Capture only after that visual state draws.
        java.util.concurrent.CountDownLatch presented = new java.util.concurrent.CountDownLatch(1);
        scenario.onActivity(a -> {
            WebView web = findWeb(a.findViewById(android.R.id.content));
            web.postVisualStateCallback(0, new WebView.VisualStateCallback() {
                @Override public void onComplete(long requestId) {
                    web.postOnAnimation(() -> web.postOnAnimation(presented::countDown));
                }
            });
        });
        assertTrue("WebView must present the reply before capture", presented.await(10, TimeUnit.SECONDS));
        long deadline = SystemClock.elapsedRealtime() + 20000;
        do {
            int status = uploadScreen(name);
            if (status == 200) return;
            assertEquals("Unexpected screenshot response", 409, status);
            SystemClock.sleep(300);
        } while (SystemClock.elapsedRealtime() < deadline);
        fail("Captured pixels did not show the expected reply: " + name);
    }

    private static int uploadScreen(String name) throws Exception {
        android.graphics.Bitmap bitmap = androidx.test.platform.app.InstrumentationRegistry
                .getInstrumentation().getUiAutomation().takeScreenshot();
        assertNotNull("The emulator must provide a rendered screen", bitmap);
        HttpURLConnection upload = (HttpURLConnection)new URL(
                "http://localhost:18080/upload?file=" + name + ".png").openConnection();
        try {
            upload.setDoOutput(true);
            upload.setRequestMethod("POST");
            upload.setConnectTimeout(5000);
            upload.setReadTimeout(10000);
            try (java.io.OutputStream out = upload.getOutputStream()) {
                assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out));
            }
            return upload.getResponseCode();
        } finally {
            upload.disconnect();
            bitmap.recycle();
        }
    }

    private static Intent dashboardIntent() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        String address;
        HttpURLConnection fixture = (HttpURLConnection)new URL("http://localhost:18080/dashboard-fixture").openConnection();
        fixture.setConnectTimeout(5000);
        fixture.setReadTimeout(5000);
        try (java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.InputStreamReader(
                fixture.getInputStream(), java.nio.charset.StandardCharsets.UTF_8))) {
            address = new org.json.JSONObject(reader.readLine()).getString("address");
        } finally { fixture.disconnect(); }
        return new Intent(context, LiveDashboardActivity.class).putExtra("address", address);
    }

    @Test(timeout = 240000) public void suggestionDraftSurvivesRotation() throws Exception {
        try (ActivityScenario<LiveDashboardActivity> scenario = ActivityScenario.launch(dashboardIntent())) {
            scenario.onActivity(a -> a.setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT));
            until(scenario, "innerHeight > innerWidth && !!document.querySelector('.suggestions button')");
            until(scenario, "(()=>{document.querySelector('.suggestions button').click();return true})()");
            until(scenario, "document.querySelector('#message').value === 'Plan a project'");
            scenario.onActivity(a -> a.setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE));
            until(scenario, "innerWidth > innerHeight && document.querySelector('#message')?.value === 'Plan a project'");
            until(scenario, "Array.from(document.querySelectorAll('.suggestions button,#message,.composer button')).every(e=>{"
                    + "const r=e.getBoundingClientRect();return r.top>=0 && r.bottom<=innerHeight && "
                    + "e.contains(document.elementFromPoint(r.x+r.width/2,r.y+r.height/2))})");
            capture(scenario, "openui-landscape-draft");
        }
    }

    @Test(timeout = 240000) public void structuredReplyRendersBeforeProviderFinishes() throws Exception {
        Intent intent = dashboardIntent();
        try (ActivityScenario<LiveDashboardActivity> scenario = ActivityScenario.launch(intent)) {
            until(scenario, "!!document.querySelector('#chat-provider option[value=ollama]')");
            until(scenario, "(()=>{const s=document.querySelector('#chat-provider');s.value='ollama';"
                    + "s.dispatchEvent(new Event('change',{bubbles:true}));return true})()");
            until(scenario, "(()=>{const t=document.querySelector('#message');"
                    + "Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype,'value').set.call(t,'Show a progress report');"
                    + "t.dispatchEvent(new Event('input',{bubbles:true}));return true})()");
            until(scenario, "(()=>{const b=document.querySelector('button[type=submit]');"
                    + "if(!b||b.disabled)return false;b.click();return true})()");
            until(scenario, "document.body.innerText.includes('Visible before completion') && !document.querySelector('td')");
            capture(scenario, "openui-stream-in-progress");
            HttpURLConnection release = (HttpURLConnection)new URL("http://localhost:18080/finish-stream").openConnection();
            try {
                release.setRequestMethod("POST");
                release.setConnectTimeout(5000);
                release.setReadTimeout(5000);
                assertEquals(200, release.getResponseCode());
            } finally { release.disconnect(); }
            until(scenario, "Array.from(document.querySelectorAll('td')).some(c=>c.textContent==='Finished')");
            capture(scenario, "openui-stream-complete");
        }
    }
}
