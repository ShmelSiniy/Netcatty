package io.github.shmelsiniy.netcatty.android;

import android.content.Context;
import android.content.res.ColorStateList;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

final class StatsBar extends LinearLayout {
    private static final int CPU = 0;
    private static final int MEMORY = 1;
    private static final int DISK = 2;
    private static final int FILES = 3;
    private static final int RX = 4;
    private static final int TX = 5;
    private static final int LATENCY = 6;
    private static final int[] ICONS = {R.drawable.stat_cpu, R.drawable.stat_memory, R.drawable.stat_disk,
            R.drawable.stat_file, R.drawable.stat_down, R.drawable.stat_up, R.drawable.stat_activity};

    private final LinearLayout[] items = new LinearLayout[ICONS.length];
    private final TextView[] values = new TextView[ICONS.length];
    private final TextView note;

    StatsBar(Context context) {
        super(context);
        setGravity(Gravity.CENTER_VERTICAL);
        setPadding(dp(12), dp(4), dp(12), dp(4));
        note = text();
        addView(note);
        String[] names = {Tr.t("CPU"), Tr.t("Memory"), Tr.t("Disk"), Tr.t("File descriptors"),
                Tr.t("Download speed"), Tr.t("Upload speed"), Tr.t("Latency")};
        boolean dark = VaultStyle.isDark(context);
        for (int i = 0; i < ICONS.length; i++) {
            LinearLayout item = new LinearLayout(context);
            item.setGravity(Gravity.CENTER_VERTICAL);
            ImageView icon = new ImageView(context);
            icon.setImageResource(ICONS[i]);
            int color = i == RX ? (dark ? 0xFF34D399 : 0xFF059669)
                    : i == TX ? (dark ? 0xFF38BDF8 : 0xFF0284C7)
                    : i == LATENCY ? (dark ? 0xFFA78BFA : 0xFF7C3AED) : VaultStyle.text(context);
            icon.setImageTintList(ColorStateList.valueOf(color));
            icon.setContentDescription(names[i]);
            item.addView(icon, new LayoutParams(dp(13), dp(13)));
            values[i] = text();
            values[i].setPadding(dp(3), 0, 0, 0);
            item.addView(values[i]);
            LayoutParams size = new LayoutParams(-2, -2);
            size.rightMargin = dp(i == RX ? 6 : 12);
            items[i] = item;
            addView(item, size);
        }
        clear();
    }

    private TextView text() {
        TextView view = new TextView(getContext());
        view.setTextSize(12);
        view.setSingleLine(true);
        view.setTextColor(VaultStyle.text(getContext()));
        return view;
    }

    void clear() {
        showNote("");
    }

    private void showNote(String value) {
        note.setText(value);
        note.setVisibility(value.isEmpty() ? GONE : VISIBLE);
        for (View item : items) item.setVisibility(GONE);
    }

    void show(ServerStats stats, String message) {
        if (stats == null) {
            showNote(message);
            return;
        }
        note.setVisibility(GONE);
        set(CPU, stats.cpuText());
        set(MEMORY, stats.memoryText());
        set(DISK, stats.diskText());
        set(FILES, stats.fdMax == null ? null : stats.fdText());
        set(RX, ServerStats.formatSpeed(stats.rxSpeed));
        set(TX, ServerStats.formatSpeed(stats.txSpeed));
        set(LATENCY, ServerStats.formatLatency(stats.latencyMs));
        int percent = stats.diskPercent == null ? 0 : stats.diskPercent;
        values[DISK].setTextColor(percent >= 90 ? VaultStyle.destructive(getContext())
                : percent >= 80 ? (VaultStyle.isDark(getContext()) ? 0xFFFBBF24 : 0xFFB45309)
                : VaultStyle.text(getContext()));
    }

    private void set(int index, String value) {
        items[index].setVisibility(value == null ? GONE : VISIBLE);
        if (value != null) values[index].setText(value);
    }

    private int dp(int value) {
        return VaultStyle.dp(getContext(), value);
    }
}
