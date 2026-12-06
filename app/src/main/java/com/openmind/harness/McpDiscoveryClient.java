package com.openmind.harness;

import java.io.IOException;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.net.URL;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONObject;
import org.json.JSONArray;
import org.json.JSONException;

/** Explicitly configured HTTPS MCP discovery client. No tool execution API. */
public final class McpDiscoveryClient {
    private final URL endpoint;
    private String session;
    private String version;
    private int nextId = 1;

    public McpDiscoveryClient(URL endpoint) {
        if (!"https".equalsIgnoreCase(endpoint.getProtocol()) ||
                endpoint.getUserInfo() != null || endpoint.getRef() != null ||
                endpoint.getHost().isEmpty()) {
            throw new IllegalArgumentException("An explicit HTTPS endpoint is required");
        }
        this.endpoint = endpoint;
    }

    public synchronized JSONArray discover() throws IOException, JSONException {
        session = null;
        version = null;
        JSONObject params = new JSONObject().put("protocolVersion", "2025-03-26")
                .put("capabilities", new JSONObject())
                .put("clientInfo", new JSONObject().put("name", "omh-android").put("version", "0.1"));
        JSONObject init = request("initialize", params, false);
        version = init.getString("protocolVersion");
        if (!"2025-03-26".equals(version) && !"2025-06-18".equals(version)) {
            throw new IOException("Unsupported MCP protocol");
        }
        request("notifications/initialized", null, true);
        JSONObject result = request("tools/list", new JSONObject(), false);
        if (result.has("nextCursor")) throw new IOException("Paginated discovery not supported");
        return result.getJSONArray("tools");
    }

    private JSONObject request(String method, JSONObject params, boolean notification)
            throws IOException, JSONException {
        JSONObject body = new JSONObject().put("jsonrpc", "2.0").put("method", method);
        int id = nextId++;
        if (!notification) body.put("id", id);
        if (params != null) body.put("params", params);
        HttpsURLConnection connection = (HttpsURLConnection) endpoint.openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(10000);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("Accept", "application/json, text/event-stream");
            if (session != null) connection.setRequestProperty("Mcp-Session-Id", session);
            if (version != null) connection.setRequestProperty("MCP-Protocol-Version", version);
            byte[] bytes = body.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(bytes.length);
            try (java.io.OutputStream out = connection.getOutputStream()) { out.write(bytes); }
            int status = connection.getResponseCode();
            if (notification && status == 202) return new JSONObject();
            if (status != 200 || notification) throw new IOException("Unexpected MCP HTTP status: " + status);
            String type = connection.getContentType();
            if (type == null || !type.split(";")[0].trim().equalsIgnoreCase("application/json"))
                throw new IOException("Only JSON MCP responses supported");
            if ("initialize".equals(method)) {
                session = connection.getHeaderField("Mcp-Session-Id");
                if (session != null && !session.matches("[!-~]{1,512}"))
                    throw new IOException("Invalid MCP session");
            }
            ByteArrayOutputStream data = new ByteArrayOutputStream();
            try (InputStream in = connection.getInputStream()) {
                byte[] buffer = new byte[4096];
                int count;
                while ((count = in.read(buffer)) != -1) {
                    if (data.size() + count > 1048576) throw new IOException("MCP response too large");
                    data.write(buffer, 0, count);
                }
            }
            JSONObject response = new JSONObject(data.toString("UTF-8"));
            if (!"2.0".equals(response.optString("jsonrpc")) ||
                    !Integer.valueOf(id).equals(response.opt("id")) || response.has("error"))
                throw new IOException("Invalid or unsuccessful MCP response");
            return response.getJSONObject("result");
        } finally { connection.disconnect(); }
    }
}
