package com.openmind.harness;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.database.ContentObserver;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.graphics.Canvas;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.io.InputStream;
import java.io.IOException;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Native Android workspace. Only status and public display fields cross the Activity seam. */
final class NativeChatScreen {
    interface Actions { void command(String type, JSONObject payload); }
    private static final int BASE = 0xff100d17, PANEL = 0xff191421, RAISED = 0xff241d30,
            EDGE = 0xff362c43, INK = 0xfff3eff8, MUTED = 0xffbcb2c8, ACCENT = 0xffd5a4ff;
    static final String TAG_SCREEN = "omh.native.chat", TAG_COMPOSER = "omh.native.composer",
            TAG_COMPOSER_ORB = "omh.native.composer-orb", TAG_THINKING = "omh.native.thinking",
            TAG_REPLY = "omh.native.reply", TAG_PENDING = "omh.native.pending", TAG_OPENUI = "omh.native.openui", TAG_SIDEBAR = "omh.native.sidebar",
            TAG_SEND = "omh.native.send", TAG_NEW_CHAT = "omh.native.new-chat", TAG_PROVIDER = "omh.native.provider",
            TAG_SETTINGS = "omh.native.settings", TAG_MENU = "omh.native.menu", TAG_ATTACHMENT = "omh.native.attachment",
            TAG_SUGGESTION = "omh.native.suggestion", TAG_STARTUP = "omh.native.startup", TAG_HISTORY = "omh.native.history";
    private final Activity activity;
    private final Bitmap logo;
    private final ContentObserver animatorScaleObserver;
    private final ChromeOrb composerOrb;
    private boolean scaleAllowsMotion;
    private final Actions actions;
    private final FrameLayout root;
    private final LinearLayout layout, sidebar, main, history, attachments;
    private final ScrollView scroll;
    private final TextView title, status, startup;
    private final Button menu, picker, attachment, send, newChatButton;
    private final EditText draft;
    private final List<String> providerNames = new ArrayList<>();
    private JSONArray threads = new JSONArray();
    private int activeChat = -1, selected = -1, width = -1;
    private String lastMessages = "", lastThreads = "", lastAttachments = "", lastPartial = "", lastPhase = "";
    private int lastMessageCount;
    private boolean ready, busy, attachmentsAllowed, sidebarOpen = true;
    private LinearLayout pending;
    private TextView pendingText;
    private LinearLayout pendingRich;
    private ChromeOrb pendingOrb;
    private ChromeOrb latestOrb;

    NativeChatScreen(Activity context, Actions commands) {
        activity = context; actions = commands;
        Bitmap mark = null;
        try (InputStream bytes = context.getAssets().open("brand/openmind-harness-mark.webp")) {
            mark = BitmapFactory.decodeStream(bytes);
        } catch (IOException ignored) { /* The textual brand remains visible. */ }
        logo = mark;
        scaleAllowsMotion = currentAnimationScaleAllowsMotion();
        animatorScaleObserver = new ContentObserver(new Handler(Looper.getMainLooper())) {
            @Override public void onChange(boolean selfChange) { refreshMotionPreference(); }
        };
        root = new FrameLayout(context) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                // Apply the phone/tablet breakpoint before child views are measured.
                // Requesting a new fixed width from onSizeChanged can leave a rotated
                // tablet laid out using the preceding, wider workspace constraints.
                if (MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED) {
                    int measured = MeasureSpec.getSize(widthSpec);
                    if (measured != width) { width = measured; adaptWidth(); }
                }
                super.onMeasure(widthSpec, heightSpec);
            }

            @Override protected void onAttachedToWindow() {
                super.onAttachedToWindow();
                activity.getContentResolver().registerContentObserver(
                        Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, animatorScaleObserver);
                refreshMotionPreference();
            }

            @Override protected void onDetachedFromWindow() {
                activity.getContentResolver().unregisterContentObserver(animatorScaleObserver);
                super.onDetachedFromWindow();
            }
        };
        root.setTag(TAG_SCREEN);
        root.setBackground(new PurpleStage());
        layout = column();
        layout.setOrientation(LinearLayout.HORIZONTAL);
        root.addView(layout, new FrameLayout.LayoutParams(-1, -1));

        sidebar = column();
        sidebar.setTag(TAG_SIDEBAR);
        sidebar.setBackgroundColor(0xff120e1a);
        sidebar.setPadding(dp(12), dp(12), dp(12), dp(12));
        layout.addView(sidebar, new LinearLayout.LayoutParams(dp(240), -1));
        sidebar.setVisibility(View.GONE);

        FrameLayout stage = new FrameLayout(context) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                super.onMeasure(widthSpec, heightSpec);
                View workspace = getChildAt(0);
                if (workspace == null || workspace.getVisibility() == View.GONE) return;
                int fitted = workspaceWidth(getMeasuredWidth(), dp(950));
                if (workspace.getMeasuredWidth() != fitted) {
                    workspace.measure(MeasureSpec.makeMeasureSpec(fitted, MeasureSpec.EXACTLY),
                            MeasureSpec.makeMeasureSpec(getMeasuredHeight(), MeasureSpec.EXACTLY));
                }
            }
        };
        layout.addView(stage, new LinearLayout.LayoutParams(0, -1, 1));
        main = column();
        stage.addView(main, new FrameLayout.LayoutParams(-1, -1, Gravity.TOP | Gravity.CENTER_HORIZONTAL));

        LinearLayout header = row();
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(0xf2120e1a);
        header.setPaddingRelative(dp(5), 0, dp(5), 0);
        main.addView(header, new LinearLayout.LayoutParams(-1, dp(56)));
        menu = button("Menu", false, () -> {
            if (isWide()) { sidebarOpen = !sidebarOpen; adaptWidth(); }
            else showMenu();
        });
        menu.setContentDescription("Navigation menu");
        menu.setTag(TAG_MENU);
        header.addView(menu);
        if (logo != null) header.addView(brand(), new LinearLayout.LayoutParams(dp(28), dp(28)));
        title = label("OMH", 15, INK);
        title.setTypeface(null, Typeface.BOLD);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        picker = button("Provider", false, this::showProviders);
        picker.setSingleLine(true); picker.setEllipsize(TextUtils.TruncateAt.END);
        picker.setMaxWidth(dp(154)); picker.setTag(TAG_PROVIDER);
        header.addView(picker, new LinearLayout.LayoutParams(-2, dp(48)));
        Button settings = button("Settings", false, () -> fire("settings"));
        settings.setTag(TAG_SETTINGS);
        header.addView(settings, new LinearLayout.LayoutParams(-2, dp(48)));
        newChatButton = button("+", false, () -> fire("newChat"));
        newChatButton.setTag(TAG_NEW_CHAT); newChatButton.setContentDescription("New chat");
        header.addView(newChatButton, new LinearLayout.LayoutParams(-2, dp(48)));

        scroll = new ScrollView(context);
        scroll.setFillViewport(true); scroll.setClipToPadding(false);
        main.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        history = column();
        history.setTag(TAG_HISTORY);
        history.setPaddingRelative(dp(14), dp(16), dp(14), dp(12));
        scroll.addView(history, new ScrollView.LayoutParams(-1, -2));

        status = label("", 14, MUTED);
        status.setPaddingRelative(dp(14), dp(2), dp(14), dp(3));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setVisibility(View.GONE);
        main.addView(status, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout composer = column();
        composer.setBackground(surface(PANEL, EDGE, 16));
        composer.setPaddingRelative(dp(6), dp(3), dp(6), dp(3));
        LinearLayout.LayoutParams composerSize = new LinearLayout.LayoutParams(-1, -2);
        composerSize.setMargins(dp(8), dp(5), dp(8), dp(9));
        main.addView(composer, composerSize);
        HorizontalScrollView attachmentScroll = new HorizontalScrollView(context);
        attachmentScroll.setHorizontalScrollBarEnabled(false);
        attachments = row(); attachments.setGravity(Gravity.CENTER_VERTICAL);
        attachmentScroll.addView(attachments);
        composer.addView(attachmentScroll);

        LinearLayout composeRow = row();
        composeRow.setGravity(Gravity.CENTER_VERTICAL);
        composer.addView(composeRow, new LinearLayout.LayoutParams(-1, -2));
        composerOrb = new ChromeOrb(context, false, () -> scaleAllowsMotion);
        composerOrb.setTag(TAG_COMPOSER_ORB);
        composerOrb.motion(true);
        composeRow.addView(composerOrb, new LinearLayout.LayoutParams(dp(36), dp(36)));
        draft = new EditText(context);
        draft.setTag(TAG_COMPOSER); draft.setTextSize(15); draft.setTextColor(INK); draft.setHintTextColor(MUTED);
        draft.setHint("Message OpenMind Harness…"); draft.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        draft.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        draft.setMaxLines(4); draft.setMinHeight(dp(48));
        draft.setFilters(new InputFilter[]{new InputFilter.LengthFilter(10000)});
        draft.setPaddingRelative(dp(6), dp(10), dp(4), dp(10));
        composeRow.addView(draft, new LinearLayout.LayoutParams(0, -2, 1));
        attachment = button("+", false, () -> fire("pickAttachment"));
        attachment.setContentDescription("Attach a file"); attachment.setTag(TAG_ATTACHMENT);
        composeRow.addView(attachment);
        send = button("Send", true, this::sendOrStop);
        send.setTag(TAG_SEND);
        composeRow.addView(send, new LinearLayout.LayoutParams(-2, dp(48)));
        draft.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { refreshControls(); }
            @Override public void afterTextChanged(Editable editable) {}
        });

        startup = label("OpenMind Harness\n› Restoring local workspace…", 15, INK);
        startup.setTag(TAG_STARTUP); startup.setTypeface(Typeface.MONOSPACE);
        startup.setPaddingRelative(dp(16), dp(13), dp(16), dp(13));
        startup.setBackground(surface(PANEL, EDGE, 12));
        startup.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        FrameLayout.LayoutParams boot = new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER);
        boot.setMargins(dp(16), dp(16), dp(16), dp(16));
        root.addView(startup, boot);
        layout.setVisibility(View.INVISIBLE);
    }

    View view() { return root; }

    void render(JSONObject state) {
        boolean wasBusy = busy;
        busy = state.optBoolean("busy");
        attachmentsAllowed = state.optBoolean("attachmentsAllowed");
        ready = true;
        if (startup.getVisibility() == View.VISIBLE) {
            startup.setVisibility(View.GONE);
            layout.setVisibility(View.VISIBLE);
        }
        JSONArray models = state.optJSONArray("providers");
        providerNames.clear();
        if (models != null) for (int i = 0; i < models.length(); i++) providerNames.add(models.optString(i));
        selected = state.optInt("selected", -1);
        CharSequence modelLabel = selected >= 0 && selected < providerNames.size() ? providerNames.get(selected) : "Provider";
        if (!TextUtils.equals(picker.getText(), modelLabel)) picker.setText(modelLabel);
        picker.setContentDescription("Provider: " + modelLabel);

        int chatIndex = state.optInt("activeChat");
        String phase = state.optString("phase", busy ? "waiting" : "idle");
        String nextPartial = state.optString("partial", "");
        JSONArray next = state.optJSONArray("messages");
        if (next == null) next = new JSONArray();
        String messages = next.toString();
        boolean differentChat = chatIndex != activeChat;
        boolean changed = differentChat || !lastMessages.equals(messages);
        boolean follow = differentChat || scroll.getChildAt(0).getBottom() <= scroll.getScrollY() + scroll.getHeight() + dp(28);
        if (changed) {
            activeChat = chatIndex;
            showHistory(next, !differentChat && next.length() > lastMessageCount
                    && (wasBusy || "completed".equals(phase)), busy);
            lastMessages = messages;
            lastMessageCount = next.length();
        }
        if (busy && pending == null) showPending();
        if (!busy && pending != null) {
            history.removeView(pending);
            pending = null; pendingText = null; pendingRich = null; pendingOrb = null;
        }
        boolean partialChanged = !nextPartial.equals(lastPartial);
        if (pendingText != null && (partialChanged || changed || !wasBusy || !phase.equals(lastPhase))) {
            showPendingBody(nextPartial);
            pendingOrb.setTag(nextPartial.isEmpty() ? TAG_THINKING : TAG_REPLY);
            pendingOrb.setPulse(nextPartial.isEmpty());
        }
        lastPartial = nextPartial;
        lastPhase = phase;
        JSONArray topics = state.optJSONArray("chats");
        threads = topics == null ? new JSONArray() : topics;
        String serializedThreads = threads.toString();
        if (differentChat || !lastThreads.equals(serializedThreads) || busy != wasBusy) {
            lastThreads = serializedThreads;
            refreshSidebar();
        }
        updateAttachments(state.optJSONArray("attachments"));
        if (state.optBoolean("clearDraft")) draft.setText("");
        String notice = state.optString("status", "");
        if (!TextUtils.equals(status.getText(), notice)) status.setText(notice);
        status.setVisibility(notice.isEmpty() ? View.GONE : View.VISIBLE);
        refreshControls();
        if (follow && (changed || partialChanged || wasBusy != busy)) scroll.post(() -> scroll.scrollTo(0, history.getBottom()));
    }

    private void refreshControls() {
        picker.setEnabled(ready && !busy && !providerNames.isEmpty());
        attachment.setEnabled(ready && !busy && attachmentsAllowed);
        attachment.setAlpha(attachment.isEnabled() ? 1f : .48f);
        if (attachmentsAllowed) attachment.setContentDescription("Attach a file");
        else attachment.setContentDescription("Attachments unavailable for the current workspace state");
        newChatButton.setEnabled(ready && !busy);
        send.setEnabled(ready && (busy || !draft.getText().toString().trim().isEmpty() || attachments.getChildCount() > 0));
        send.setAlpha(send.isEnabled() ? 1f : .48f);
        String caption = busy ? "Stop" : "Send";
        if (!TextUtils.equals(send.getText(), caption)) send.setText(caption);
    }

    private void sendOrStop() {
        if (busy) fire("stop");
        else if (send.isEnabled()) {
            JSONObject arg = new JSONObject();
            try { arg.put("text", draft.getText().toString()); } catch (JSONException impossible) { return; }
            actions.command("send", arg);
        }
    }
    private void updateAttachments(JSONArray files) {
        String next = files == null ? "" : files.toString();
        if (next.equals(lastAttachments)) return;
        lastAttachments = next;
        attachments.removeAllViews();
        if (files == null) return;
        for (int i = 0; i < files.length() && i < 8; i++) {
            final int index = i;
            JSONObject file = files.optJSONObject(i);
            String name = file == null ? files.optString(i, "Text file") : file.optString("name", "Text file");
            Button chip = button(name + "  ×", false, () -> fire("removeAttachment", index));
            chip.setSingleLine(); chip.setMaxWidth(dp(200)); chip.setEllipsize(TextUtils.TruncateAt.END);
            chip.setContentDescription("Remove attachment " + name);
            attachments.addView(chip);
        }
    }

    private void showHistory(JSONArray messages, boolean settle, boolean loading) {
        history.removeAllViews();
        pending = null; pendingText = null; pendingRich = null; pendingOrb = null; latestOrb = null;
        if (messages.length() == 0 && !loading) { showWelcome(); return; }
        int newestAssistant = -1;
        for (int i = messages.length() - 1; i >= 0; i--) {
            JSONObject m = messages.optJSONObject(i);
            if (m != null && "assistant".equals(m.optString("role"))) { newestAssistant = i; break; }
        }
        int start = Math.max(0, messages.length() - 100);
        if (start > 0) history.addView(label("Showing the latest 100 messages in this chat.", 13, MUTED));
        for (int i = start; i < messages.length(); i++) {
            JSONObject message = messages.optJSONObject(i);
            if (message == null) continue;
            String content = message.optString("content", "");
            boolean assistant = "assistant".equals(message.optString("role"));
            if (!assistant) {
                TextView user = label(content, 15, INK);
                user.setTextIsSelectable(true);
                user.setPaddingRelative(dp(12), dp(9), dp(12), dp(9));
                user.setBackground(surface(PANEL, EDGE, 13));
                user.setMaxWidth(dp(520));
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
                p.gravity = Gravity.END; p.bottomMargin = dp(10);
                history.addView(user, p);
                continue;
            }
            LinearLayout card = column();
            ChromeOrb orb = addAssistantByline(card);
            if (i == newestAssistant) { latestOrb = orb; latestOrb.motion(true); if (settle) latestOrb.settle(); }
            List<NativeOpenUI.Block> blocks = message.optBoolean("incomplete") ? null : NativeOpenUI.read(content);
            if (blocks == null) {
                TextView body = label(content, 15, INK);
                body.setTextIsSelectable(true);
                addText(card, body, 5);
            } else addCard(card, blocks);
            if (message.optBoolean("incomplete")) addText(card, label("Incomplete reply", 12, MUTED), 4);
            addText(history, card, 8);
        }
    }

    private ChromeOrb addAssistantByline(LinearLayout target) {
        LinearLayout byline = row(); byline.setGravity(Gravity.CENTER_VERTICAL);
        ChromeOrb orb = new ChromeOrb(activity, true, () -> scaleAllowsMotion); orb.setTag(TAG_REPLY);
        byline.addView(orb, new LinearLayout.LayoutParams(dp(32), dp(32)));
        TextView name = label("ASSISTANT", 11, MUTED);
        name.setLetterSpacing(.10f); name.setPaddingRelative(dp(7), 0, 0, 0);
        byline.addView(name);
        target.addView(byline);
        return orb;
    }

    private void showPending() {
        pending = column();
        pending.setTag(TAG_PENDING);
        pendingOrb = addAssistantByline(pending);
        pendingOrb.motion(true); pendingOrb.setPulse(true); pendingOrb.setTag(TAG_THINKING);
        pendingText = label("Thinking…", 15, MUTED);
        pendingText.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        addText(pending, pendingText, 6);
        pendingRich = column();
        pendingRich.setVisibility(View.GONE);
        pending.addView(pendingRich, new LinearLayout.LayoutParams(-1, -2));
        addText(history, pending, 10);
    }

    /** A pending card uses the same bounded, read-only parse as a finished reply.
     * No truncation, auto-closing or reuse of an older preview after an invalid suffix. */
    private void showPendingBody(String partial) {
        List<NativeOpenUI.Block> blocks = partial.isEmpty() ? null : NativeOpenUI.read(partial);
        pendingRich.removeAllViews();
        if (blocks != null) {
            pendingText.setVisibility(View.GONE);
            addCard(pendingRich, blocks);
            pendingRich.setVisibility(View.VISIBLE);
        } else {
            pendingRich.setVisibility(View.GONE);
            pendingText.setText(partial.isEmpty() ? "Thinking…" : partial);
            pendingText.setTextColor(partial.isEmpty() ? MUTED : INK);
            pendingText.setAccessibilityLiveRegion(partial.isEmpty()
                    ? View.ACCESSIBILITY_LIVE_REGION_POLITE : View.ACCESSIBILITY_LIVE_REGION_NONE);
            pendingText.setVisibility(View.VISIBLE);
        }
    }

    private void addCard(LinearLayout target, List<NativeOpenUI.Block> blocks) {
        LinearLayout rich = column();
        rich.setTag(TAG_OPENUI);
        rich.setPaddingRelative(dp(13), dp(8), dp(13), dp(12));
        rich.setBackground(surface(PANEL, EDGE, 13));
        for (NativeOpenUI.Block block : blocks) {
            if (block instanceof NativeOpenUI.Line) {
                NativeOpenUI.Line line = (NativeOpenUI.Line) block;
                boolean heading = line.style == NativeOpenUI.Style.HEADING;
                TextView text = label(line.text, heading ? 18 : line.style == NativeOpenUI.Style.CAPTION ? 13 : 15,
                        line.style == NativeOpenUI.Style.CAPTION ? MUTED : INK);
                if (heading) { text.setTypeface(null, Typeface.BOLD); if (android.os.Build.VERSION.SDK_INT >= 28) text.setAccessibilityHeading(true); }
                text.setTextIsSelectable(true);
                addText(rich, text, 7);
            } else if (block instanceof NativeOpenUI.Table) {
                NativeOpenUI.Table table = (NativeOpenUI.Table) block;
                HorizontalScrollView scrollTable = new HorizontalScrollView(activity);
                scrollTable.setContentDescription("OpenUI table, " + table.headers.size() + " columns");
                LinearLayout cells = column();
                cells.addView(tableRow(table.headers, true));
                for (List<String> row : table.rows) cells.addView(tableRow(row, false));
                scrollTable.addView(cells, new HorizontalScrollView.LayoutParams(-2, -2));
                addText(rich, scrollTable, 10);
            }
        }
        addText(target, rich, 5);
    }

    private LinearLayout tableRow(List<String> values, boolean heading) {
        LinearLayout cells = row();
        cells.setBackgroundColor(heading ? RAISED : PANEL);
        for (String v : values) {
            TextView cell = label(v, heading ? 13 : 14, heading ? ACCENT : INK);
            if (heading) { cell.setTypeface(null, Typeface.BOLD); if (android.os.Build.VERSION.SDK_INT >= 28) cell.setAccessibilityHeading(true); }
            cell.setTextIsSelectable(true);
            cell.setPaddingRelative(dp(8), dp(5), dp(8), dp(5));
            cells.addView(cell, new LinearLayout.LayoutParams(dp(132), -2));
        }
        return cells;
    }

    private void showWelcome() {
        LinearLayout intro = column(); intro.setGravity(Gravity.CENTER_HORIZONTAL);
        intro.setPaddingRelative(dp(6), dp(22), dp(6), dp(8));
        if (logo != null) intro.addView(brand(), new LinearLayout.LayoutParams(dp(72), dp(72)));
        TextView welcome = label("What can I help you build?", 26, INK);
        welcome.setGravity(Gravity.CENTER); welcome.setTypeface(null, Typeface.BOLD);
        if (android.os.Build.VERSION.SDK_INT >= 28) welcome.setAccessibilityHeading(true);
        intro.addView(welcome);
        TextView subtitle = label("Start a conversation with your chosen AI model.", 15, MUTED);
        subtitle.setGravity(Gravity.CENTER); addText(intro, subtitle, 6);
        for (String prompt : new String[]{"Plan a project", "Review some code", "Explain a concept"}) {
            Button suggestion = button(prompt + "  ↗", false, () -> {
                draft.setText(prompt); draft.setSelection(draft.length()); draft.requestFocus();
            });
            suggestion.setContentDescription(prompt); suggestion.setTag(TAG_SUGGESTION);
            intro.addView(suggestion);
        }
        history.addView(intro, new LinearLayout.LayoutParams(-1, -2));
    }

    private boolean isWide() { return width >= dp(700); }
    private void adaptWidth() {
        if (sidebar == null || main == null) return;
        boolean wide = isWide();
        sidebar.setVisibility(wide && sidebarOpen ? View.VISIBLE : View.GONE);
        title.setText(wide ? "OpenMind Harness" : "OMH");
        picker.setMaxWidth(dp(width < dp(370) ? 114 : 154));
        menu.setContentDescription(!wide ? "Navigation menu" : sidebarOpen ? "Hide sidebar" : "Show sidebar");
    }

    static int workspaceWidth(int stageWidth, int cap) { return Math.min(stageWidth, cap); }

    private boolean currentAnimationScaleAllowsMotion() {
        // Read the actual setting in addition to framework animation availability.
        // A setting change must redraw the Canvas orb even if animation is now paused.
        return Settings.Global.getFloat(activity.getContentResolver(),
                Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f;
    }

    private void refreshMotionPreference() {
        scaleAllowsMotion = currentAnimationScaleAllowsMotion();
        composerOrb.invalidate();
        if (latestOrb != null) latestOrb.invalidate();
        if (pendingOrb != null) pendingOrb.invalidate();
    }

    static boolean motionDrawMatches(View value, boolean expectedAnimated) {
        if (!(value instanceof ChromeOrb)) return false;
        ChromeOrb orb = (ChromeOrb) value;
        return orb.drawSerial > 0 && orb.lastDrawWasAnimated == expectedAnimated;
    }

    static long motionDrawSerial(View value) {
        return value instanceof ChromeOrb ? ((ChromeOrb) value).drawSerial : -1;
    }
    private List<String> threadNames() {
        List<String> result = new ArrayList<>();
        for (int i = 0; i < threads.length(); i++) {
            String name = threads.optString(i);
            result.add(name.isEmpty() ? "Untitled chat" : name);
        }
        return result;
    }
    private void refreshSidebar() {
        sidebar.removeAllViews();
        TextView brand = label("OpenMind Harness", 16, INK);
        brand.setTypeface(null, Typeface.BOLD);
        addText(sidebar, brand, 5);
        Button newChat = button("+ New chat", true, () -> fire("newChat"));
        newChat.setEnabled(!busy); addText(sidebar, newChat, 12);
        addText(sidebar, button("Check runtime", false, () -> fire("runtime")), 4);
        addText(sidebar, button("Settings", false, () -> fire("settings")), 4);
        List<String> names = threadNames();
        if (names.isEmpty()) return;
        addText(sidebar, label("Recent chats", 13, MUTED), 9);
        ScrollView recent = new ScrollView(activity);
        LinearLayout choices = column();
        for (int i = 0; i < names.size(); i++) {
            final int index = i;
            Button item = button(names.get(i), index == activeChat, () -> fire("chat", index));
            item.setEnabled(!busy);
            item.setSingleLine(); item.setEllipsize(TextUtils.TruncateAt.END);
            addText(choices, item, 2);
        }
        recent.addView(choices); sideBarRemaining(recent);
    }
    private void sideBarRemaining(View child) { sidebar.addView(child, new LinearLayout.LayoutParams(-1, 0, 1)); }
    private void showMenu() {
        List<String> choices = new ArrayList<>();
        choices.add("+ New chat"); choices.add("Check runtime"); choices.add("Settings");
        if (!busy) choices.addAll(threadNames());
        new AlertDialog.Builder(activity).setTitle("Chat navigation")
                .setItems(choices.toArray(new String[0]), (dialog, which) -> {
                    if (which == 0 && !busy) fire("newChat");
                    else if (which == 1) fire("runtime");
                    else if (which == 2) fire("settings");
                    else if (which > 2 && !busy) fire("chat", which - 3);
                }).setNegativeButton("Close", null).show();
    }
    private void showProviders() {
        if (busy || providerNames.isEmpty()) return;
        new AlertDialog.Builder(activity).setTitle("Model provider")
                .setSingleChoiceItems(providerNames.toArray(new String[0]), selected,
                        (dialog, item) -> { dialog.dismiss(); fire("provider", item); })
                .setNegativeButton("Cancel", null).show();
    }
    private void fire(String type) { actions.command(type, new JSONObject()); }
    private void fire(String type, int index) {
        try { actions.command(type, new JSONObject().put("index", index)); }
        catch (JSONException impossible) { /* Integer values always serialize. */ }
    }
    private ImageView brand() {
        ImageView icon = new ImageView(activity);
        icon.setImageBitmap(logo); icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return icon;
    }
    private LinearLayout column() { LinearLayout v = new LinearLayout(activity); v.setOrientation(LinearLayout.VERTICAL); return v; }
    private LinearLayout row() { LinearLayout v = new LinearLayout(activity); v.setOrientation(LinearLayout.HORIZONTAL); return v; }
    private int dp(float value) { return Math.round(activity.getResources().getDisplayMetrics().density * value); }
    private TextView label(String words, float size, int color) {
        TextView v = new TextView(activity); v.setText(words); v.setTextSize(size); v.setTextColor(color);
        if (android.os.Build.VERSION.SDK_INT >= 29) v.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE);
        return v;
    }
    private Button button(String name, boolean primary, Runnable action) {
        Button b = new Button(activity);
        b.setAllCaps(false); b.setText(name); b.setTextColor(primary ? 0xff20122c : INK);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33d5a4ff),
                surface(primary ? ACCENT : RAISED, primary ? ACCENT : EDGE, 10), null));
        b.setStateListAnimator(null); b.setMinWidth(dp(48)); b.setMinimumWidth(dp(48));
        b.setMinHeight(dp(48)); b.setMinimumHeight(dp(48));
        b.setPaddingRelative(dp(8), 0, dp(8), 0);
        b.setOnClickListener(v -> action.run());
        return b;
    }
    private void addText(LinearLayout host, View v, int top) {
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-1, -2);
        size.topMargin = dp(top); host.addView(v, size);
    }
    private GradientDrawable surface(int fill, int line, int rounding) {
        GradientDrawable d = new GradientDrawable(); d.setColor(fill);
        d.setCornerRadius(dp(rounding)); d.setStroke(dp(1), line); return d;
    }

    /** Deterministic, screen-scaled chrome with no GPU, sensor or network dependency. */
    static final class ChromeOrb extends View {
        final boolean purple;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private static final int[] PURPLE = {0xff240a46,0xffcb73ff,0xff6924c9,0xfffbe5ff,0xffa837f4,0xff260842,0xffe88aff,0xff240a46};
        private static final int[] SILVER = {0xff08090e,0xff2a303a,0xff07080b,0xffb4bccb,0xff181c25,0xff030405,0xff798397,0xff08090e};
        private final BooleanSupplier scaleAllowsMotion;
        private boolean moving, pulse, lastDrawWasAnimated;
        private long settleStart = -1, drawSerial;
        private float radius;
        private SweepGradient chrome;
        private RadialGradient shadow;
        ChromeOrb(Activity context, boolean tint, BooleanSupplier motionPreference) {
            super(context);
            purple = tint;
            scaleAllowsMotion = motionPreference;
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
        void motion(boolean enabled) { moving = enabled; invalidate(); }
        void setPulse(boolean enabled) { pulse = enabled; invalidate(); }
        void settle() {
            if (scaleAllowsMotion.getAsBoolean() && ValueAnimator.areAnimatorsEnabled())
                settleStart = android.os.SystemClock.uptimeMillis();
            invalidate();
        }
        @Override protected void onWindowVisibilityChanged(int visibility) { super.onWindowVisibilityChanged(visibility); invalidate(); }
        @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
            super.onSizeChanged(w,h,oldW,oldH);
            radius = Math.min(w,h) * .40f;
            if (radius > 0) {
                chrome = new SweepGradient(w * .5f, h * .5f, purple ? PURPLE : SILVER, null);
                shadow = new RadialGradient(w * .5f, h * .5f, radius, new int[]{0x00ffffff, 0x00ffffff, 0x99000000},
                        new float[]{0,.60f,1}, Shader.TileMode.CLAMP);
            }
        }
        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float r = radius;
            if (r <= 0) return;
            float x = getWidth() * .5f, y = getHeight() * .5f;
            long now = android.os.SystemClock.uptimeMillis();
            boolean animate = moving && scaleAllowsMotion.getAsBoolean() && ValueAnimator.areAnimatorsEnabled()
                    && isShown() && getWindowVisibility() == VISIBLE;
            long period = purple ? (pulse ? 1900 : 5200) : 3800;
            float angle = animate ? (now % period) * 360f / period : 36;
            if (animate && settleStart >= 0) {
                float ease = Math.max(0, 1 - (now - settleStart) / 530f);
                r *= 1 + ease * .12f;
            }
            paint.setShader(chrome);
            canvas.save(); canvas.rotate(angle, x, y); canvas.drawCircle(x, y, r, paint); canvas.restore();
            paint.setShader(shadow);
            canvas.drawCircle(x, y, r, paint);
            paint.setShader(null); paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(1);
            paint.setColor(purple ? 0x99dc8cff : 0x88b4bccb); canvas.drawCircle(x, y, r, paint);
            paint.setStyle(Paint.Style.FILL);
            lastDrawWasAnimated = animate;
            drawSerial++;
            if (animate) postInvalidateDelayed(32);
        }
    }

    private static final class PurpleStage extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        @Override public void draw(Canvas c) {
            int w = getBounds().width(), h = getBounds().height();
            if (w == 0 || h == 0) return;
            paint.setShader(new LinearGradient(0, 0, w, h, BASE, PANEL, Shader.TileMode.CLAMP));
            c.drawRect(getBounds(), paint);
            c.save(); c.scale(w, h);
            paint.setShader(new RadialGradient(.92f, .21f, .72f,
                    new int[]{0x8844245b,0x6644245b,0x00aa61df,0x339753d7,0x0044245b},
                    new float[]{0,.59f,.71f,.73f,1}, Shader.TileMode.CLAMP));
            c.drawRect(0,0,1,1,paint);
            paint.setShader(new RadialGradient(.08f, .78f, .78f,
                    new int[]{0xa4302047,0x70302047,0x007e42c4,0x307e42c4,0x00302047},
                    new float[]{0,.57f,.71f,.74f,1}, Shader.TileMode.CLAMP));
            c.drawRect(0,0,1,1,paint); c.restore(); paint.setShader(null);
        }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter colorFilter) { paint.setColorFilter(colorFilter); }
        @Override public int getOpacity() { return PixelFormat.OPAQUE; }
    }
}
