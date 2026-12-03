package com.openmind.harness;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Read-only v1 discovery. Provider credentials are never used here. */
final class RuntimeDiscovery {
    static String check(String address, String token) throws IOException, JSONException {
        URI base = URI.create(address.trim());
        boolean debugLocal = BuildConfig.DEBUG && "http".equalsIgnoreCase(base.getScheme())
                && ("localhost".equals(base.getHost()) || "10.0.2.2".equals(base.getHost()));
        if ((!debugLocal && !"https".equalsIgnoreCase(base.getScheme())) || base.getHost() == null
                || base.getRawUserInfo() != null || base.getRawQuery() != null || base.getRawFragment() != null)
            throw new IllegalArgumentException("Enter an HTTPS runtime address.");
        if (token.isEmpty() || token.contains("\r") || token.contains("\n"))
            throw new IllegalArgumentException("Enter a discovery token.");
        String prefix = base.toASCIIString().replaceAll("/+$", "") + "/api/v1/";
        JSONObject ready = get(new URL(prefix + "ready"), token);
        String service = ready.getString("service");
        if (!Boolean.TRUE.equals(ready.get("ready")) || !("gateway".equals(service) || "dashboard".equals(service)))
            throw new IOException("Runtime is not ready or has an unsupported identity.");
        JSONArray ops = get(new URL(prefix + "capabilities"), token).getJSONArray("operations");
        boolean readiness = false, capabilities = false;
        for (int i = 0; i < ops.length(); i++) {
            readiness |= "ready".equals(ops.get(i));
            capabilities |= "capabilities".equals(ops.get(i));
        }
        if (!readiness || !capabilities) throw new IOException("Missing discovery capabilities.");
        return "Connected to " + service + " · readiness and capabilities verified";
    }

    private static JSONObject get(URL url, String token) throws IOException, JSONException {
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(5000);
            connection.setRequestProperty("Authorization", "Bearer " + token);
            connection.setRequestProperty("Accept", "application/json");
            int status = connection.getResponseCode();
            if (status != 200 && status != 401 && status != 403)
                throw new IOException("Discovery failed (HTTP " + status + ").");
            try (InputStream in = status == 200 ? connection.getInputStream() : connection.getErrorStream()) {
                if (in == null) throw new IOException("Empty discovery response.");
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] chunk = new byte[1024];
                int n;
                while ((n = in.read(chunk)) != -1) {
                    if (bytes.size() + n > 16384) throw new IOException("Discovery response too large.");
                    bytes.write(chunk, 0, n);
                }
                JSONObject body = new JSONObject(bytes.toString("UTF-8"));
                if (status != 200) {
                    JSONObject error = body.optJSONObject("error");
                    if (status == 401 && error != null && "unauthorized".equals(error.optString("code")))
                        throw new IOException("Discovery token rejected.");
                    throw new IOException("Discovery access denied.");
                }
                if (!Integer.valueOf(1).equals(body.get("version"))) throw new IOException("Unsupported discovery version.");
                return body;
            }
        } finally {
            connection.disconnect();
        }
    }
}
