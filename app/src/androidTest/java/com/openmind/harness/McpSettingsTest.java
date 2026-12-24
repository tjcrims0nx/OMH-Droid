package com.openmind.harness;

import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class McpSettingsTest {
    @Test public void connectsToHarnessAndInvokesWorkspaceTool() throws Exception {
        java.net.URL url=new java.net.URL("http://localhost:18080/dashboard-fixture");
        JSONObject fixture;
        try(java.io.BufferedReader in=new java.io.BufferedReader(new java.io.InputStreamReader(url.openStream(),"UTF-8"))){
            fixture=new JSONObject(in.readLine());
        }
        McpClient client=new McpClient(fixture.getString("address")+"/mcp",fixture.getString("mcpToken"));
        assertEquals("omh-runtime",client.request("initialize",new JSONObject()).getJSONObject("serverInfo").getString("name"));
        client.initialized();
        assertTrue(client.request("tools/list",new JSONObject()).getJSONArray("tools").length()>=10);
        JSONObject call=new JSONObject().put("name","omh_status").put("arguments",new JSONObject());
        JSONObject reply=client.request("tools/call",call);
        assertFalse(reply.getBoolean("isError"));
        assertTrue(new JSONObject(reply.getJSONArray("content").getJSONObject(0).getString("text")).has("taskCount"));
        // Keep the real authenticated runtime transport contract, but do
        // not grant a device token authority to execute remote runtime tools.
        MobileMcpServer device = new MobileMcpServer(
                InstrumentationRegistry.getInstrumentation().getTargetContext());
        try {
            device.start(5000, true);
            McpClient plugin = new McpClient(device.endpoint(), device.token);
            assertEquals(2, plugin.request("tools/list", new JSONObject()).getJSONArray("tools").length());
            assertTrue("Remote Harness tool must not be forwarded",
                    plugin.request("tools/call", call).getBoolean("isError"));
        } finally {
            device.stop();
        }
        assertFalse(device.isAlive());
    }

    @Test public void onDeviceEndpointAuthenticatesListsAndRunsToolsThenCloses() throws Exception {
        MobileMcpServer server = new MobileMcpServer(
                InstrumentationRegistry.getInstrumentation().getTargetContext());
        try {
            server.start(5000, true);
            McpClient client = new McpClient(server.endpoint(), server.token);
            assertEquals("omh-android",client.request("initialize",new JSONObject()).getJSONObject("serverInfo").getString("name"));
            assertEquals(2,client.request("tools/list",new JSONObject()).getJSONArray("tools").length());
            JSONObject call=new JSONObject().put("name","omh_android_status").put("arguments",new JSONObject());
            JSONObject response=client.request("tools/call",call);
            assertFalse(response.getBoolean("isError"));
            assertTrue(response.getJSONArray("content").getJSONObject(0).getString("text").contains("androidApi"));
            assertFalse(client.request("tools/call",call.put("name","omh_android_providers")).getBoolean("isError"));
            assertTrue(client.request("tools/call",call.put("name","unknown")).getBoolean("isError"));
            assertTrue(client.request("tools/call",call.put("name","omjb_status")).getBoolean("isError"));
            try {
                new McpClient(server.endpoint(),"wrong").request("ping",new JSONObject());
                fail("Client credential must be required");
            } catch(java.io.IOException expected){assertTrue(expected.getMessage().contains("401"));}
        } finally {
            server.stop();
        }
        assertFalse(server.isAlive());
    }
}
