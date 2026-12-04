package com.openmind.harness;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.text.InputType;
import android.view.WindowManager;
import android.widget.*;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class McpSettingsActivity extends Activity {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    MobileMcpServer server;
    private McpClient client;
    private LinearLayout form;
    private Spinner tools;
    private JSONArray catalog = new JSONArray();
    private TextView result, schema;
    private EditText args;
    private Button run, refresh, pair;
    private boolean closed;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        setTitle("MCP access");
        ScrollView scroll = new ScrollView(this);
        form = new LinearLayout(this);
        int inset = (int)(16*getResources().getDisplayMetrics().density);
        form.setPadding(inset,inset,inset,inset);
        form.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(form);
        setContentView(scroll);
        button("Back to chat",this::finish);
        label("MCP access").setTextSize(22);
        result = label("");
        server = new MobileMcpServer(this);
        try {
            server.start(5000,true);
            label("Device endpoint: "+server.endpoint());
            label("The device server is available while MCP access is open.");
            button("Show device client token",()->{
                TextView token=new TextView(this);
                token.setText(server.token); token.setTextIsSelectable(true);
                new AlertDialog.Builder(this).setTitle("Device client token").setView(token).setPositiveButton("Close",null).show();
            });
            client = new McpClient(server.endpoint(),server.token);
        } catch (Exception e) { result.setText("Could not start the device MCP server."); return; }
        pair = button("Connect Harness endpoint",this::pair);
        refresh = button("Use device tools",()->load(new McpClient(server.endpoint(),server.token)));
        tools = new Spinner(this);
        form.addView(tools);
        schema = label("");
        args = new EditText(this);
        args.setHint("Arguments (JSON)"); args.setText("{}"); form.addView(args);
        tools.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
            public void onNothingSelected(AdapterView<?> p){}
            public void onItemSelected(AdapterView<?> p,android.view.View v,int i,long id){
                JSONObject tool=catalog.optJSONObject(i);
                if(tool!=null) schema.setText(tool.optString("description")+"\n"+tool.optString("inputSchema"));
                args.setText("{}");
            }
        });
        run = button("Run tool",this::invoke);
        load(client);
    }
    private TextView label(String text) {
        TextView view = new TextView(this); view.setText(text); form.addView(view); return view;
    }
    private Button button(String text,Runnable action) {
        Button button = new Button(this); button.setText(text);
        button.setOnClickListener(v->action.run()); form.addView(button); return button;
    }
    private void enabled(boolean value) {
        refresh.setEnabled(value); pair.setEnabled(value); tools.setEnabled(value);
        run.setEnabled(value && catalog.length()>0);
    }
    private void load(McpClient next) {
        enabled(false);
        server.shareHarness(null);
        catalog = new JSONArray();
        tools.setAdapter(null);
        schema.setText("");
        result.setText("Connecting…");
        worker.execute(()->{
            try {
                JSONObject init=next.request("initialize",new JSONObject().put("protocolVersion","2025-11-25")
                        .put("capabilities",new JSONObject()).put("clientInfo",new JSONObject().put("name","omh-android").put("version",BuildConfig.VERSION_NAME)));
                next.initialized();
                JSONArray list=next.request("tools/list",new JSONObject()).getJSONArray("tools");
                java.util.List<String> names=new java.util.ArrayList<>();
                for(int i=0;i<list.length();i++) names.add(list.getJSONObject(i).getString("name"));
                String name=init.getJSONObject("serverInfo").getString("name");
                if (!"omh-android".equals(name) && !"omh-runtime".equals(name))
                    throw new java.io.IOException("Unexpected MCP server identity");
                runOnUiThread(()->{
                    if(closed)return;
                    if ("omh-runtime".equals(name)) server.shareHarness(next);
                    client=next; catalog=list;
                    tools.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,names));
                    result.setText("Connected to "+name); enabled(true);
                });
            } catch(Exception e){ failure("Connection failed. Verify the MCP URL and token."); }
        });
    }
    private void failure(String text) {
        runOnUiThread(()->{ if(!closed){result.setText(text);enabled(true);} });
    }
    private void invoke() {
        Object selected=tools.getSelectedItem();
        if(selected==null)return;
        JSONObject input;
        try {input=new JSONObject(args.getText().toString());}
        catch(Exception e){args.setError("Enter a JSON object.");return;}
        enabled(false);
        worker.execute(()->{
            try {
                JSONObject reply=client.request("tools/call",new JSONObject().put("name",selected.toString()).put("arguments",input));
                String text=reply.getJSONArray("content").toString(2);
                runOnUiThread(()->{if(!closed){result.setText(text);enabled(true);}});
            } catch(Exception e){ failure("Tool request failed. Check the connection and arguments."); }
        });
    }
    private void pair() {
        LinearLayout fields=new LinearLayout(this); fields.setOrientation(LinearLayout.VERTICAL);
        EditText url=new EditText(this); url.setHint("HTTPS or loopback MCP endpoint"); fields.addView(url);
        EditText token=new EditText(this); token.setHint("MCP bearer token"); token.setSaveEnabled(false);
        token.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD); fields.addView(token);
        new AlertDialog.Builder(this).setTitle("Connect Harness endpoint").setMessage("While paired, local clients with the device token can also call this Harness’s tools. Select Use device tools to disconnect.").setView(fields)
                .setNegativeButton("Cancel",null).setPositiveButton("Connect",(d,w)->{
                    try {load(new McpClient(url.getText().toString(),token.getText().toString()));}
                    catch(IllegalArgumentException e){result.setText("Enter an HTTPS or loopback URL and an MCP token.");}
                }).show();
    }
    @Override protected void onDestroy() {
        closed=true;
        worker.shutdownNow();
        if(server!=null)server.stop();
        super.onDestroy();
    }
}
