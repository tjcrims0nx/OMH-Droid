package com.openmind.harness;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class McpSettingsTest {
    @Test public void onDeviceEndpointAuthenticatesListsAndRunsToolsThenCloses() throws Exception {
        AtomicReference<MobileMcpServer> server=new AtomicReference<>();
        try(ActivityScenario<McpSettingsActivity> activity=ActivityScenario.launch(McpSettingsActivity.class)){
            activity.onActivity(a->server.set(a.server));
            McpClient client=new McpClient(server.get().endpoint(),server.get().token);
            assertEquals("omh-android",client.request("initialize",new JSONObject()).getJSONObject("serverInfo").getString("name"));
            assertEquals(2,client.request("tools/list",new JSONObject()).getJSONArray("tools").length());
            JSONObject call=new JSONObject().put("name","omh_android_status").put("arguments",new JSONObject());
            JSONObject response=client.request("tools/call",call);
            assertFalse(response.getBoolean("isError"));
            assertTrue(response.getJSONArray("content").getJSONObject(0).getString("text").contains("androidApi"));
            assertTrue(client.request("tools/call",call.put("name","unknown")).getBoolean("isError"));
            try {
                new McpClient(server.get().endpoint(),"wrong").request("ping",new JSONObject());
                fail("Client credential must be required");
            } catch(java.io.IOException expected){assertTrue(expected.getMessage().contains("401"));}
        }
        assertFalse(server.get().isAlive());
    }
}
