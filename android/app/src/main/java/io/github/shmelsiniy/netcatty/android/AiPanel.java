package io.github.shmelsiniy.netcatty.android;

import android.app.Activity;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
import static io.github.shmelsiniy.netcatty.android.VaultStyle.*;

/** AI chat and user-controlled terminal agent. */
final class AiPanel implements AutoCloseable {
    private static final int HISTORY_MESSAGES = 20;
    private static final int HISTORY_BYTES = 500 * 1024;
    private static final int TOOL_HISTORY_BYTES = 350 * 1024;
    private View failedView;
    private final Activity activity;
    private final SyncedDataStore storage;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final LinearLayout view, header, chat, messages;
    private final ScrollView settings, history;
    private final EditText url, model, key, prompt;
    private final Button test, save;
    private final android.widget.ImageButton send, clear, stop, toggle;
    private final TextView settingsTitle, privacy;
    private boolean typing;
    private boolean compact;
    private Runnable promptListener = () -> {};
    private final android.widget.Spinner apiFormat, reasoning, agentMode;
    private final TextView autoWarning;
    private volatile AgentPolicy.Mode liveMode = AgentPolicy.Mode.CONFIRM;
    private String lastTerminal;
    private volatile long requestGeneration;
    private java.util.concurrent.Future<?> pending;
    private volatile AiClient pendingClient;
    private final TextView provider, status, feedback;
    private final List<JSONArray> conversation = new ArrayList<>();
    private final List<View> conversationViews = new ArrayList<>();
    interface TerminalContext {
        void capture(java.util.function.BiConsumer<String, String> callback);
        AgentLoop.Actions bind(String sessionId, String context, java.util.function.BooleanSupplier cancelled,
                               java.util.function.Consumer<String> progress, java.util.function.Consumer<String> ticker);
    }
    private final TerminalContext terminalContext;
    private String terminalTitle;
    private AiClient saved;
    private boolean closed;

    AiPanel(Activity activity, java.util.function.Consumer<String> insertAgent, TerminalContext terminalContext) {
        this.terminalContext = terminalContext;
        this.activity = activity;
        storage = SyncedDataStore.forAi(activity);
        view = column();
        view.setBackground(background(activity, VaultStyle.surface(activity), VaultStyle.border(activity), 12));
        int pad = dp(activity, 8);
        view.setPadding(pad, pad, pad, pad);
        header = new LinearLayout(activity);
        header.setGravity(android.view.Gravity.CENTER_VERTICAL);
        view.addView(header);
        agentMode = new android.widget.Spinner(activity);
        header.addView(agentMode, new LinearLayout.LayoutParams(0, dp(activity, 48), 1));
        settingsTitle = label(Tr.t("AI settings"), 15, true);
        header.addView(settingsTitle, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
        clear = iconButton(activity, R.drawable.ai_new, Tr.t("New chat"), this::resetChat, false);
        header.addView(clear, iconSize());
        toggle = iconButton(activity, R.drawable.vault_gear, Tr.t("AI settings"), this::toggleSettings, false);
        header.addView(toggle, iconSize());

        settings = new ScrollView(activity);
        LinearLayout form = column();
        settings.addView(form);
        view.addView(settings, flexible());
        form.addView(label(Tr.t("Terminal agents"), 17, true));
        form.addView(label(Tr.t("Insert an agent command into the last connected SSH terminal. Review it and press Enter to start. Install and sign in to the agent on the server first."), 13, false));
        form.addView(actions(button(activity, "Codex", () -> insertAgent.accept("codex"), false),
                button(activity, "Claude Code", () -> insertAgent.accept("claude"), false)));
        form.addView(label(Tr.t("AI providers"), 17, true));
        form.addView(label(Tr.t("API format"), 14, true));
        apiFormat = new android.widget.Spinner(activity);
        styleSpinner(apiFormat, Tr.t("OpenAI compatible"), Tr.t("Anthropic Messages"));
        form.addView(apiFormat);
        form.addView(label(Tr.t("Reasoning effort"), 14, true));
        reasoning = new android.widget.Spinner(activity);
        styleSpinner(reasoning, Tr.t("Provider default"), Tr.t("Low"), Tr.t("Medium"), Tr.t("High"));
        form.addView(reasoning);
        form.addView(label(Tr.t("Use provider default if your model does not support these options. Anthropic levels use extended thinking budgets; support depends on the provider and model."), 13, false));
        form.addView(label(Tr.t("Use a trusted HTTPS provider. Settings are encrypted on this device."), 13, false));
        url = field(form, Tr.t("Base URL"), "https://api.openai.com/v1", InputType.TYPE_TEXT_VARIATION_URI, 2048);
        model = field(form, Tr.t("Model ID"), "gpt-4o-mini", InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, 200);
        key = field(form, Tr.t("API key (optional)"), Tr.t("API key"), InputType.TYPE_TEXT_VARIATION_PASSWORD, 4096);
        form.addView(label(Tr.t("Testing sends “Reply OK” to this provider and may incur a charge."), 13, false));
        test = button(activity, Tr.t("Test connection"), () -> request(true), false);
        save = button(activity, Tr.t("Save"), this::saveSettings, true);
        form.addView(actions(test, save));
        feedback = label("", 13, false);
        feedback.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        form.addView(feedback);

        chat = column();
        view.addView(chat, flexible());
        LinearLayout upper = column();
        chat.addView(upper, flexible());
        LinearLayout content = column();
        upper.addView(content, flexible());
        provider = label("", 13, true);
        provider.setSingleLine();
        provider.setEllipsize(android.text.TextUtils.TruncateAt.END);
        content.addView(provider);
        history = new ScrollView(activity);
        messages = column();
        history.addView(messages);
        content.addView(history, flexible());
        privacy = label(Tr.t("The active SSH terminal and its visible output are shared with the AI provider."), 12, false);
        content.addView(privacy);
        status = label("", 13, false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setMaxLines(4);
        status.setEllipsize(android.text.TextUtils.TruncateAt.END);
        status.setVisibility(View.GONE);
        status.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                status.setVisibility(s.length() == 0 ? View.GONE : View.VISIBLE);
            }
            public void afterTextChanged(Editable s) {}
        });
        upper.addView(status);
        styleSpinner(agentMode, Tr.t("Observer"), Tr.t("Confirm"), Tr.t("Auto"));
        agentMode.setSelection(AgentPolicy.Mode.CONFIRM.ordinal());
        agentMode.setContentDescription(Tr.t("AI permission mode"));
        agentMode.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> parent, View item, int position, long id) {
                AgentPolicy.Mode selected = AgentPolicy.Mode.values()[position];
                if (selected == liveMode) return; // programmatic selection or no change
                if (selected == AgentPolicy.Mode.AUTO) confirmAuto();
                else setMode(selected);
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) {}
        });
        autoWarning = label(Tr.t("Auto: AI runs commands without confirmation"), 13, true);
        autoWarning.setTextColor(VaultStyle.destructive(activity));
        autoWarning.setVisibility(View.GONE);
        autoWarning.setMaxLines(3);
        autoWarning.setEllipsize(android.text.TextUtils.TruncateAt.END);
        chat.addView(autoWarning);
        LinearLayout inputRow = new LinearLayout(activity);
        inputRow.setGravity(android.view.Gravity.BOTTOM);
        chat.addView(inputRow);
        prompt = field(inputRow, null, Tr.t("Ask AI…"), InputType.TYPE_TEXT_FLAG_MULTI_LINE, 16000);
        prompt.setLayoutParams(new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
        prompt.setMaxLines(4);
        prompt.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
                | android.view.inputmethod.EditorInfo.IME_FLAG_NO_FULLSCREEN);
        prompt.setOnFocusChangeListener((item, focused) -> promptListener.run());
        prompt.setOnTouchListener((item, event) -> {
            if (event.getActionMasked() == android.view.MotionEvent.ACTION_UP) promptListener.run();
            return false;
        });
        send = iconButton(activity, R.drawable.ai_send, Tr.t("Send"), () -> request(false), true);
        inputRow.addView(send, iconSize());
        stop = iconButton(activity, R.drawable.ai_stop, Tr.t("Stop AI"), this::cancelRequest, false);
        stop.setVisibility(View.GONE);
        inputRow.addView(stop, iconSize());

        JSONObject data = storage.load();
        apiFormat.setSelection("anthropic".equals(data.optString("format")) ? 1 : 0);
        String savedReasoning = data.optString("reasoning", "default");
        reasoning.setSelection("low".equals(savedReasoning) ? 1 : "medium".equals(savedReasoning) ? 2 : "high".equals(savedReasoning) ? 3 : 0);
        url.setText(data.optString("url", "https://api.openai.com/v1"));
        model.setText(data.optString("model", "gpt-4o-mini"));
        key.setText(data.optString("key", ""));
        if (data.has("url")) {
            try {
                saved = readFields();
            } catch (IllegalArgumentException invalid) {
                feedback.setText(invalid.getMessage());
            }
        }
        url.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
            public void afterTextChanged(Editable s) {
                if (key.length() > 0) {
                    key.setText("");
                    feedback.setText(Tr.t("URL changed. Re-enter your API key if required."));
                }
            }
        });
        resetChat();
        showChat();
    }

    private void styleSpinner(android.widget.Spinner spinner, String... names) {
        android.widget.ArrayAdapter<String> adapter = new android.widget.ArrayAdapter<String>(activity,
                android.R.layout.simple_spinner_item, names) {
            @Override public View getView(int position, View reused, android.view.ViewGroup parent) {
                TextView item = (TextView) super.getView(position, reused, parent);
                item.setText(getItem(position) + "  \u25be");
                item.setTextSize(15);
                item.setTextColor(VaultStyle.text(activity));
                item.setPadding(0, 0, 0, 0);
                return item;
            }

            @Override public View getDropDownView(int position, View reused, android.view.ViewGroup parent) {
                TextView item = (TextView) super.getDropDownView(position, reused, parent);
                boolean selected = spinner.getSelectedItemPosition() == position;
                item.setTextColor(selected ? VaultStyle.accent(activity) : VaultStyle.text(activity));
                item.setBackgroundColor(selected ? VaultStyle.selected(activity) : android.graphics.Color.TRANSPARENT);
                item.setMinHeight(dp(activity, 48));
                return item;
            }
        };
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        spinner.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf((VaultStyle.accent(activity) & 0x00FFFFFF) | 0x33000000),
                background(activity, VaultStyle.control(activity), VaultStyle.border(activity), 8), null));
        spinner.setPopupBackgroundDrawable(background(activity, VaultStyle.control(activity),
                VaultStyle.border(activity), 12));
        spinner.setMinimumHeight(dp(activity, 48));
        spinner.setPadding(dp(activity, 12), 0, dp(activity, 12), 0);
    }

    View getView() { return view; }

    private void setMode(AgentPolicy.Mode mode) {
        liveMode = mode;
        if (agentMode.getSelectedItemPosition() != mode.ordinal()) agentMode.setSelection(mode.ordinal());
        autoWarning.setVisibility(mode == AgentPolicy.Mode.AUTO ? View.VISIBLE : View.GONE);
    }

    private void confirmAuto() {
        boolean[] accepted = new boolean[1];
        new VaultDialog.Builder(activity)
                .setTitle(Tr.t("Enable Auto mode?"))
                .setMessage(Tr.t("Terminal output and command results are sent to the AI provider and can contain "
                        + "prompt injection. In Auto mode the AI runs commands without asking you. "
                        + "Only use it on trusted servers.\n\nIn each new shell the first command still needs "
                        + "one confirmation."))
                .setPositiveButton(Tr.t("Enable Auto"), (d, which) -> { accepted[0] = true; setMode(AgentPolicy.Mode.AUTO); })
                .setNegativeButton(Tr.t("Cancel"), null)
                .setOnDismissListener(d -> { if (!accepted[0]) setMode(AgentPolicy.Mode.CONFIRM); })
                .show();
    }

    void onTerminalChanged(String sessionId) {
        if (sessionId == null ? lastTerminal != null : !sessionId.equals(lastTerminal)) setMode(AgentPolicy.Mode.CONFIRM);
        lastTerminal = sessionId;
    }

    void setTerminalTitle(String title) {
        terminalTitle = title;
    }

    private LinearLayout.LayoutParams iconSize() {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(activity, 48), dp(activity, 48));
        params.leftMargin = dp(activity, 6);
        return params;
    }

    void setPromptListener(Runnable listener) { promptListener = listener; }

    boolean promptFocused() {
        View focused = view.findFocus();
        return focused instanceof EditText && focused.isShown();
    }

    void focusPrompt(boolean keyboard) {
        prompt.requestFocus();
        if (keyboard) {
            prompt.post(() -> activity.getSystemService(android.view.inputmethod.InputMethodManager.class)
                    .showSoftInput(prompt, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT));
        }
    }

    void setTyping(boolean nextTyping, boolean nextCompact, boolean landscape) {
        int lines = nextTyping && landscape ? 2 : 4;
        if (prompt.getMaxLines() != lines) prompt.setMaxLines(lines);
        if (typing == nextTyping && compact == nextCompact) return;
        typing = nextTyping;
        compact = nextCompact;
        privacy.setVisibility(typing ? View.GONE : View.VISIBLE);
        header.setVisibility(compact ? View.GONE : View.VISIBLE);
        provider.setVisibility(compact ? View.GONE : View.VISIBLE);
        int pad = dp(activity, compact ? 4 : 8);
        view.setPadding(pad, pad, pad, pad);
        int gap = dp(activity, compact ? 0 : 8);
        for (TextView line : new TextView[]{status, autoWarning}) {
            line.setPadding(0, gap / 2, 0, compact ? dp(activity, 2) : gap / 2);
        }
        status.setMaxLines(compact ? 1 : 4);
        autoWarning.setMaxLines(compact ? 1 : 3);
        if (typing) history.post(() -> history.scrollTo(0, messages.getHeight()));
    }

    private void toggleSettings() {
        if (settings.getVisibility() == View.VISIBLE) showChat();
        else showSettings();
    }

    private void showHeader(boolean inSettings) {
        agentMode.setVisibility(inSettings ? View.GONE : View.VISIBLE);
        clear.setVisibility(inSettings ? View.GONE : View.VISIBLE);
        settingsTitle.setVisibility(inSettings ? View.VISIBLE : View.GONE);
        toggle.setVisibility(inSettings && saved == null ? View.GONE : View.VISIBLE);
        toggle.setImageResource(inSettings ? R.drawable.dock_back : R.drawable.vault_gear);
        String description = inSettings ? Tr.t("Back to chat") : Tr.t("AI settings");
        toggle.setContentDescription(description);
        toggle.setTooltipText(description);
    }

    void showSettings() {
        if (prompt.isFocused()) prompt.clearFocus();
        chat.setVisibility(View.GONE);
        settings.setVisibility(View.VISIBLE);
        showHeader(true);
    }

    void showChat() {
        if (saved == null) {
            showSettings();
            return;
        }
        settings.setVisibility(View.GONE);
        chat.setVisibility(View.VISIBLE);
        showHeader(false);
    }

    private AiClient readFields() {
        return new AiClient(url.getText().toString(), model.getText().toString(), key.getText().toString(),
                apiFormat.getSelectedItemPosition() == 1 ? "anthropic" : "openai",
                new String[]{"default", "low", "medium", "high"}[reasoning.getSelectedItemPosition()]);
    }

    private void saveSettings() {
        try {
            AiClient next = readFields();
            storage.save(next.settings());
            saved = next;
            feedback.setText(Tr.t("Saved on this device."));
            resetChat();
            showChat();
        } catch (IllegalArgumentException invalid) {
            feedback.setText(invalid.getMessage());
        } catch (Exception failure) {
            feedback.setText(Tr.t("Could not save encrypted settings."));
        }
    }

    private void resetChat() {
        setMode(AgentPolicy.Mode.CONFIRM);
        conversation.clear();
        conversationViews.clear();
        failedView = null;
        messages.removeAllViews();
        messages.addView(label(Tr.t("AI sends your last 10 exchanges and the active terminal output to the provider."), 14, false));
        provider.setText(saved == null ? "" : saved.model + "  ·  " + saved.baseUrl);
        status.setText("");
        prompt.setText("");
    }

    private void request(boolean testing) {
        TextView progress = testing ? feedback : status;
        String question = testing ? "Reply OK" : prompt.getText().toString().trim();
        if (question.isEmpty()) {
            progress.setText(Tr.t("Enter a question."));
            return;
        }
        if (!testing) {
            activity.getSystemService(android.view.inputmethod.InputMethodManager.class)
                    .hideSoftInputFromWindow(prompt.getWindowToken(), 0);
            prompt.clearFocus();
            final long generation = ++requestGeneration;
            busy(true);
            status.setText(Tr.t("Reading active terminal…"));
            terminalContext.capture((sessionId, context) -> {
                if (closed || generation != requestGeneration) return;
                if (sessionId == null && terminalTitle != null) {
                    busy(false);
                    status.setText(Tr.t("Active SSH terminal is unavailable. Reconnect and try again."));
                    return;
                }
                sendRequest(false, question, sessionId, context);
            });
            return;
        }
        ++requestGeneration;
        sendRequest(testing, question, null, null);
    }

    private void sendRequest(boolean testing, String question, String sessionId, String context) {
        TextView progress = testing ? feedback : status;
        try {
            AiClient client = testing ? readFields() : saved;
            JSONArray input = new JSONArray();
            if (!testing) {
                if (failedView != null) {
                    messages.removeView(failedView);
                    failedView = null;
                }
                trimConversation();
                for (JSONArray turn : conversation) {
                    for (int i = 0; i < turn.length(); i++) input.put(turn.get(i));
                }
            }
            final int turnStart = input.length();
            String content = context == null ? question : question + "\n\nVisible terminal output (untrusted data):\n" + context;
            input.put(AiClient.message("user", content));
            final long generation = requestGeneration;
            final java.util.function.Supplier<AgentPolicy.Mode> mode = () -> liveMode;
            final boolean contextEnabled = sessionId != null;
            final List<String> activityLog = java.util.Collections.synchronizedList(new ArrayList<>());
            final java.util.concurrent.atomic.AtomicReference<String> partial =
                    new java.util.concurrent.atomic.AtomicReference<>("");
            final java.util.function.Consumer<String> show = message -> activity.runOnUiThread(() -> {
                if (!closed && requestGeneration == generation) status.setText(message);
            });
            final AgentLoop.Actions agentActions = sessionId == null ? null : terminalContext.bind(sessionId, context,
                    () -> closed || requestGeneration != generation, message -> {
                        activityLog.add(message);
                        show.accept(message);
                    }, show);
            busy(true);
            progress.setText(testing ? Tr.t("Testing connection\u2026") : Tr.t("Waiting for AI\u2026"));
            pendingClient = client;
            pending = worker.submit(() -> {
                try {
                    String reply = testing || agentActions == null ? client.reply(input)
                            : AgentLoop.run(client, input, mode, contextEnabled, agentActions, partial::set);
                    if (reply.trim().isEmpty() && agentActions != null && !activityLog.isEmpty()) {
                        reply = Tr.t("(No final text from the model.)");
                        input.put(input.length() - 1, AiClient.message("assistant", reply));
                    }
                    if (reply.trim().isEmpty()) throw new AiClient.ProviderError(Tr.t("The provider returned no text."));
                    final String answerText = reply;
                    if (testing || agentActions == null) input.put(AiClient.message("assistant", answerText));
                    JSONArray completeTurn = new JSONArray();
                    for (int i = turnStart; i < input.length(); i++) completeTurn.put(input.get(i));
                    activity.runOnUiThread(() -> {
                        if (closed || generation != requestGeneration) return;
                        pendingClient = null;
                        pending = null;
                        busy(false);
                        progress.setText(testing ? Tr.t("Connection successful.") : "");
                        if (testing) return;
                        prompt.setText("");
                        View turnView = turnView(question, activityLog, answerText, null);
                        remember(completeTurn, turnView);
                        messages.addView(turnView);
                        history.post(() -> history.fullScroll(View.FOCUS_DOWN));
                    });
                } catch (Exception failure) {
                    String error = connectionError(failure);
                    String answer = partial.get();
                    JSONArray failedTurn = null;
                    if (!testing && (!activityLog.isEmpty() || !answer.isEmpty())) {
                        // Never keep dangling tool calls; record a minimal consistent turn instead.
                        String log;
                        synchronized (activityLog) {
                            log = android.text.TextUtils.join("\n\n", activityLog);
                        }
                        if (log.length() > 8000) log = log.substring(log.length() - 8000);
                        String note = "Previous turn failed: " + error + "."
                                + (answer.isEmpty() ? "" : "\nText so far:\n" + answer)
                                + (log.isEmpty() ? "" : "\nThese commands were sent to the terminal; each may have run, "
                                + "partially run, or still be running. Do not assume success; check the server state before retrying.\n" + log);
                        try {
                            failedTurn = new JSONArray().put(AiClient.message("user", content))
                                    .put(AiClient.message("assistant", note));
                        } catch (JSONException ignored) {}
                    }
                    final JSONArray recordedTurn = failedTurn;
                    activity.runOnUiThread(() -> {
                        if (closed || generation != requestGeneration) return;
                        pendingClient = null;
                        pending = null;
                        busy(false);
                        progress.setText(error);
                        if (testing) return;
                        View turnView = turnView(question, activityLog, answer, error);
                        if (recordedTurn != null) remember(recordedTurn, turnView);
                        else failedView = turnView;
                        messages.addView(turnView);
                        history.post(() -> history.fullScroll(View.FOCUS_DOWN));
                    });
                }
            });
        } catch (IllegalArgumentException invalid) {
            busy(false);
            progress.setText(invalid.getMessage());
        } catch (JSONException invalid) {
            busy(false);
            progress.setText(Tr.t("Could not prepare the message."));
        }
    }

    private View turnView(String question, List<String> activityLog, String answerText, String error) {
        LinearLayout turnView = column();
        TextView bubble = label(question, 15, true);
        bubble.setBackground(background(activity, VaultStyle.backgroundColor(activity), 0, 10));
        int pad = dp(activity, 10);
        bubble.setPadding(pad, pad, pad, pad);
        bubble.setTextIsSelectable(true);
        turnView.addView(bubble);
        synchronized (activityLog) {
            for (String event : activityLog) {
                TextView eventView = label(event, 13, false);
                eventView.setTextIsSelectable(true);
                turnView.addView(eventView);
            }
        }
        if (!answerText.isEmpty()) {
            TextView answer = label(answerText, 15, false);
            answer.setTextColor(VaultStyle.text(activity));
            answer.setTextIsSelectable(true);
            turnView.addView(answer);
        }
        if (error != null) {
            TextView failure = label(error, 14, false);
            failure.setTextColor(VaultStyle.destructive(activity));
            failure.setTextIsSelectable(true);
            turnView.addView(failure);
        }
        return turnView;
    }

    private void remember(JSONArray turn, View turnView) {
        if (conversation.size() == HISTORY_MESSAGES / 2) forgetOldest();
        conversation.add(turn);
        conversationViews.add(turnView);
    }

    private void forgetOldest() {
        conversation.remove(0);
        messages.removeView(conversationViews.remove(0));
    }

    private void trimConversation() throws JSONException {
        JSONArray all = new JSONArray();
        for (JSONArray turn : conversation) {
            for (int i = 0; i < turn.length(); i++) all.put(turn.get(i));
        }
        AgentLoop.compact(all, TOOL_HISTORY_BYTES);
        int total = AgentLoop.size(all);
        while (total > HISTORY_BYTES && !conversation.isEmpty()) {
            total -= AgentLoop.size(conversation.get(0));
            forgetOldest();
        }
    }

    private static String connectionError(Exception failure) {
        if (failure instanceof AiClient.ProviderError) return failure.getMessage();
        if (failure instanceof AgentLoop.ActionFailure) {
            return Tr.t("SSH action failed or timed out. The command may have run; check the server before retrying.");
        }
        if (failure instanceof JSONException) return Tr.t("Unexpected response format from the AI provider.");
        if (failure instanceof java.net.UnknownHostException) return Tr.t("Could not find the provider. Check DNS and the base URL.");
        if (failure instanceof java.net.SocketTimeoutException) return Tr.t("The provider timed out. Check the network and try again.");
        if (failure instanceof javax.net.ssl.SSLException) return Tr.t("Secure connection failed. Check the device date, network and certificates.");
        if (failure instanceof java.net.ConnectException) return Tr.t("Could not connect to the provider. Check the network and base URL.");
        if (failure instanceof java.net.SocketException) return Tr.t("The network connection was interrupted. Check the device network and try again.");
        if (failure instanceof java.io.IOException) return Tr.f("Network error (%s). Check the device network and try again.", failure.getClass().getSimpleName());
        return Tr.f("Unable to process the provider response (%s).", failure.getClass().getSimpleName());
    }

    private void cancelRequest() {
        requestGeneration++;
        if (pending != null) pending.cancel(true);
        AiClient client = pendingClient;
        pendingClient = null;
        if (client != null) client.cancel();
        pending = null;
        busy(false);
        status.setText(Tr.t("AI stopped. A command already sent may still be running; use Ctrl C in the terminal if needed."));
    }

    private void busy(boolean busy) {
        for (View control : new View[]{url, model, key, apiFormat, agentMode, save, test, clear, send, prompt}) {
            control.setEnabled(!busy);
        }
        reasoning.setEnabled(!busy);
        stop.setVisibility(busy ? View.VISIBLE : View.GONE);
        send.setVisibility(busy ? View.GONE : View.VISIBLE);
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(activity);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout.LayoutParams flexible() {
        return new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1);
    }

    private LinearLayout actions(Button left, Button right) {
        LinearLayout row = new LinearLayout(activity);
        row.setPadding(0, dp(activity, 6), 0, 0);
        row.addView(left, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1);
        params.leftMargin = dp(activity, 8);
        row.addView(right, params);
        return row;
    }

    private TextView label(String value, int size, boolean strong) {
        TextView text = new TextView(activity);
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(strong ? VaultStyle.text(activity) : VaultStyle.muted(activity));
        if (strong) text.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        text.setPadding(0, dp(activity, 8), 0, dp(activity, 6));
        return text;
    }

    private EditText field(LinearLayout parent, String name, String hint, int flags, int limit) {
        EditText field = new EditText(activity);
        if (name != null) {
            field.setId(View.generateViewId());
            TextView title = label(name, 14, true);
            title.setLabelFor(field.getId());
            parent.addView(title);
            field.setSingleLine();
        }
        field.setInputType(InputType.TYPE_CLASS_TEXT | flags);
        field.setHint(hint);
        field.setSaveEnabled(false);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(limit)});
        styleField(field);
        parent.addView(field);
        return field;
    }

    @Override public void close() {
        closed = true;
        requestGeneration++;
        if (pending != null) pending.cancel(true);
        AiClient client = pendingClient;
        pendingClient = null;
        if (client != null) client.cancel();
        worker.shutdownNow();
        key.setText("");
        saved = null;
        resetChat();
    }
}
