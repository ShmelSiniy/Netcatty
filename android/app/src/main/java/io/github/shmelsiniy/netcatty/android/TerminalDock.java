package io.github.shmelsiniy.netcatty.android;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class TerminalDock extends LinearLayout {
    interface Listener {
        void back();
        void add();
        void openSession(String id);
        void closeSession(String id);
        void key(TerminalKeys.Key key);
        void ai();
        void files();
        void openFiles(String id);
        void closeFiles(String id);
        void aiLayout();
        void snippets();
        void paste();
        void split();
        void splitLayout();
        void panelOpened();
        void keyboardRequested();
    }

    static final class Session {
        final String id;
        final String title;
        final boolean files;

        Session(String id, String title, boolean files) {
            this.id = id;
            this.title = title;
            this.files = files;
        }
    }

    static final int BACKGROUND = 0xff0d1117;
    static final int FOREGROUND = 0xffc9d1d9;
    static final int ACCENT = 0xff58a6ff;

    private static final String PREFS = "terminal_dock";
    private static final String KEYS = "keys";
    private static final String ACTION_AI = "ai";
    private static final String ACTION_SPLIT = "split";
    private static final String ACTION_FILES = "files";
    private static final int REPEAT_DELAY = 400;
    private static final int REPEAT_INTERVAL = 60;

    private final Listener listener;
    private final List<Session> sessions = new ArrayList<>();
    private String activeId;
    private String renderedSessions;
    private boolean aiVisible;
    private boolean filesShown;
    private boolean filesFront;
    private boolean activeFiles;
    private boolean split;
    private boolean canSplit;
    private boolean ctrl;
    private boolean alt;
    private boolean panelOpen;
    private int background = BACKGROUND;
    private int foreground = FOREGROUND;
    private int accent = ACCENT;
    private int panelHeight;
    private VaultDialog dialog;
    private HorizontalScrollView sessionScroll;
    private LinearLayout pills;
    private ImageButton toggle;
    private HorizontalScrollView stripScroll;
    private LinearLayout strip;
    private ScrollView panel;
    private LinearLayout contextRow;
    private Button aiLayout;
    private Button splitLayout;
    private final Set<String> busy = new HashSet<>();
    private final Map<String, ImageView> serverIcons = new HashMap<>();
    private ValueAnimator pulse;
    private boolean shown;

    TerminalDock(Context context, Listener listener) {
        super(context);
        this.listener = listener;
        setOrientation(VERTICAL);
        panelHeight = dp(300);
        build();
    }

    static int blend(int from, int to, float amount) {
        int result = 0xff000000;
        for (int shift = 0; shift <= 16; shift += 8) {
            int start = (from >> shift) & 0xff;
            int end = (to >> shift) & 0xff;
            result |= Math.round(start + (end - start) * amount) << shift;
        }
        return result;
    }

    static int stripColor(int background, int foreground) {
        return blend(background, foreground, 0.06f);
    }

    static int textColor(int background, int foreground) {
        return blend(background, foreground, 0.70f);
    }

    void setSessions(List<Session> next, String active, boolean front) {
        StringBuilder signature = new StringBuilder().append(active).append(front);
        for (Session item : next) {
            signature.append('\n').append(item.id).append('\t').append(item.title).append(item.files);
        }
        if (signature.toString().equals(renderedSessions)) return;
        renderedSessions = signature.toString();
        sessions.clear();
        sessions.addAll(next);
        activeId = active;
        activeFiles = front;
        Set<String> ids = new HashSet<>();
        for (Session item : next) ids.add(item.id);
        busy.retainAll(ids);
        renderPills();
    }

    void setBusy(String id, boolean value) {
        if (value ? !busy.add(id) : !busy.remove(id)) return;
        ImageView icon = serverIcons.get(id);
        if (icon != null && !value) icon.setAlpha(1f);
        updatePulse();
    }

    private boolean pulsing() {
        for (String id : busy) if (serverIcons.containsKey(id)) return true;
        return false;
    }

    private void updatePulse() {
        if (!shown || !pulsing()) {
            stopPulse();
            return;
        }
        if (pulse != null) return;
        pulse = ValueAnimator.ofFloat(1f, 0.15f);
        pulse.setDuration(700);
        pulse.setRepeatCount(ValueAnimator.INFINITE);
        pulse.setRepeatMode(ValueAnimator.REVERSE);
        pulse.addUpdateListener(animator -> applyPulse((float) animator.getAnimatedValue()));
        pulse.start();
    }

    private void stopPulse() {
        if (pulse != null) {
            pulse.removeAllUpdateListeners();
            pulse.cancel();
            pulse = null;
        }
        for (ImageView icon : serverIcons.values()) icon.setAlpha(1f);
    }

    private void applyPulse(float alpha) {
        for (String id : busy) {
            ImageView icon = serverIcons.get(id);
            if (icon != null) icon.setAlpha(alpha);
        }
    }

    @Override public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        shown = visible;
        updatePulse();
    }

    void setState(boolean aiVisible, boolean split, boolean canSplit) {
        if (this.aiVisible == aiVisible && this.split == split && this.canSplit == canSplit) return;
        this.aiVisible = aiVisible;
        this.split = split;
        this.canSplit = canSplit;
        refreshState();
    }

    void setFiles(boolean shown, boolean front) {
        if (filesShown == shown && filesFront == front) return;
        filesShown = shown;
        filesFront = front;
        if (front) panelOpen = false;
        updatePanelVisibility();
        refreshState();
    }

    void setModifiers(boolean ctrl, boolean alt) {
        if (this.ctrl == ctrl && this.alt == alt) return;
        this.ctrl = ctrl;
        this.alt = alt;
        refreshState();
    }

    void setPalette(int background, int foreground, int accent) {
        if (this.background == background && this.foreground == foreground && this.accent == accent) return;
        this.background = background;
        this.foreground = foreground;
        this.accent = accent;
        build();
    }

    boolean isPanelOpen() {
        return panelOpen;
    }

    void closePanel() {
        if (!panelOpen) return;
        panelOpen = false;
        updatePanelVisibility();
    }

    void setPanelSize(int keyboardHeight, int availableHeight) {
        int height = Math.max(dp(180), keyboardHeight > 0 ? keyboardHeight : dp(300));
        if (availableHeight > 0) height = Math.min(height, availableHeight / 2);
        if (height == panelHeight) return;
        panelHeight = height;
        ViewGroup.LayoutParams params = panel.getLayoutParams();
        params.height = height;
        panel.setLayoutParams(params);
    }

    @Override protected void onDetachedFromWindow() {
        if (dialog != null) dialog.dismiss();
        shown = false;
        stopPulse();
        super.onDetachedFromWindow();
    }

    private void openPanel() {
        panelOpen = true;
        updatePanelVisibility();
        listener.panelOpened();
    }

    private void updatePanelVisibility() {
        stripScroll.setVisibility(panelOpen || filesFront ? GONE : VISIBLE);
        panel.setVisibility(panelOpen ? VISIBLE : GONE);
        toggle.setVisibility(filesFront ? GONE : VISIBLE);
        toggle.setImageResource(panelOpen ? R.drawable.dock_keyboard : R.drawable.dock_grid);
        toggle.setContentDescription(panelOpen ? Tr.t("Show keyboard") : Tr.t("Show key panel"));
    }

    private void build() {
        removeAllViews();
        setBackgroundColor(stripColor(background, foreground));
        buildSessionRow();
        stripScroll = new HorizontalScrollView(getContext());
        stripScroll.setHorizontalScrollBarEnabled(false);
        strip = new LinearLayout(getContext());
        strip.setPadding(dp(4), dp(2), dp(4), dp(4));
        stripScroll.addView(strip);
        addView(stripScroll, new LayoutParams(-1, -2));
        renderStrip();
        buildPanel();
        updatePanelVisibility();
        renderPills();
        refreshState();
    }

    private void buildSessionRow() {
        LinearLayout row = new LinearLayout(getContext());
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(4), dp(5), dp(4), dp(5));
        row.addView(icon(R.drawable.dock_back, Tr.t("Back to vaults"), listener::back),
                new LayoutParams(dp(40), dp(38)));
        sessionScroll = new HorizontalScrollView(getContext());
        sessionScroll.setHorizontalScrollBarEnabled(false);
        sessionScroll.setFillViewport(true);
        pills = new LinearLayout(getContext());
        sessionScroll.addView(pills, new ViewGroup.LayoutParams(-2, -2));
        LayoutParams scrollSize = new LayoutParams(0, dp(38), 1);
        scrollSize.leftMargin = dp(4);
        scrollSize.rightMargin = dp(4);
        row.addView(sessionScroll, scrollSize);
        row.addView(icon(R.drawable.dock_add, Tr.t("Open hosts"), listener::add), new LayoutParams(dp(40), dp(38)));
        toggle = icon(R.drawable.dock_grid, Tr.t("Show key panel"), () -> {
            if (panelOpen) {
                closePanel();
                listener.keyboardRequested();
            } else {
                openPanel();
            }
        });
        row.addView(toggle, new LayoutParams(dp(40), dp(38)));
        addView(row, new LayoutParams(-1, -2));
    }

    private void renderPills() {
        pills.removeAllViews();
        serverIcons.clear();
        boolean single = sessions.size() == 1;
        View current = null;
        for (Session item : sessions) {
            boolean active = item.id.equals(activeId) && item.files == activeFiles;
            int color = active ? accent : textColor(background, foreground);
            LinearLayout pill = new LinearLayout(getContext());
            pill.setGravity(Gravity.CENTER_VERTICAL);
            pill.setPadding(dp(10), 0, active ? 0 : dp(10), 0);
            pill.setBackground(ripple(active ? blend(background, accent, 0.22f)
                    : blend(background, foreground, 0.12f), 10));
            pill.setSelected(active);
            pill.setClickable(true);
            pill.setOnClickListener(view -> {
                if (item.files) listener.openFiles(item.id);
                else listener.openSession(item.id);
            });
            if (item.files) pill.setContentDescription(Tr.f("Files of %s", item.title));
            ImageView server = new ImageView(getContext());
            server.setImageResource(item.files ? R.drawable.files_tab : R.drawable.dock_server);
            server.setImageTintList(ColorStateList.valueOf(color));
            pill.addView(server, new LayoutParams(dp(18), dp(18)));
            if (!item.files) {
                serverIcons.put(item.id, server);
                if (pulse != null && busy.contains(item.id)) server.setAlpha((float) pulse.getAnimatedValue());
            }
            TextView title = new TextView(getContext());
            title.setText(item.title);
            title.setTextColor(color);
            title.setTextSize(13);
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            title.setMaxWidth(dp(200));
            title.setPadding(dp(8), 0, dp(4), 0);
            pill.addView(title, single ? new LayoutParams(0, -2, 1) : new LayoutParams(-2, -2));
            if (active) {
                ImageButton close = icon(R.drawable.dock_close,
                        item.files ? Tr.f("Close files of %s", item.title) : Tr.f("Close %s", item.title),
                        () -> {
                            if (item.files) listener.closeFiles(item.id);
                            else listener.closeSession(item.id);
                        });
                close.setImageTintList(ColorStateList.valueOf(color));
                pill.addView(close, new LayoutParams(dp(36), dp(38)));
                current = pill;
            }
            LayoutParams size = single ? new LayoutParams(0, dp(38), 1) : new LayoutParams(-2, dp(38));
            if (pills.getChildCount() > 0) size.leftMargin = dp(6);
            pills.addView(pill, size);
        }
        updatePulse();
        View target = current;
        if (target == null) return;
        sessionScroll.post(() -> {
            int offset = sessionScroll.getScrollX();
            if (target.getLeft() < offset) sessionScroll.scrollTo(target.getLeft(), 0);
            else if (target.getRight() > offset + sessionScroll.getWidth()) {
                sessionScroll.scrollTo(target.getRight() - sessionScroll.getWidth(), 0);
            }
        });
    }

    private void renderStrip() {
        strip.removeAllViews();
        addStripIcon(R.drawable.dock_ai, Tr.t("AI"), ACTION_AI, listener::ai);
        addStripIcon(R.drawable.files_tab, Tr.t("Files"), ACTION_FILES, listener::files);
        addStripIcon(R.drawable.dock_snippet, Tr.t("Snippets"), null, listener::snippets);
        addStripIcon(R.drawable.dock_paste, Tr.t("Paste"), null, listener::paste);
        Set<String> selected = selectedIds();
        for (TerminalKeys.Key key : TerminalKeys.ALL) {
            if (!selected.contains(key.id)) continue;
            Button view = keyView(key);
            view.setTextSize(15);
            view.setMinWidth(dp(44));
            view.setMinimumWidth(dp(44));
            view.setPadding(dp(8), 0, dp(8), 0);
            strip.addView(view, new LayoutParams(-2, dp(38)));
        }
    }

    private void addStripIcon(int resource, String description, String tag, Runnable action) {
        ImageButton view = icon(resource, description, action);
        view.setTag(tag);
        strip.addView(view, new LayoutParams(dp(44), dp(38)));
    }

    private void buildPanel() {
        panel = new ScrollView(getContext());
        LinearLayout content = new LinearLayout(getContext());
        content.setOrientation(VERTICAL);
        content.setPadding(dp(6), 0, dp(6), dp(6));
        panel.addView(content);

        LinearLayout actions = block();
        actions.addView(panelIcon(R.drawable.dock_ai, Tr.t("AI"), ACTION_AI, listener::ai), cell(1, 0));
        actions.addView(panelIcon(R.drawable.dock_snippet, Tr.t("Snippets"), null, listener::snippets), cell(1, 1));
        actions.addView(panelIcon(R.drawable.dock_paste, Tr.t("Paste"), null, listener::paste), cell(1, 2));
        actions.addView(panelIcon(R.drawable.dock_split, Tr.t("Split"), ACTION_SPLIT, listener::split), cell(1, 3));
        LinearLayout tools = block();
        tools.addView(panelIcon(R.drawable.files_tab, Tr.t("Files"), ACTION_FILES, listener::files),
                new LayoutParams(dp(44), dp(40)));
        tools.addView(customizeView(), cell(1, 1));
        addPanelRow(content, tools, actions);

        contextRow = new LinearLayout(getContext());
        aiLayout = textButton(Tr.t("AI layout"), listener::aiLayout);
        splitLayout = textButton(Tr.t("Split layout"), listener::splitLayout);
        LayoutParams aiSize = new LayoutParams(0, dp(40), 1);
        aiSize.setMargins(dp(3), 0, dp(3), 0);
        contextRow.addView(aiLayout, aiSize);
        LayoutParams splitSize = new LayoutParams(0, dp(40), 1);
        splitSize.setMargins(dp(3), 0, dp(3), 0);
        contextRow.addView(splitLayout, splitSize);
        LayoutParams contextSize = new LayoutParams(-1, -2);
        contextSize.topMargin = dp(6);
        content.addView(contextRow, contextSize);

        for (int i = 0; i < TerminalKeys.LEFT.size(); i++) {
            addPanelRow(content, keyBlock(TerminalKeys.LEFT.get(i)), keyBlock(TerminalKeys.RIGHT.get(i)));
        }
        addView(panel, new LayoutParams(-1, panelHeight));
    }

    private void addPanelRow(LinearLayout content, View left, View right) {
        LinearLayout row = new LinearLayout(getContext());
        row.addView(left, new LayoutParams(0, dp(40), 1));
        LayoutParams rightSize = new LayoutParams(0, dp(40), 1);
        rightSize.leftMargin = dp(20);
        row.addView(right, rightSize);
        LayoutParams size = new LayoutParams(-1, -2);
        size.topMargin = dp(6);
        content.addView(row, size);
    }

    private LinearLayout block() {
        LinearLayout block = new LinearLayout(getContext());
        block.setBaselineAligned(false);
        return block;
    }

    private LinearLayout keyBlock(List<TerminalKeys.Key> keys) {
        LinearLayout block = block();
        for (TerminalKeys.Key key : keys) {
            Button view = keyView(key);
            view.setMaxLines(1);
            view.setAutoSizeTextTypeUniformWithConfiguration(8, 14, 1, TypedValue.COMPLEX_UNIT_SP);
            view.setPadding(dp(2), 0, dp(2), 0);
            block.addView(view, cell(key.span, block.getChildCount()));
        }
        return block;
    }

    private LayoutParams cell(int span, int index) {
        LayoutParams params = new LayoutParams(0, dp(40), span);
        if (index > 0) params.leftMargin = dp(6);
        return params;
    }

    private View customizeView() {
        LinearLayout view = new LinearLayout(getContext());
        view.setGravity(Gravity.CENTER);
        view.setClickable(true);
        view.setContentDescription(Tr.t("Customize keys"));
        view.setOnClickListener(ignored -> customize());
        ImageView gear = new ImageView(getContext());
        gear.setImageResource(R.drawable.vault_gear);
        view.addView(gear, new LayoutParams(dp(18), dp(18)));
        TextView text = new TextView(getContext());
        text.setText(Tr.t("Customize"));
        text.setTextSize(14);
        text.setSingleLine(true);
        text.setPadding(dp(8), 0, 0, 0);
        view.addView(text);
        return view;
    }

    private ImageButton icon(int resource, String description, Runnable action) {
        ImageButton view = new ImageButton(getContext());
        view.setImageResource(resource);
        view.setImageTintList(ColorStateList.valueOf(textColor(background, foreground)));
        view.setScaleType(ImageView.ScaleType.CENTER);
        view.setContentDescription(description);
        view.setPadding(0, 0, 0, 0);
        view.setBackground(ripple(0, 10));
        view.setOnClickListener(ignored -> action.run());
        return view;
    }

    private ImageButton panelIcon(int resource, String description, String tag, Runnable action) {
        ImageButton view = icon(resource, description, action);
        view.setTag(tag);
        return view;
    }

    private Button plainButton(String label) {
        Button view = new Button(getContext());
        view.setText(label);
        view.setAllCaps(false);
        view.setLetterSpacing(0);
        view.setStateListAnimator(null);
        view.setMinWidth(0);
        view.setMinimumWidth(0);
        view.setMinHeight(0);
        view.setMinimumHeight(0);
        view.setPadding(0, 0, 0, 0);
        view.setGravity(Gravity.CENTER);
        return view;
    }

    private Button textButton(String label, Runnable action) {
        Button view = plainButton(label);
        view.setTextSize(13);
        view.setOnClickListener(ignored -> action.run());
        return view;
    }

    private Button keyView(TerminalKeys.Key key) {
        Button view = plainButton(key.label);
        view.setTag(key);
        view.setContentDescription(describe(key));
        view.setOnClickListener(ignored -> press(view, key));
        if (key.repeat) attachRepeat(view, key);
        return view;
    }

    private static String describe(TerminalKeys.Key key) {
        return key.description.matches("Control [A-Z]")
                ? Tr.f("Control %s", key.description.substring(8)) : Tr.t(key.description);
    }

    private void press(View view, TerminalKeys.Key key) {
        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        listener.key(key);
    }

    private void attachRepeat(Button view, TerminalKeys.Key key) {
        boolean[] repeated = new boolean[1];
        Runnable repeat = new Runnable() {
            @Override public void run() {
                if (!view.isShown()) return;
                if (!repeated[0]) view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                repeated[0] = true;
                listener.key(key);
                view.postDelayed(this, REPEAT_INTERVAL);
            }
        };
        view.setOnTouchListener((ignored, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    view.removeCallbacks(repeat);
                    repeated[0] = false;
                    view.postDelayed(repeat, REPEAT_DELAY);
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (event.getX() < 0 || event.getY() < 0
                            || event.getX() > view.getWidth() || event.getY() > view.getHeight()) {
                        view.removeCallbacks(repeat);
                    }
                    break;
                case MotionEvent.ACTION_UP:
                    view.removeCallbacks(repeat);
                    if (repeated[0]) {
                        MotionEvent cancel = MotionEvent.obtain(event);
                        cancel.setAction(MotionEvent.ACTION_CANCEL);
                        view.onTouchEvent(cancel);
                        cancel.recycle();
                        return true;
                    }
                    break;
                case MotionEvent.ACTION_CANCEL:
                    view.removeCallbacks(repeat);
                    break;
                default:
                    break;
            }
            return false;
        });
        view.addOnAttachStateChangeListener(new OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View attached) {}
            @Override public void onViewDetachedFromWindow(View detached) {
                view.removeCallbacks(repeat);
            }
        });
    }

    private void refreshState() {
        styleChildren(strip, false);
        styleChildren((ViewGroup) panel.getChildAt(0), true);
        aiLayout.setVisibility(aiVisible ? VISIBLE : GONE);
        splitLayout.setVisibility(split ? VISIBLE : GONE);
        contextRow.setVisibility(aiVisible || split ? VISIBLE : GONE);
    }

    private void styleChildren(ViewGroup group, boolean filled) {
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child instanceof Button || child instanceof ImageButton || child.isClickable()) {
                style(child, filled);
            } else if (child instanceof ViewGroup) {
                styleChildren((ViewGroup) child, filled);
            }
        }
    }

    private void style(View view, boolean filled) {
        Object tag = view.getTag();
        boolean active = ACTION_AI.equals(tag) && aiVisible || ACTION_SPLIT.equals(tag) && split
                || ACTION_FILES.equals(tag) && filesShown;
        if (tag instanceof TerminalKeys.Key) {
            TerminalKeys.Key key = (TerminalKeys.Key) tag;
            if (key.kind == TerminalKeys.Kind.MODIFIER) active = "ctrl".equals(key.value) ? ctrl : alt;
        }
        int color = active ? accent : textColor(background, foreground);
        int fill = active ? blend(background, accent, 0.22f)
                : filled ? blend(background, foreground, 0.12f) : 0;
        view.setBackground(ripple(fill, 7));
        view.setSelected(active);
        if (ACTION_SPLIT.equals(tag)) {
            view.setEnabled(canSplit);
            view.setAlpha(canSplit ? 1f : 0.4f);
        }
        tint(view, color);
    }

    private void tint(View view, int color) {
        if (view instanceof TextView) ((TextView) view).setTextColor(color);
        else if (view instanceof ImageView) ((ImageView) view).setImageTintList(ColorStateList.valueOf(color));
        else if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) tint(group.getChildAt(i), color);
        }
    }

    private RippleDrawable ripple(int fill, int radius) {
        GradientDrawable mask = VaultStyle.background(getContext(), 0xffffffff, 0, radius);
        GradientDrawable content = fill == 0 ? null : VaultStyle.background(getContext(), fill, 0, radius);
        return new RippleDrawable(ColorStateList.valueOf((foreground & 0x00ffffff) | 0x33000000), content, mask);
    }

    private SharedPreferences preferences() {
        return getContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private Set<String> selectedIds() {
        String saved = preferences().getString(KEYS, null);
        return new HashSet<>(saved == null ? TerminalKeys.DEFAULT_IDS : Arrays.asList(saved.split(",")));
    }

    private void saveSelection(List<String> ids) {
        preferences().edit().putString(KEYS, TextUtils.join(",", ids)).apply();
        renderStrip();
        refreshState();
    }

    private void customize() {
        Set<String> selected = selectedIds();
        int count = TerminalKeys.ALL.size();
        CharSequence[] names = new CharSequence[count];
        boolean[] checked = new boolean[count];
        for (int i = 0; i < count; i++) {
            TerminalKeys.Key key = TerminalKeys.ALL.get(i);
            names[i] = key.label.equalsIgnoreCase(key.description) ? key.label
                    : key.label + "  \u00b7  " + describe(key);
            checked[i] = selected.contains(key.id);
        }
        dialog = new VaultDialog.Builder(getContext())
                .setTitle(Tr.t("Customize keys"))
                .setMultiChoiceItems(names, checked, (ignored, index, value) -> checked[index] = value)
                .setPositiveButton(Tr.t("Save"), (ignored, which) -> {
                    List<String> ids = new ArrayList<>();
                    for (int i = 0; i < count; i++) if (checked[i]) ids.add(TerminalKeys.ALL.get(i).id);
                    saveSelection(ids);
                })
                .setNegativeButton(Tr.t("Cancel"), null)
                .setNeutralButton(Tr.t("Reset"), (ignored, which) -> saveSelection(TerminalKeys.DEFAULT_IDS))
                .show();
    }

    private int dp(int value) {
        return VaultStyle.dp(getContext(), value);
    }
}
