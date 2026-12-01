package dev.pocketcodex.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.text.style.TypefaceSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static dev.pocketcodex.android.HostConnection.json;

public final class MainActivity extends Activity {
    private static final int BG = 0xff121117;
    private static final int PANEL = 0xff1d1b25;
    private static final int EDGE = 0xff34313f;
    private static final int TEXT = 0xfff5f2f9;
    private static final int MUTED = 0xffaaa5b8;
    private static final int ACCENT = 0xffc9f4a0;
    private static final int INK = 0xff172215;
    private static final int WARN = 0xffffb9a8;
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final String USB_ADDRESS = "ws://127.0.0.1:8765";
    private static final Pattern CODE = Pattern.compile("(?m)^```[^\\n]*\\n([\\s\\S]*?)^```[ \\t]*$");

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Map<SessionStore.Message, TextView> visibleMessages = new IdentityHashMap<>();
    private final Set<SessionStore.Message> dirtyMessages = new HashSet<>();
    private SharedPreferences preferences;
    private SessionStore store;
    private SessionStore.Session session;
    private HostConnection.Pairing pairing;
    private HostConnection host;
    private boolean ready;
    private String loadedThread = "";
    private String status;
    private String errorText;
    private Run run;
    private ScrollView scroll;
    private LinearLayout transcript;
    private TextView connectionBadge;
    private TextView activityLabel;
    private EditText prompt;
    private ButtonIcon send;
    private AlertDialog connectionDialog;
    private Consumer<String> pairingFailed;
    private boolean renderScheduled;

    private static final class Run {
        final SessionStore.Session session;
        final String prompt;
        final Map<String, SessionStore.Message> replies = new HashMap<>();
        String turnId = "";
        boolean submitted;
        boolean stopping;
        boolean interruptSent;

        Run(SessionStore.Session session, String prompt) {
            this.session = session;
            this.prompt = prompt;
        }
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        preferences = getSharedPreferences("pocket", MODE_PRIVATE);
        store = new SessionStore(preferences);
        try {
            if (!preferences.getBoolean("demo", true)) pairing = HostConnection.Pairing.load(preferences);
        } catch (Exception failure) {
            errorText = "Pairing could not be restored. Connect your computer again.";
        }
        session = store.last(scope());
        buildScreen();
        if (state != null) prompt.setText(state.getString("draft", ""));
        if (pairing != null) openHost(pairing, null);
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString("draft", prompt.getText().toString());
        super.onSaveInstanceState(state);
    }

    @Override protected void onStop() {
        store.save(session);
        super.onStop();
    }

    @Override protected void onDestroy() {
        if (host != null) host.shutdown();
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private String scope() {
        return pairing == null ? SessionStore.DEMO_SCOPE : pairing.scope();
    }

    private void buildScreen() {
        LinearLayout root = column();
        root.setBackgroundColor(BG);
        root.setFocusableInTouchMode(true);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                var area = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                view.setPadding(area.left, area.top, area.right, area.bottom);
                return insets;
            });
        }

        LinearLayout toolbar = row();
        toolbar.setPadding(dp(18), dp(11), dp(10), dp(10));
        ButtonIcon logo = new ButtonIcon("terminal", INK, ACCENT, null);
        toolbar.addView(logo, new LinearLayout.LayoutParams(dp(38), dp(38)));
        TextView name = label("Codex Pocket", 18, TEXT, true);
        LinearLayout.LayoutParams nameSize = new LinearLayout.LayoutParams(0, WRAP, 1);
        nameSize.leftMargin = dp(10);
        toolbar.addView(name, nameSize);
        toolbar.addView(button("history", "Session history", v -> showHistory()), buttonSize());
        toolbar.addView(button("plus", "New session", v -> newSession()), buttonSize());
        toolbar.addView(button("settings", "Connection settings", v -> showConnection()), buttonSize());
        root.addView(toolbar, new LinearLayout.LayoutParams(MATCH, WRAP));

        LinearLayout meta = row();
        meta.setPadding(dp(19), dp(3), dp(19), dp(12));
        connectionBadge = label("", 12, ACCENT, true);
        connectionBadge.setMinHeight(dp(36));
        connectionBadge.setGravity(Gravity.CENTER);
        connectionBadge.setPadding(dp(12), 0, dp(12), 0);
        connectionBadge.setOnClickListener(v -> showConnection());
        meta.addView(connectionBadge, new LinearLayout.LayoutParams(WRAP, WRAP));
        activityLabel = label("", 12, MUTED, false);
        activityLabel.setMaxLines(2);
        activityLabel.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        LinearLayout.LayoutParams activitySize = new LinearLayout.LayoutParams(0, WRAP, 1);
        activitySize.leftMargin = dp(11);
        meta.addView(activityLabel, activitySize);
        root.addView(meta, new LinearLayout.LayoutParams(MATCH, WRAP));
        View line = new View(this);
        line.setBackgroundColor(EDGE);
        root.addView(line, new LinearLayout.LayoutParams(MATCH, dp(1)));

        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setPadding(dp(18), dp(11), dp(18), dp(14));
        scroll.setVerticalScrollBarEnabled(false);
        transcript = column();
        scroll.addView(transcript, new ScrollView.LayoutParams(MATCH, WRAP));
        root.addView(scroll, new LinearLayout.LayoutParams(MATCH, 0, 1));

        LinearLayout composer = row();
        composer.setGravity(Gravity.BOTTOM);
        composer.setBackground(surface(PANEL, EDGE, 20));
        composer.setPadding(dp(13), dp(5), dp(7), dp(5));
        prompt = new EditText(this);
        prompt.setTextSize(16);
        prompt.setTextColor(TEXT);
        prompt.setHintTextColor(MUTED);
        prompt.setHint("Ask Codex about your code");
        prompt.setBackgroundColor(Color.TRANSPARENT);
        prompt.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        prompt.setFilters(new InputFilter[]{new InputFilter.LengthFilter(16000)});
        prompt.setMinHeight(dp(48));
        prompt.setMaxLines(5);
        prompt.setGravity(Gravity.CENTER_VERTICAL);
        prompt.setPadding(dp(2), dp(8), dp(10), dp(8));
        composer.addView(prompt, new LinearLayout.LayoutParams(0, WRAP, 1));
        send = new ButtonIcon("send", INK, ACCENT, "Send prompt");
        send.setOnClickListener(v -> {
            if (run == null) sendPrompt();
            else stopRun();
        });
        LinearLayout.LayoutParams sendSize = new LinearLayout.LayoutParams(dp(47), dp(47));
        sendSize.bottomMargin = dp(1);
        composer.addView(send, sendSize);
        LinearLayout.LayoutParams composerSize = new LinearLayout.LayoutParams(MATCH, WRAP);
        composerSize.setMargins(dp(15), 0, dp(15), dp(12));
        root.addView(composer, composerSize);
        setContentView(root);
        renderTranscript();
        updateStatus();
    }

    private void renderTranscript() {
        transcript.removeAllViews();
        visibleMessages.clear();
        if (session.messages.isEmpty()) {
            showWelcome();
        } else {
            transcript.setGravity(Gravity.TOP);
            for (SessionStore.Message message : session.messages) renderMessage(message);
            scrollDown();
        }
    }

    private void showWelcome() {
        transcript.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout card = column();
        card.setPadding(dp(8), dp(16), dp(8), dp(20));
        transcript.addView(card, new LinearLayout.LayoutParams(MATCH, WRAP));

        ButtonIcon hero = new ButtonIcon("terminal", ACCENT, 0xff2a3725, null);
        card.addView(hero, new LinearLayout.LayoutParams(dp(64), dp(64)));
        TextView heading = label("What are we\nbuilding?", 39, TEXT, true);
        heading.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        heading.setLineSpacing(dp(1), 1f);
        addWithTop(card, heading, 17);
        TextView intro = label(session.demo()
                ? "Try a sample coding session, or connect your computer to work on a real project."
                : "Send a task to Codex in the workspace running on your computer.", 15, MUTED, false);
        intro.setLineSpacing(dp(3), 1f);
        addWithTop(card, intro, 10);

        addWithTop(card, suggestion("Explain this project", "Map out this project and explain how its main pieces fit together."), 24);
        addWithTop(card, suggestion("Plan a bug fix", "Identify likely causes of a bug and propose a focused fix with a regression test."), 7);
        addWithTop(card, suggestion("Review for regressions", "Review the current changes and call out likely regressions."), 7);
    }

    private View suggestion(String title, String text) {
        LinearLayout option = row();
        option.setMinimumHeight(dp(47));
        option.setBackground(ripple(PANEL, EDGE, 13));
        option.setPadding(dp(13), dp(6), dp(10), dp(6));
        TextView caption = label(title, 14, TEXT, true);
        option.addView(caption, new LinearLayout.LayoutParams(0, WRAP, 1));
        ButtonIcon arrow = new ButtonIcon("diagonal", ACCENT, Color.TRANSPARENT, null);
        option.addView(arrow, new LinearLayout.LayoutParams(dp(29), dp(29)));
        option.setFocusable(true);
        option.setOnClickListener(v -> {
            prompt.setText(text);
            prompt.setSelection(text.length());
            prompt.requestFocus();
        });
        return option;
    }

    private void renderMessage(SessionStore.Message message) {
        boolean user = message.role.equals("you");
        boolean notice = message.role.equals("notice");
        LinearLayout block = column();
        block.setPadding(dp(14), dp(10), dp(14), dp(12));
        block.setBackground(surface(user ? 0xff27283b : PANEL, user ? 0xff3e4159 : EDGE, 17));

        TextView byline = label(user ? "You" : notice ? "Session" : session.demo() ? "Codex · Demo" : "Codex",
                12, notice ? WARN : ACCENT, true);
        block.addView(byline, new LinearLayout.LayoutParams(MATCH, WRAP));
        TextView body = label("", 15, TEXT, false);
        body.setTextIsSelectable(true);
        body.setLineSpacing(dp(3), 1f);
        addWithTop(block, body, 5);
        visibleMessages.put(message, body);
        updateMessage(message);

        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(MATCH, WRAP);
        size.topMargin = dp(9);
        if (user) size.leftMargin = dp(28);
        else size.rightMargin = dp(16);
        transcript.addView(block, size);
    }

    private void updateMessage(SessionStore.Message message) {
        TextView body = visibleMessages.get(message);
        if (body == null) return;
        String value = message.body.toString();
        Matcher matches = CODE.matcher(value);
        if (!matches.find()) {
            body.setText(value);
            return;
        }
        SpannableStringBuilder formatted = new SpannableStringBuilder();
        int previous = 0;
        do {
            formatted.append(value.substring(previous, matches.start()));
            int start = formatted.length();
            formatted.append(matches.group(1));
            if (start < formatted.length()) {
                formatted.setSpan(new TypefaceSpan("monospace"), start, formatted.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                formatted.setSpan(new BackgroundColorSpan(BG), start, formatted.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            previous = matches.end();
        } while (matches.find());
        formatted.append(value.substring(previous));
        body.setText(formatted);
    }

    private SessionStore.Message addMessage(String role, String text) {
        SessionStore.Message message = new SessionStore.Message(role, text);
        session.messages.add(message);
        if (session.messages.size() == 1) renderTranscript();
        else renderMessage(message);
        scrollDown();
        return message;
    }

    private final Runnable renderStreaming = () -> {
        renderScheduled = false;
        boolean atBottom = scroll.getChildAt(0).getHeight() - scroll.getHeight() - scroll.getScrollY() < dp(85);
        for (SessionStore.Message message : dirtyMessages) updateMessage(message);
        dirtyMessages.clear();
        if (atBottom) scrollDown();
    };

    private void scrollDown() {
        scroll.post(() -> scroll.scrollTo(0, scroll.getChildAt(0).getHeight()));
    }

    private void sendPrompt() {
        String value = prompt.getText().toString().trim();
        if (value.isEmpty() || run != null) return;
        prompt.setText("");
        ((InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE))
                .hideSoftInputFromWindow(prompt.getWindowToken(), 0);
        prompt.clearFocus();
        errorText = null;
        Run turn = new Run(session, value);
        run = turn;
        addMessage("you", value);
        store.save(session);
        setStatus(session.demo() ? "Demo reply" : "Starting turn…");
        if (session.demo()) runDemo(turn);
        else if (ready) startTurn(turn);
        else if (host == null) openHost(pairing, null);
    }

    private void runDemo(Run turn) {
        String text;
        String input = turn.prompt.toLowerCase(java.util.Locale.ROOT);
        if (input.contains("regression") && !input.contains("bug")) {
            text = "Here’s a sample review of a change to a settings screen.\n\n"
                    + "1. The save button stays enabled during the request, so a double tap can submit twice. Disable it while saving.\n"
                    + "2. A failed save clears the entered values. Keep the draft so the user can retry.\n\n"
                    + "Test both behaviors with a delayed or failing server response.";
        } else if (input.contains("bug")) {
            text = "Example bug: tapping Save twice creates two records.\n\n"
                    + "Trace the click handler and check whether the first request is still in flight when the second starts. "
                    + "Add an in-flight guard and clear it after success or failure.\n\n"
                    + "Regression test: hold the first response, tap twice, and assert that the server sees one request.";
        } else {
            text = "For a project walkthrough, I’d start at the entry point, trace one user action through the app, "
                    + "and check the tests for any behavior that isn’t obvious from the source.\n\n"
                    + "On a connected computer, you can ask me to inspect those files and link each finding to its location.";
        }
        SessionStore.Message response = addMessage("agent", "");
        streamDemo(turn, response, text, 0);
    }

    private void streamDemo(Run turn, SessionStore.Message response, String text, int index) {
        if (run != turn) return;
        int next = Math.min(index + 20, text.length());
        response.append(text.substring(index, next));
        dirtyMessages.add(response);
        renderStreaming.run();
        if (next == text.length()) finishRun(null);
        else ui.postDelayed(() -> streamDemo(turn, response, text, next), 32);
    }

    private void openHost(HostConnection.Pairing target, Runnable onPaired) {
        if (host != null) host.shutdown();
        ready = false;
        loadedThread = "";
        setStatus("Connecting…");
        host = new HostConnection(ui, new HostConnection.Listener() {
            @Override public void ready() {
                ready = true;
                errorText = null;
                setStatus(null);
                if (onPaired != null) onPaired.run();
                if (run != null) startTurn(run);
            }

            @Override public void notification(String method, JSONObject params) {
                acceptEvent(method, params);
            }

            @Override public void closed(String reason) {
                host = null;
                ready = false;
                loadedThread = "";
                if (run != null) finishRun(reason);
                else {
                    errorText = reason;
                    setStatus(null);
                }
                if (pairingFailed != null) {
                    pairingFailed.accept(reason);
                    pairingFailed = null;
                }
            }
        });
        host.open(target);
    }

    private void startTurn(Run turn) {
        if (turn.stopping) {
            finishRun("Stopped before sending.");
            return;
        }
        String thread = turn.session.threadId;
        if (!thread.isEmpty() && loadedThread.equals(thread)) {
            submitTurn(turn);
            return;
        }
        JSONObject params = json("approvalPolicy", "never", "sandbox", "workspace-write");
        boolean resume = !thread.isEmpty();
        if (resume) {
            params = json("threadId", thread, "excludeTurns", true,
                    "approvalPolicy", "never", "sandbox", "workspace-write");
        }
        host.request(resume ? "thread/resume" : "thread/start", params, (result, error) -> {
            if (run != turn) return;
            JSONObject data = result == null ? null : result.optJSONObject("thread");
            if (error != null || data == null || data.optString("id").isEmpty()) {
                finishRun(error == null ? "Codex did not return a thread." : error);
                return;
            }
            loadedThread = data.optString("id");
            turn.session.threadId = loadedThread;
            turn.session.workspace = result.optString("cwd", data.optString("cwd"));
            store.save(session);
            if (turn.stopping) finishRun("Stopped before sending.");
            else submitTurn(turn);
        });
    }

    private void submitTurn(Run turn) {
        turn.submitted = true;
        JSONObject input = json("type", "text", "text", turn.prompt, "text_elements", new JSONArray());
        host.request("turn/start", json("threadId", turn.session.threadId, "input", new JSONArray().put(input)),
                (result, error) -> {
                    if (run != turn) return;
                    if (error != null) {
                        finishRun(error);
                        return;
                    }
                    if (result != null) markTurnStarted(turn, result.optJSONObject("turn"));
                });
    }

    private void markTurnStarted(Run turn, JSONObject payload) {
        if (payload == null) return;
        if (turn.turnId.isEmpty()) turn.turnId = payload.optString("id");
        if (turn.stopping) interrupt(turn);
        else setStatus("Codex is working…");
    }

    private void acceptEvent(String method, JSONObject params) {
        Run turn = run;
        if (turn == null || !turn.submitted || params == null
                || !params.optString("threadId").equals(turn.session.threadId)) return;

        switch (method) {
            case "turn/started" -> markTurnStarted(turn, params.optJSONObject("turn"));
            case "item/agentMessage/delta" -> {
                if (!turn.turnId.equals(params.optString("turnId"))) return;
                String id = params.optString("itemId");
                if (id.isEmpty()) return;
                SessionStore.Message response = messageForItem(turn, id);
                response.append(params.optString("delta"));
                dirtyMessages.add(response);
                if (!renderScheduled) {
                    renderScheduled = true;
                    ui.postDelayed(renderStreaming, 60);
                }
            }
            case "item/started" -> {
                if (turn.stopping || !turn.turnId.equals(params.optString("turnId"))) return;
                JSONObject item = params.optJSONObject("item");
                if (item == null) return;
                switch (item.optString("type")) {
                    case "commandExecution" -> setStatus("Running a command…");
                    case "fileChange" -> setStatus("Updating workspace files…");
                    case "agentMessage" -> setStatus("Codex is replying…");
                }
            }
            case "item/completed" -> {
                if (turn.turnId.equals(params.optString("turnId"))) completeItem(turn, params.optJSONObject("item"));
            }
            case "turn/completed" -> {
                JSONObject result = params.optJSONObject("turn");
                if (result == null || !turn.turnId.equals(result.optString("id"))) return;
                JSONArray items = result.optJSONArray("items");
                if (items != null) {
                    for (int i = 0; i < items.length(); i++) completeItem(turn, items.optJSONObject(i));
                }
                String outcome = result.optString("status");
                JSONObject error = result.optJSONObject("error");
                if (outcome.equals("interrupted")) finishRun("Stopped.");
                else if (outcome.equals("failed")) finishRun(error == null
                        ? "Codex could not complete this turn." : error.optString("message", "The turn failed."));
                else finishRun(null);
            }
        }
    }

    private SessionStore.Message messageForItem(Run turn, String id) {
        return turn.replies.computeIfAbsent(id, key -> addMessage("agent", ""));
    }

    private void completeItem(Run turn, JSONObject item) {
        if (item == null || !item.optString("type").equals("agentMessage") || item.optString("id").isEmpty()) return;
        String text = item.optString("text");
        if (text.isEmpty()) return;
        SessionStore.Message message = messageForItem(turn, item.optString("id"));
        message.body.setLength(0);
        message.append(text);
        updateMessage(message);
    }

    private void stopRun() {
        Run turn = run;
        if (turn == null || turn.stopping) return;
        turn.stopping = true;
        if (turn.session.demo()) finishRun("Stopped.");
        else interrupt(turn);
    }

    private void interrupt(Run turn) {
        if (turn.interruptSent) return;
        setStatus("Stopping…");
        if (turn.turnId.isEmpty() || !ready) return;
        turn.interruptSent = true;
        host.request("turn/interrupt", json("threadId", turn.session.threadId, "turnId", turn.turnId),
                (result, error) -> {
                    if (run != turn || error == null) return;
                    turn.stopping = false;
                    turn.interruptSent = false;
                    setStatus(SessionStore.shortText(error, 140));
                });
    }

    private void finishRun(String notice) {
        run = null;
        ui.removeCallbacks(renderStreaming);
        renderStreaming.run();
        if (notice != null && !notice.isEmpty()) addMessage("notice", SessionStore.shortText(notice, 1800));
        store.save(session);
        setStatus(null);
    }

    private void setStatus(String value) {
        status = value;
        updateStatus();
    }

    private void updateStatus() {
        boolean online = pairing != null && ready;
        boolean demo = pairing == null;
        connectionBadge.setText(demo ? "◆  Demo mode" : online ? "●  Connected" : "○  Disconnected");
        connectionBadge.setTextColor(online || demo ? ACCENT : WARN);
        connectionBadge.setBackground(ripple(online || demo ? 0xff263023 : PANEL, EDGE, 18));
        String context = demo ? "Offline sample" : session.workspace.isEmpty()
                ? "Computer workspace" : session.workspace;
        String description = status != null ? status : errorText != null ? errorText : context;
        activityLabel.setText(description);
        activityLabel.setTextColor(status == null && errorText != null ? WARN : MUTED);
        send.setGlyph(run == null ? "send" : "stop");
        send.setContentDescription(run == null ? "Send prompt" : "Stop turn");
    }

    private boolean sessionIsIdle() {
        if (run == null) return true;
        android.widget.Toast.makeText(this, "Finish or stop the current turn first.", android.widget.Toast.LENGTH_SHORT).show();
        return false;
    }

    private void newSession() {
        if (!sessionIsIdle()) return;
        session = store.fresh(scope());
        prompt.setText("");
        errorText = null;
        store.save(session);
        renderTranscript();
        updateStatus();
    }

    private void showHistory() {
        if (!sessionIsIdle()) return;
        List<SessionStore.Session> history = store.forScope(scope());
        AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle("Session history");
        if (history.isEmpty()) {
            dialog.setMessage("Send a prompt to start a session.");
        } else {
            String[] titles = history.stream().map(SessionStore.Session::title).toArray(String[]::new);
            dialog.setItems(titles, (view, index) -> {
                session = history.get(index);
                prompt.setText("");
                errorText = null;
                store.save(session);
                renderTranscript();
                updateStatus();
            });
        }
        dialog.setNegativeButton("Close", null).show();
    }

    private void showConnection() {
        if (!sessionIsIdle() || connectionDialog != null) return;
        LinearLayout fields = column();
        fields.setPadding(dp(22), dp(5), dp(22), dp(8));
        EditText address = inputField("WebSocket address", android.text.InputType.TYPE_TEXT_VARIATION_URI);
        EditText token = inputField("Pairing token", android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        address.setText(preferences.getString("address", USB_ADDRESS));
        if (!address.getText().toString().equals(USB_ADDRESS)) address.setSelection(address.length());
        try {
            HostConnection.Pairing saved = HostConnection.Pairing.load(preferences);
            if (saved != null) token.setText(saved.token());
        } catch (Exception ignored) {
            // Ask for a fresh token if Android Keystore cannot restore it.
        }
        fields.addView(address, new LinearLayout.LayoutParams(MATCH, WRAP));
        addWithTop(fields, token, 5);
        TextView feedback = label("Start the host launcher and forward its port with ADB over USB.", 13, MUTED, false);
        addWithTop(fields, feedback, 11);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Connect your computer")
                .setView(fields)
                .setPositiveButton("Connect", null)
                .setNeutralButton("Use demo", (view, choice) -> useDemo())
                .setNegativeButton("Cancel", null)
                .create();
        connectionDialog = dialog;
        dialog.setOnDismissListener(view -> connectionDialog = null);
        dialog.show();
        dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            HostConnection.Pairing candidate;
            try {
                candidate = HostConnection.Pairing.validate(address.getText().toString(), token.getText().toString());
            } catch (IllegalArgumentException error) {
                feedback.setText(error.getMessage());
                return;
            }
            dialog.setCancelable(false);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(false);
            feedback.setText("Connecting to Codex…");
            pairingFailed = reason -> {
                dialog.setCancelable(true);
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(true);
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(true);
                feedback.setText(reason);
                feedback.setTextColor(WARN);
            };
            openHost(candidate, () -> {
                pairingFailed = null;
                try {
                    candidate.save(preferences);
                    preferences.edit().putBoolean("demo", false).apply();
                    boolean same = scope().equals(candidate.scope());
                    pairing = candidate;
                    errorText = null;
                    if (!same) {
                        session = store.last(scope());
                        prompt.setText("");
                        renderTranscript();
                    }
                    store.save(session);
                    updateStatus();
                    dialog.dismiss();
                } catch (Exception failure) {
                    host.shutdown();
                    host = null;
                    ready = false;
                    dialog.setCancelable(true);
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                    dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(true);
                    dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(true);
                    feedback.setText("Android could not save the pairing token.");
                    updateStatus();
                }
            });
        });
    }

    private void useDemo() {
        if (host != null) host.shutdown();
        host = null;
        ready = false;
        pairing = null;
        errorText = null;
        preferences.edit().putBoolean("demo", true).apply();
        session = store.last(scope());
        prompt.setText("");
        renderTranscript();
        setStatus(null);
    }

    private EditText inputField(String hint, int variation) {
        EditText field = new EditText(this);
        field.setSingleLine(true);
        field.setTextSize(15);
        field.setHint(hint);
        field.setInputType(android.text.InputType.TYPE_CLASS_TEXT | variation);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        return field;
    }

    private TextView label(String text, float size, int color, boolean strong) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setIncludeFontPadding(false);
        if (strong) view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return view;
    }

    private LinearLayout column() {
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    private LinearLayout row() {
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(LinearLayout.HORIZONTAL);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    private void addWithTop(LinearLayout container, View view, int top) {
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(MATCH, WRAP);
        size.topMargin = dp(top);
        container.addView(view, size);
    }

    private GradientDrawable surface(int color, int border, int radius) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(color);
        background.setCornerRadius(dp(radius));
        if (border != Color.TRANSPARENT) background.setStroke(dp(1), border);
        return background;
    }

    private RippleDrawable ripple(int color, int border, int radius) {
        return new RippleDrawable(ColorStateList.valueOf(0x347f7b94),
                surface(color, border, radius), surface(Color.WHITE, Color.TRANSPARENT, radius));
    }

    private int dp(float size) {
        return Math.round(getResources().getDisplayMetrics().density * size);
    }

    private LinearLayout.LayoutParams buttonSize() {
        return new LinearLayout.LayoutParams(dp(46), dp(46));
    }

    private ButtonIcon button(String glyph, String description, View.OnClickListener listener) {
        ButtonIcon icon = new ButtonIcon(glyph, MUTED, Color.TRANSPARENT, description);
        icon.setOnClickListener(listener);
        return icon;
    }

    private final class ButtonIcon extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int color;
        private String glyph;

        ButtonIcon(String glyph, int color, int background, String description) {
            super(MainActivity.this);
            this.glyph = glyph;
            this.color = color;
            int radius = glyph.equals("terminal") ? 15 : 14;
            setBackground(description == null
                    ? surface(background, Color.TRANSPARENT, radius)
                    : ripple(background, Color.TRANSPARENT, radius));
            if (description != null) {
                setContentDescription(description);
                setFocusable(true);
            } else {
                setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            }
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
        }

        void setGlyph(String value) {
            glyph = value;
            invalidate();
        }

        @Override public CharSequence getAccessibilityClassName() {
            return android.widget.Button.class.getName();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float size = Math.min(getWidth(), getHeight());
            float mark = glyph.equals("terminal") ? size * .56f : dp(20);
            canvas.save();
            canvas.translate((getWidth() - mark) / 2f, (getHeight() - mark) / 2f);
            canvas.scale(mark / 24f, mark / 24f);
            paint.setColor(color);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.9f);
            switch (glyph) {
                case "terminal" -> {
                    paint.setStrokeWidth(2.45f);
                    canvas.drawLine(4, 6, 10, 12, paint);
                    canvas.drawLine(10, 12, 4, 18, paint);
                    canvas.drawLine(13, 18, 20, 18, paint);
                }
                case "plus" -> {
                    canvas.drawLine(12, 5, 12, 19, paint);
                    canvas.drawLine(5, 12, 19, 12, paint);
                }
                case "history" -> {
                    canvas.drawArc(4, 4, 21, 21, 206, 300, false, paint);
                    canvas.drawLine(4, 4, 4, 9, paint);
                    canvas.drawLine(4, 9, 9, 9, paint);
                    canvas.drawLine(12, 8, 12, 13, paint);
                    canvas.drawLine(12, 13, 15, 15, paint);
                }
                case "settings" -> {
                    canvas.drawLine(4, 7, 20, 7, paint);
                    canvas.drawLine(4, 17, 20, 17, paint);
                    canvas.drawLine(9, 4, 9, 10, paint);
                    canvas.drawLine(15, 14, 15, 20, paint);
                }
                case "send" -> {
                    canvas.drawLine(12, 20, 12, 5, paint);
                    canvas.drawLine(6, 11, 12, 5, paint);
                    canvas.drawLine(12, 5, 18, 11, paint);
                }
                case "stop" -> {
                    paint.setStyle(Paint.Style.FILL);
                    canvas.drawRoundRect(6, 6, 18, 18, 2, 2, paint);
                }
                case "diagonal" -> {
                    canvas.drawLine(7, 17, 17, 7, paint);
                    canvas.drawLine(8, 7, 17, 7, paint);
                    canvas.drawLine(17, 7, 17, 16, paint);
                }
            }
            canvas.restore();
        }
    }
}
