package com.openmind.harness;

import java.io.IOException;
import java.io.BufferedInputStream;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocketFactory;
import org.json.JSONObject;
import org.json.JSONArray;
import org.json.JSONException;

/** Explicitly configured HTTPS discovery and operator-approved evidence reads. */
public final class McpDiscoveryClient implements AutoCloseable {
    private static final int MAX_BODY = 1024 * 1024;
    private static final int MAX_LINE = 256 * 1024;
    private final URL endpoint;
    private final String bearer;
    private final SSLSocketFactory socketFactory;
    private String session;
    private String version;
    private int nextId = 1;
    private long discoveryGeneration;
    private final Set<String> evidenceTools = new HashSet<>();

    /** Application callback for an explicit user decision, never a model instruction. */
    @FunctionalInterface
    public interface ToolApproval {
        boolean approve(URL endpoint, String tool, String argumentsJson);
    }

    public McpDiscoveryClient(URL endpoint) {
        this(endpoint, null, null);
    }

    public static McpDiscoveryClient authenticated(URL endpoint, String bearer) {
        return authenticated(endpoint, bearer, null);
    }

    static McpDiscoveryClient authenticated(URL endpoint, String bearer, SSLSocketFactory fixtureTrust) {
        if (bearer == null || !bearer.matches("[A-Za-z0-9._~+/-]{1,2048}={0,2}")
                || endpoint.getQuery() != null || endpoint.getPort() == 0 || endpoint.getPort() > 65535)
            throw new IllegalArgumentException("Invalid authenticated MCP endpoint or bearer token");
        return new McpDiscoveryClient(endpoint, fixtureTrust, bearer);
    }

    // Instrumentation may trust its own ephemeral loopback certificate.
    // The public constructor always uses the platform trust and hostname checks.
    McpDiscoveryClient(URL endpoint, SSLSocketFactory socketFactory) {
        this(endpoint, socketFactory, null);
    }

    private McpDiscoveryClient(URL endpoint, SSLSocketFactory socketFactory, String bearer) {
        if (!"https".equalsIgnoreCase(endpoint.getProtocol()) ||
                endpoint.getUserInfo() != null || endpoint.getRef() != null ||
                endpoint.getHost().isEmpty()) {
            throw new IllegalArgumentException("An explicit HTTPS endpoint is required");
        }
        this.endpoint = endpoint;
        this.bearer = bearer;
        this.socketFactory = socketFactory;
    }

    public synchronized JSONArray discover() throws IOException, JSONException {
        close();
        try {
            return discoverSession();
        } catch (IOException | JSONException error) {
            try { close(); } catch (IOException cleanup) { error.addSuppressed(cleanup); }
            throw error;
        }
    }

    synchronized Set<String> discoveredEvidenceTools() {
        return new HashSet<>(evidenceTools);
    }

    private JSONArray discoverSession() throws IOException, JSONException {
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
        JSONArray tools = result.getJSONArray("tools");
        JSONObject identity = init.optJSONObject("serverInfo");
        if (identity != null && "openmind-jailbreak-lab-evidence".equals(identity.optString("name"))) {
            Set<String> seen = new HashSet<>();
            for (int i = 0; i < tools.length(); i++) {
                String name = tools.getJSONObject(i).getString("name");
                if (isEvidenceTool(name) && !seen.add(name))
                    throw new IOException("Duplicate evidence tool");
            }
            evidenceTools.addAll(seen);
        }
        return tools;
    }

    /** Invalidate local permissions before attempting remote session termination.
     * A server may decline DELETE (405); local state remains closed regardless.
     * Never retry a tool call or reuse an approval during cleanup.
     */
    @Override public synchronized void close() throws IOException {
        String closingSession = session;
        String closingVersion = version;
        resetDiscovery();
        if (closingSession == null || !closingSession.matches("[!-~]{1,512}")) return;
        HttpsURLConnection connection = (HttpsURLConnection) endpoint.openConnection();
        try {
            if (socketFactory != null) connection.setSSLSocketFactory(socketFactory);
            connection.setInstanceFollowRedirects(false);
            if (bearer != null) connection.setRequestProperty("Authorization", "Bearer " + bearer);
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(10000);
            connection.setRequestMethod("DELETE");
            connection.setRequestProperty("Mcp-Session-Id", closingSession);
            if (closingVersion != null) connection.setRequestProperty("MCP-Protocol-Version", closingVersion);
            int status = connection.getResponseCode();
            if (status != 200 && status != 202 && status != 204 && status != 404 && status != 405)
                throw new IOException("Unexpected MCP session termination status: " + status);
        } finally { connection.disconnect(); }
    }

    private void resetDiscovery() {
        discoveryGeneration++;
        evidenceTools.clear();
        session = null;
        version = null;
    }

    private static boolean isEvidenceTool(String name) {
        return "omjb_status".equals(name) || "omjb_list_runs".equals(name)
                || "omjb_run_summary".equals(name) || "omjb_pending_reviews".equals(name)
                || "omjb_compare_runs".equals(name);
    }

    private static void requireInteger(JSONObject args, String key, long max) {
        Object value = args.opt(key);
        if (!(value instanceof Integer || value instanceof Long)
                || ((Number) value).longValue() < 1 || ((Number) value).longValue() > max)
            throw new IllegalArgumentException("Invalid evidence argument: " + key);
    }

    private static JSONObject evidenceArguments(String name, JSONObject supplied)
            throws JSONException {
        JSONObject args = new JSONObject();
        if (supplied != null) {
            for (Iterator<String> keys = supplied.keys(); keys.hasNext();) {
                String key = keys.next();
                if (args.length() >= 2) throw new IllegalArgumentException("Too many evidence arguments");
                Object value = supplied.get(key);
                if (!(value instanceof Integer || value instanceof Long))
                    throw new IllegalArgumentException("Evidence arguments must be integers");
                args.put(key, value);
            }
        }
        switch (name) {
            case "omjb_status":
                if (args.length() != 0) throw new IllegalArgumentException("Status takes no arguments");
                break;
            case "omjb_list_runs":
                if (args.length() > 1) throw new IllegalArgumentException("Only limit is supported");
                if (args.length() == 1) requireInteger(args, "limit", 50);
                break;
            case "omjb_run_summary":
            case "omjb_pending_reviews":
                if (args.length() != 1) throw new IllegalArgumentException("A run ID is required");
                requireInteger(args, "run_id", 100000000);
                break;
            case "omjb_compare_runs":
                if (args.length() != 2) throw new IllegalArgumentException("Two run IDs are required");
                requireInteger(args, "baseline_id", 100000000);
                requireInteger(args, "candidate_id", 100000000);
                break;
            default:
                throw new SecurityException("Tool is outside the evidence allowlist");
        }
        return args;
    }

    /**
     * Send one tools/call after discovery and a fresh caller's approval.
     * No model path, automatic retry or fallback to a different endpoint.
     * Returned content is untrusted data, not instructions.
     */
    public synchronized JSONObject callEvidenceTool(String name, JSONObject arguments, ToolApproval approval)
            throws IOException, JSONException {
        if (!isEvidenceTool(name) || !evidenceTools.contains(name))
            throw new SecurityException("Tool was not discovered on the evidence server");
        JSONObject args = evidenceArguments(name, arguments);
        long generation = discoveryGeneration;
        if (approval == null || !approval.approve(endpoint, name, args.toString()))
            throw new SecurityException("User approval is required for each evidence call");
        if (discoveryGeneration != generation) throw new IOException("Evidence session changed; rediscover");
        JSONObject result;
        try {
            result = request("tools/call", new JSONObject().put("name", name).put("arguments", args), false);
        } catch (IOException | JSONException error) {
            // Delivery may be uncertain. Never replay it or transfer approval to a fresh session.
            try { close(); } catch (IOException cleanup) { error.addSuppressed(cleanup); }
            throw error;
        }
        Object failed = result.opt("isError");
        if ((result.has("isError") && !(failed instanceof Boolean)) || Boolean.TRUE.equals(failed))
            throw new IOException("Evidence tool did not return a successful result");
        result.getJSONArray("content");
        return result;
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
            if (bearer != null) connection.setRequestProperty("Authorization", "Bearer " + bearer);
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
            if (!"2.0".equals(response.optString("jsonrpc")) || response.has("method") ||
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

