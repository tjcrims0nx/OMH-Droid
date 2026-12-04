package com.openmind.harness;

import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;

/** Client for the stateless JSON transport used by the Harness MCP endpoint. */
final class McpClient {
    private final URI endpoint;
    private final String credential;
    McpClient(String endpoint, String credential) {
        this.endpoint = LiveDashboardActivity.address(endpoint);
        if (credential.isEmpty() || credential.contains("\r") || credential.contains("\n"))
            throw new IllegalArgumentException("Enter the MCP token.");
        this.credential = credential;
    }
    JSONObject request(String method, JSONObject params) throws Exception {
        return exchange(method,params,false);
    }
    void initialized() throws Exception {
        exchange("notifications/initialized",new JSONObject(),true);
    }
    private JSONObject exchange(String method, JSONObject params, boolean notification) throws Exception {
        HttpURLConnection connection = (HttpURLConnection)endpoint.toURL().openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(15000);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type","application/json");
            connection.setRequestProperty("Accept","application/json, text/event-stream");
            connection.setRequestProperty("Authorization","Bearer "+credential);
            JSONObject message = new JSONObject().put("jsonrpc","2.0").put("method",method).put("params",params);
            if (!notification) message.put("id",1);
            byte[] data = message.toString().getBytes(StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(data.length);
            try (OutputStream out=connection.getOutputStream()) { out.write(data); }
            if (notification && connection.getResponseCode()==202) return new JSONObject();
            if (connection.getResponseCode()!=200) throw new IOException("HTTP "+connection.getResponseCode());
            try (InputStream in=connection.getInputStream()) {
                ByteArrayOutputStream bytes=new ByteArrayOutputStream();
                byte[] chunk=new byte[4096];
                int length;
                while ((length=in.read(chunk))!=-1) {
                    if (bytes.size()+length>1024*1024) throw new IOException("Response too large.");
                    bytes.write(chunk,0,length);
                }
                JSONObject reply=new JSONObject(bytes.toString("UTF-8"));
                if (!"2.0".equals(reply.optString("jsonrpc")) || !Integer.valueOf(1).equals(reply.opt("id")))
                    throw new IOException("Invalid reply.");
                return reply.getJSONObject("result");
            }
        } finally { connection.disconnect(); }
    }
}
