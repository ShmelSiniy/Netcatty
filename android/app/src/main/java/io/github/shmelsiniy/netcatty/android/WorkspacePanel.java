package io.github.shmelsiniy.netcatty.android;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/** A compact native overview of the currently open terminal sessions. */
final class WorkspacePanel {
    interface Listener {
        void onOpen(String id);
        void onClose(String id);
        void onOpenHosts();
    }

    static final class SessionItem {
        final String id;
        final String title;
        final String status;
        final boolean selected;

        SessionItem(String id, String title, String status, boolean selected) {
            this.id = id;
            this.title = title;
            this.status = status;
            this.selected = selected;
        }
    }

    private final Activity activity;
    private final Listener listener;
    private final ScrollView view;
    private final LinearLayout list;
    private final TextView count;

    WorkspacePanel(Activity activity, Listener listener) {
        this.activity = activity;
        this.listener = listener;
        view = new ScrollView(activity);
        view.setFillViewport(true);
        view.setBackgroundColor(VaultStyle.backgroundColor(activity));
        LinearLayout content = column();
        content.setPadding(dp(16), dp(20), dp(16), dp(24));
        view.addView(content);
        TextView heading = text(Tr.t("Sessions"), 24, VaultStyle.text(activity));
        heading.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        content.addView(heading);
        TextView subtitle = text(Tr.t("Open terminals"), 14, VaultStyle.muted(activity));
        subtitle.setPadding(0, dp(4), 0, dp(16));
        content.addView(subtitle);
        Button newSession = VaultStyle.button(activity, Tr.t("Open hosts"), listener::onOpenHosts, true);
        content.addView(newSession, new LinearLayout.LayoutParams(-1, dp(48)));
        count = text(Tr.t("SESSIONS"), 12, VaultStyle.muted(activity));
        count.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        count.setPadding(0, dp(24), 0, dp(8));
        count.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        content.addView(count);
        list = column();
        content.addView(list);
    }

    View getView() { return view; }

    void render(List<SessionItem> items) {
        list.removeAllViews();
        int size = items == null ? 0 : items.size();
        count.setText(Tr.t("SESSIONS") + "  ·  " + size);
        if (size == 0) {
            LinearLayout empty = column();
            empty.setPadding(dp(16), dp(18), dp(16), dp(18));
            empty.setBackground(VaultStyle.background(activity, VaultStyle.surface(activity), VaultStyle.border(activity), 10));
            TextView title = text(Tr.t("No open terminals"), 16, VaultStyle.text(activity));
            title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            empty.addView(title);
            TextView detail = text(Tr.t("Open a host to start a terminal session."), 14, VaultStyle.muted(activity));
            detail.setPadding(0, dp(5), 0, 0);
            empty.addView(detail);
            list.addView(empty);
            return;
        }
        for (SessionItem item : items) addSession(item);
    }

    private void addSession(SessionItem item) {
        LinearLayout card = column();
        card.setPadding(dp(12), dp(12), dp(12), dp(10));
        card.setBackground(VaultStyle.background(activity,
                item.selected ? VaultStyle.selected(activity) : VaultStyle.surface(activity),
                item.selected ? VaultStyle.accent(activity) : VaultStyle.border(activity), 10));
        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(-1, -2);
        cardParams.bottomMargin = dp(8);
        list.addView(card, cardParams);
        TextView title = text(item.title == null ? Tr.t("Terminal") : item.title, 16, VaultStyle.text(activity));
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(title);
        TextView state = text((item.selected ? Tr.t("Current") + " · " : "")
                + (item.status == null ? "" : item.status), 13, VaultStyle.muted(activity));
        state.setPadding(0, dp(3), 0, dp(8));
        card.addView(state);
        LinearLayout actions = new LinearLayout(activity);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        Button open = VaultStyle.button(activity, Tr.t("Open"), () -> listener.onOpen(item.id), false);
        open.setContentDescription(Tr.f("Open %s", title.getText()));
        actions.addView(open, new LinearLayout.LayoutParams(0, dp(48), 1));
        Button close = VaultStyle.button(activity, Tr.t("Close"), () -> listener.onClose(item.id), false);
        close.setContentDescription(Tr.f("Close %s", title.getText()));
        LinearLayout.LayoutParams closeParams = new LinearLayout.LayoutParams(0, dp(48), 1);
        closeParams.leftMargin = dp(8);
        actions.addView(close, closeParams);
        card.addView(actions);
    }

    private LinearLayout column() {
        LinearLayout result = new LinearLayout(activity);
        result.setOrientation(LinearLayout.VERTICAL);
        return result;
    }

    private TextView text(String value, int size, int color) {
        TextView result = new TextView(activity);
        result.setText(value);
        result.setTextSize(size);
        result.setTextColor(color);
        return result;
    }

    private int dp(int value) { return VaultStyle.dp(activity, value); }
}
