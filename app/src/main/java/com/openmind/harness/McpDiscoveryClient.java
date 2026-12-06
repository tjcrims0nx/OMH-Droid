package com.openmind.harness;

import java.io.IOException;
import java.io.BufferedInputStream;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocketFactory;
import org.json.JSONObject;
import org.json.JSONArray;
import org.json.JSONException;

/** Explicitly configured HTTPS MCP discovery client. No tool execution API. */
public final class McpDiscoveryClient {
    private static final int MAX_BODY = 1024 * 1024;
    private static final int MAX_LINE = 256 * 1024;
    private final URL endpoint;
    private final SSLSocketFactory socketFactory;
    private String session;
    private String version;
    private int nextId = 1;

    public McpDiscoveryClient(URL endpoint) {
        this(endpoint, null);
    }

    // Instrumentation may trust its own ephemeral loopback certificate.
    // The public constructor always uses the platform trust and hostname checks.
    McpDiscoveryClient(URL endpoint, SSLSocketFactory socketFactory) {
        if (!"https".equalsIgnoreCase(endpoint.getProtocol()) ||
                endpoint.getUserInfo() != null || endpoint.getRef() != null ||
                endpoint.getHost().isEmpty()) {
            throw new IllegalArgumentException("An explicit HTTPS endpoint is required");
        }
        this.endpoint = endpoint;
        this.socketFactory = socketFactory;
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
            if (socketFactory != null) connection.setSSLSocketFactory(socketFactory);
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(10000);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("Accept", "application/json, text/event-stream");
            if (session != null) connection.setRequestProperty("Mcp-Session-Id", session);
            if (version != null) connection.setRequestProperty("MCP-Protocol-Version", version);
            byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(bytes.length);
            try (java.io.OutputStream out = connection.getOutputStream()) { out.write(bytes); }
            int status = connection.getResponseCode();
            if (notification && status == 202) return new JSONObject();
            if (status != 200 || notification) throw new IOException("Unexpected MCP HTTP status: " + status);
            String type = connection.getContentType();
            String mime = type == null ? "" : type.split(";", 2)[0].trim();
            boolean streamed = "text/event-stream".equalsIgnoreCase(mime);
            if (!streamed && !"application/json".equalsIgnoreCase(mime))
                throw new IOException("Unexpected MCP response content type");
            if ("initialize".equals(method)) {
                session = connection.getHeaderField("Mcp-Session-Id");
                if (session != null && !session.matches("[!-~]{1,512}"))
                    throw new IOException("Invalid MCP session");
            }
            JSONObject response;
            try (InputStream in = connection.getInputStream()) {
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                response = streamed ? readEventStream(in, id, deadline) : readJson(in, deadline);
            }
            if (!"2.0".equals(response.optString("jsonrpc")) ||
                    !Integer.valueOf(id).equals(response.opt("id")) || response.has("error"))
                throw new IOException("Invalid or unsuccessful MCP response");
            return response.getJSONObject("result");
        } finally { connection.disconnect(); }
    }

    private static void checkDeadline(long deadline) throws IOException {
        if (System.nanoTime() - deadline >= 0) throw new IOException("MCP response deadline exceeded");
    }

    private static JSONObject readJson(InputStream in, long deadline) throws IOException, JSONException {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        while (true) {
            checkDeadline(deadline);
            int count = in.read(buffer);
            if (count == -1) break;
            if (data.size() + count > MAX_BODY) throw new IOException("MCP response too large");
            data.write(buffer, 0, count);
        }
        checkDeadline(deadline);
        return new JSONObject(data.toString("UTF-8"));
    }

    // End at the matching JSON-RPC reply, not EOF. An SSE stream may remain open.
    // Process only completed events; comments and empty priming frames are harmless.
    private static JSONObject readEventStream(InputStream source, int id, long deadline)
            throws IOException, JSONException {
        BufferedInputStream in = new BufferedInputStream(source);
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        StringBuilder event = new StringBuilder();
        int total = 0;
        boolean lastCR = false;
        boolean firstLine = true;
        while (true) {
            checkDeadline(deadline);
            int b = in.read();
            checkDeadline(deadline);
            if (b < 0) throw new IOException("MCP stream ended before the reply");
            if (++total > MAX_BODY) throw new IOException("MCP response too large");
            if (lastCR && b == '\n') { lastCR = false; continue; }
            lastCR = b == '\r';
            if (b != '\r' && b != '\n') {
                if (line.size() >= MAX_LINE) throw new IOException("MCP SSE line too large");
                line.write(b);
                continue;
            }
            String field = line.toString("UTF-8");
            line.reset();
            if (firstLine && field.startsWith("\ufeff")) field = field.substring(1);
            firstLine = false;
            if (field.isEmpty()) {
                if (event.length() != 0) {
                    String payload = event.substring(0, event.length() - 1);
                    event.setLength(0);
                    if (payload.isEmpty()) continue;
                    JSONObject frame = new JSONObject(payload);
                    if (!"2.0".equals(frame.optString("jsonrpc")))
                        throw new IOException("Invalid MCP SSE frame");
                    if (Integer.valueOf(id).equals(frame.opt("id")) && !frame.has("method")) return frame;
                }
                continue;
            }
            if (field.equals("data")) event.append('\n');
            else if (field.startsWith("data:")) {
                String data = field.substring(5);
                event.append(data.startsWith(" ") ? data.substring(1) : data).append('\n');
            }
        }
    }
}

