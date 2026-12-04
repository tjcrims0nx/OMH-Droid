package com.openmind.harness;

import android.content.Context;
import android.os.Build;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.DataInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;

import fi.iki.elonen.NanoHTTPD;

/** Session-scoped MCP endpoint for explicitly connected local clients. */
final class MobileMcpServer extends NanoHTTPD {
    private static final int MAX_BODY = 65536;
    private final Context context;
    final String token;
    // Replaced atomically after the user selects a verified Harness runtime.
    private volatile McpClient paired;

    void shareHarness(McpClient client) { paired = client; }

    private static boolean harnessTool(String name) {
        return name.startsWith("omh_") && !name.startsWith("omh_android_") || name.startsWith("omjb_");
    }

    MobileMcpServer(Context context) {
        super("127.0.0.1", 0);
        this.context = context.getApplicationContext();
        byte[] secret = new byte[32];
        new SecureRandom().nextBytes(secret);
        token = Base64.encodeToString(secret, Base64.NO_WRAP | Base64.URL_SAFE);
    }

    String endpoint() {
        return "http://127.0.0.1:" + getListeningPort() + "/mcp";
    }

    private static Response reply(Response.Status status, String json) {
        Response response = newFixedLengthResponse(status, "application/json", json);
        response.addHeader("Cache-Control", "no-store");
        response.closeConnection(true);
        return response;
    }

    @Override public Response serve(IHTTPSession session) {
        if (!"/mcp".equals(session.getUri())) return reply(Response.Status.NOT_FOUND, "{}");
        String expectedHost = "127.0.0.1:" + getListeningPort();
        if (!expectedHost.equals(session.getHeaders().get("host")) || session.getHeaders().containsKey("origin"))
            return reply(Response.Status.FORBIDDEN, "{}");
        if (session.getMethod() != Method.POST) return reply(Response.Status.METHOD_NOT_ALLOWED, "{}");
        String auth = session.getHeaders().get("authorization");
        if (auth == null || !MessageDigest.isEqual(("Bearer " + token).getBytes(StandardCharsets.UTF_8),
                auth.getBytes(StandardCharsets.UTF_8))) return reply(Response.Status.UNAUTHORIZED, "{}");
        String mime = session.getHeaders().get("content-type");
        if (mime == null || !"application/json".equalsIgnoreCase(mime.split(";",2)[0].trim()))
            return reply(Response.Status.UNSUPPORTED_MEDIA_TYPE, "{}");
        try {
            int size = Integer.parseInt(session.getHeaders().get("content-length"));
            if (size <= 0 || size > MAX_BODY || session.getHeaders().containsKey("transfer-encoding"))
                return reply(Response.Status.BAD_REQUEST, "{}");
            byte[] bytes = new byte[size];
            new DataInputStream(session.getInputStream()).readFully(bytes);
            JSONObject result = dispatch(new JSONObject(new String(bytes, StandardCharsets.UTF_8)));
            return result == null ? reply(Response.Status.ACCEPTED, "") : reply(Response.Status.OK, result.toString());
        } catch (IOException | JSONException | NumberFormatException e) {
            return reply(Response.Status.BAD_REQUEST, "{}");
        }
    }

    private static JSONObject tool(String name, String description) throws JSONException {
        return new JSONObject().put("name",name).put("description",description).put("inputSchema",
                new JSONObject().put("type","object").put("properties",new JSONObject()).put("additionalProperties",false));
    }

    JSONObject dispatch(JSONObject request) throws JSONException {
        McpClient upstream = paired;
        if (!"2.0".equals(request.optString("jsonrpc")) || !(request.opt("method") instanceof String))
            throw new JSONException("Invalid JSON-RPC request");
        if (!request.has("id")) return null;
        Object id = request.get("id");
        if (!(id instanceof Number || id instanceof String)) throw new JSONException("Invalid request id");
        JSONObject envelope = new JSONObject().put("jsonrpc","2.0").put("id",id);
        JSONObject result = new JSONObject();
        switch (request.getString("method")) {
            case "initialize":
                JSONObject params = request.optJSONObject("params");
                String version = params == null ? "" : params.optString("protocolVersion");
                if (!java.util.Arrays.asList("2024-11-05","2025-03-26","2025-06-18","2025-11-25").contains(version))
                    version = "2025-11-25";
                result.put("protocolVersion",version).put("capabilities",new JSONObject().put("tools",new JSONObject()))
                        .put("serverInfo",new JSONObject().put("name","omh-android").put("version",BuildConfig.VERSION_NAME));
                break;
            case "ping":
                break;
            case "tools/list":
                JSONArray list = new JSONArray().put(tool("omh_android_status","Read the app version and Android API level."))
                        .put(tool("omh_android_providers","Read provider configuration status on this device."));
                if (upstream != null) {
                    try {
                        JSONArray offered = upstream.request("tools/list",new JSONObject()).getJSONArray("tools");
                        for (int i=0;i<offered.length();i++) {
                            JSONObject entry=offered.getJSONObject(i);
                            if (harnessTool(entry.getString("name"))) list.put(entry);
                        }
                    } catch (Exception e) {
                        return envelope.put("error",new JSONObject().put("code",-32603).put("message","Paired Harness unavailable."));
                    }
                }
                result.put("tools",list);
                break;
            case "tools/call":
                JSONObject call = request.optJSONObject("params");
                String name = call == null ? "" : call.optString("name");
                Object args = call == null ? null : call.opt("arguments");
                Object output;
                boolean failed = false;
                if (upstream != null && harnessTool(name)) {
                    try {
                        return envelope.put("result",upstream.request("tools/call",call));
                    } catch (Exception e) { return envelope.put("error",new JSONObject().put("code",-32603)
                            .put("message","Paired Harness tool failed.")); }
                }
                if (args != null && (!(args instanceof JSONObject) || ((JSONObject)args).length() != 0)) {
                    output = "This tool accepts an empty object."; failed = true;
                } else if ("omh_android_status".equals(name)) {
                    output = new JSONObject().put("appVersion",BuildConfig.VERSION_NAME).put("androidApi",Build.VERSION.SDK_INT);
                } else if ("omh_android_providers".equals(name)) {
                    android.content.SharedPreferences prefs = context.getSharedPreferences("omh",0);
                    JSONObject providers = new JSONObject();
                    for (String provider : new String[]{"openai","anthropic"})
                        providers.put(provider,prefs.contains(provider+"key") && prefs.contains(provider+"model"));
                    output = providers;
                } else { output = "Unknown tool."; failed = true; }
                result.put("content",new JSONArray().put(new JSONObject().put("type","text").put("text",output.toString())))
                        .put("isError",failed);
                break;
            default:
                return envelope.put("error",new JSONObject().put("code",-32601).put("message","Method not found"));
        }
        return envelope.put("result",result);
    }
}
