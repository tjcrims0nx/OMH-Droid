package com.openmind.harness;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.text.InputType;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.net.URI;
import java.net.URL;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/** Native, operator-only evidence panel. Not connected to chat or the WebView tool bridge. */
public final class McpEvidenceActivity extends Activity {
    private static final String[][] TOOLS = {
        {"omjb_status", "Bridge status"},
        {"omjb_list_runs", "List runs", "limit"},
        {"omjb_run_summary", "Run summary", "run_id"},
        {"omjb_pending_reviews", "Pending reviews", "run_id"},
        {"omjb_compare_runs", "Compare runs", "baseline_id", "candidate_id"}
    };
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    // Factory is set only by same-process instrumentation before connecting.
    interface ClientFactory { McpDiscoveryClient create(URL url); }
    ClientFactory fixtureClient;
    private volatile McpDiscoveryClient client;
    private EditText endpoint;
    private EditText bearer;
    private CheckBox remember;
    private Button forget;
    private McpCredentialVault vault;
    private Button connect;
    private Button disconnect;
    private LinearLayout tools;
    private TextView status;
    private TextView result;
    AlertDialog dialog;
    private boolean busy;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        ScrollView scroll = new ScrollView(this);
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(16 * getResources().getDisplayMetrics().density);
        form.setPadding(pad, pad, pad, pad);
        scroll.addView(form);
        setContentView(scroll);
        button(form, "Back to chat", this::finish);
        TextView heading = label(form, "MCP evidence");
        heading.setTextSize(24);
        heading.setTextColor(0xffcb9bff);
        label(form, "Read-only tools. Every request needs your approval.");
        endpoint = new EditText(this);
        endpoint.setSingleLine(true);
        endpoint.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        endpoint.setHint("MCP HTTPS endpoint");
        form.addView(endpoint);
        bearer = new EditText(this);
        bearer.setSingleLine(true);
        bearer.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        bearer.setSaveEnabled(false);
        bearer.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        bearer.setHint("Optional MCP bearer token (not saved)");
        form.addView(bearer);
        vault = new McpCredentialVault(this);
        remember = new CheckBox(this);
        remember.setText("Remember this long-lived remote Bridge credential");
        remember.setSaveEnabled(false);
        remember.setFilterTouchesWhenObscured(true);
        form.addView(remember);
        label(form, "Do not remember temporary session tokens. Leave unchecked for this session only.");
        forget = button(form, "Forget saved Bridge credential", () -> {
            if (client != null) return;
            try {
                vault.forget();
                bearer.getText().clear();
                remember.setChecked(false);
                status.setText("Saved Bridge credential deleted locally.");
            } catch (Exception ignored) {
                status.setText("Could not delete the saved Bridge credential.");
            }
        });
        endpoint.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                bearer.getText().clear();
                remember.setChecked(false);
            }
            public void afterTextChanged(Editable s) {}
        });
        connect = button(form, "Connect", this::connect);
        disconnect = button(form, "Disconnect", () -> {
            disconnect();
            status.setText("Disconnected.");
        });
        status = label(form, "");
        tools = new LinearLayout(this);
        tools.setOrientation(LinearLayout.VERTICAL);
        form.addView(tools);
        result = label(form, "");
        result.setTextIsSelectable(true);
        controls();
    }

    private TextView label(LinearLayout parent, String text) {
        TextView view = new TextView(this);
        view.setText(text);
        parent.addView(view);
        return view;
    }

    private Button button(LinearLayout parent, String text, Runnable action) {
        Button view = new Button(this);
        view.setText(text);
        view.setFilterTouchesWhenObscured(true);
        view.setOnClickListener(v -> action.run());
        parent.addView(view);
        return view;
    }

    private void controls() {
        endpoint.setEnabled(client == null);
        bearer.setEnabled(client == null);
        remember.setEnabled(client == null);
        forget.setEnabled(client == null);
        connect.setEnabled(client == null);
        disconnect.setEnabled(client != null);
        for (int i = 0; i < tools.getChildCount(); i++) tools.getChildAt(i).setEnabled(!busy);
    }

    private void connect() {
        if (client != null) return;
        final URL url;
        final URI credentialScope;
        final String rememberAfterSuccess;
        final McpDiscoveryClient next;
        try {
            URI uri = new URI(endpoint.getText().toString().trim());
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                    || uri.getPort() == 0 || uri.getPort() > 65535
                    || uri.getRawUserInfo() != null || uri.getRawQuery() != null
                    || uri.getRawFragment() != null || uri.toString().length() > 512) {
                throw new IllegalArgumentException();
            }
            url = uri.toURL();
            credentialScope = uri;
            String typed = bearer.getText().toString();
            if (remember.isChecked() && !typed.isEmpty()) {
                McpCredentialVault.scope(uri);
                rememberAfterSuccess = typed;
            } else {
                rememberAfterSuccess = null;
            }
            String supplied = typed;
            if (typed.isEmpty()) {
                boolean remote;
                try { McpCredentialVault.scope(uri); remote = true; }
                catch (IllegalArgumentException ignored) { remote = false; }
                if (remote) {
                    String stored = vault.load(uri);
                    if (stored != null) supplied = stored;
                }
            }
            next = supplied.isEmpty()
                    ? (BuildConfig.DEBUG && fixtureClient != null ? fixtureClient.create(url) : new McpDiscoveryClient(url))
                    : McpDiscoveryClient.authenticated(url, supplied);
            bearer.getText().clear();
            remember.setChecked(false);
        } catch (Exception invalid) {
            endpoint.setError("Enter an HTTPS endpoint without credentials, a query or a fragment.");
            return;
        }
        client = next;
        busy = true;
        controls();
        status.setText("Discovering evidence tools…");
        worker.execute(() -> {
            try {
                next.discover();
                Set<String> names = next.discoveredEvidenceTools();
                runOnUiThread(() -> {
                    if (client != next) return;
                    for (String[] spec : TOOLS) {
                        if (names.contains(spec[0])) button(tools, spec[1], () -> arguments(next, url, spec));
                    }
                    busy = false;
                    controls();
                    status.setText(names.isEmpty() ? "No supported evidence tools. Disconnect to try another endpoint."
                            : "Connected. Choose a read-only tool.");
                    if (!names.isEmpty() && rememberAfterSuccess != null) {
                        try {
                            vault.save(credentialScope, rememberAfterSuccess);
                            status.setText("Connected. Bridge credential saved on this device.");
                        } catch (Exception ignored) {
                            status.setText("Connected. Could not save the Bridge credential.");
                        }
                    }
                });
            } catch (Exception failure) {
                runOnUiThread(() -> {
                    if (client != next) return;
                    disconnect();
                    status.setText("Could not discover tools. Check the endpoint and its HTTPS certificate.");
                });
            }
        });
    }

    private void arguments(McpDiscoveryClient current, URL url, String[] spec) {
        if (client != current || busy) return;
        if (spec.length == 2) {
            approve(current, url, spec[0], new JSONObject());
            return;
        }
        LinearLayout fields = new LinearLayout(this);
        fields.setOrientation(LinearLayout.VERTICAL);
        EditText[] inputs = new EditText[spec.length - 2];
        for (int i = 0; i < inputs.length; i++) {
            EditText field = new EditText(this);
            field.setInputType(InputType.TYPE_CLASS_NUMBER);
            String key = spec[i + 2];
            field.setHint("limit".equals(key) ? "Limit (optional, 1–50)" : key);
            fields.addView(field);
            inputs[i] = field;
        }
        AlertDialog prompt = new AlertDialog.Builder(this).setTitle(spec[1]).setView(fields)
                .setNegativeButton("Cancel", null).setPositiveButton("Review", null).create();
        dialog = prompt;
        prompt.setOnShowListener(ignored -> prompt.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    JSONObject values = new JSONObject();
                    try {
                        for (int i = 0; i < inputs.length; i++) {
                            String key = spec[i + 2];
                            String value = inputs[i].getText().toString().trim();
                            if ("limit".equals(key) && value.isEmpty()) continue;
                            long number = Long.parseLong(value);
                            long max = "limit".equals(key) ? 50 : 100000000;
                            if (number < 1 || number > max) throw new IllegalArgumentException();
                            values.put(key, number);
                        }
                    } catch (Exception invalid) {
                        prompt.setTitle("Enter valid numbers");
                        return;
                    }
                    prompt.dismiss();
                    approve(current, url, spec[0], values);
                }));
        prompt.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        prompt.show();
    }

    private void approve(McpDiscoveryClient current, URL url, String name, JSONObject values) {
        if (client != current || busy) return;
        String destination = url.toExternalForm();
        String arguments = values.toString();
        dialog = new AlertDialog.Builder(this).setTitle("Approve one read-only MCP call?")
                .setMessage("Endpoint: " + destination + "\nTool: " + name + "\nArguments: " + arguments)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Approve once", (ignored, which) ->
                        runTool(current, destination, name, values, arguments)).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
    }

    private void runTool(McpDiscoveryClient current, String url, String name, JSONObject values,
            String arguments) {
        if (client != current || busy) return;
        busy = true;
        result.setText("");
        status.setText("Running approved tool…");
        controls();
        worker.execute(() -> {
            if (client != current) return;
            try {
                JSONObject reply = current.callEvidenceTool(name, values, (target, tool, args) ->
                        client == current && url.equals(target.toExternalForm())
                                && name.equals(tool) && arguments.equals(args));
                JSONArray content = reply.getJSONArray("content");
                StringBuilder text = new StringBuilder();
                for (int i = 0; i < content.length() && text.length() < 12000; i++) {
                    JSONObject entry = content.optJSONObject(i);
                    if (entry == null || !"text".equals(entry.optString("type"))) continue;
                    String line = entry.optString("text");
                    int remaining = 12000 - text.length();
                    text.append(line, 0, Math.min(remaining, line.length())).append('\n');
                    if (line.length() >= remaining) text.append("[Output truncated]");
                }
                runOnUiThread(() -> {
                    if (client != current) return;
                    busy = false;
                    controls();
                    status.setText("Tool completed.");
                    result.setText(text.length() == 0 ? "No text result." : text.toString());
                });
            } catch (Exception failure) {
                runOnUiThread(() -> {
                    if (client != current) return;
                    disconnect();
                    status.setText("Tool failed. Reconnect to try again; no call was retried.");
                });
            }
        });
    }

    private void disconnect() {
        if (dialog != null) dialog.dismiss();
        dialog = null;
        McpDiscoveryClient previous = client;
        client = null;
        busy = false;
        tools.removeAllViews();
        result.setText("");
        controls();
        if (previous != null) worker.execute(() -> {
            try { previous.close(); } catch (IOException ignored) { /* Locally invalidated. */ }
        });
    }

    @Override protected void onStop() {
        disconnect();
        status.setText("Disconnected.");
        super.onStop();
    }

    @Override protected void onDestroy() {
        worker.shutdown();
        super.onDestroy();
    }
}
