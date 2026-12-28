package io.github.shmelsiniy.netcatty.android;

import android.app.Activity;
import android.content.res.Resources;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class AppearancePanel {
    interface Host {
        void restart(Runnable write, String title, String message, String action);
        void refresh();
        void terminalThemeChanged(String id);
        void terminalFontSizeChanged(int size);
    }

    private static final class TerminalTheme {
        final String name;
        final int background;
        final int foreground;

        TerminalTheme(String name, int background, int foreground) {
            this.name = name;
            this.background = background;
            this.foreground = foreground;
        }
    }

    private static final Pattern TERMINAL_THEME = Pattern.compile(
            "id:\"([^\"]+)\",name:\"([^\"]+)\",type:\"[^\"]*\",colors:\\{background:\"#([0-9a-fA-F]{6})\",foreground:\"#([0-9a-fA-F]{6})\"");

    private final Activity activity;
    private final Host host;
    private Map<String, TerminalTheme> terminalThemes;

    AppearancePanel(Activity activity, Host host) {
        this.activity = activity;
        this.host = host;
    }

    void render(LinearLayout content) {
        Appearance current = Appearance.read(activity);
        add(content, Tr.f("Theme \u00b7 %s", modeName(current.mode)), null, this::chooseMode);
        add(content, Tr.f("Light theme \u00b7 %s", presetName(false, current.lightTheme)),
                presetSwatch(false, current.lightTheme), () -> choosePreset(false));
        add(content, Tr.f("Dark theme \u00b7 %s", presetName(true, current.darkTheme)),
                presetSwatch(true, current.darkTheme), () -> choosePreset(true));
        add(content, current.accent.isEmpty() ? Tr.t("Accent \u00b7 From theme") : Tr.t("Accent \u00b7 Custom"),
                circle(VaultStyle.accent(activity), VaultStyle.accent(activity)), this::chooseAccent);
        TerminalTheme terminal = terminalThemes().get(Appearance.terminalTheme(activity));
        add(content, Tr.f("Terminal theme \u00b7 %s", terminal == null ? Tr.t("Automatic") : terminal.name),
                terminal == null ? null : circle(terminal.background, terminal.foreground), this::chooseTerminalTheme);
        addFontSize(content);
        add(content, Tr.f("Language \u00b7 %s", languageName(Lang.current(activity))), null, this::chooseLanguage);
    }

    private void add(LinearLayout content, String label, LayerDrawable swatch, Runnable action) {
        Button button = VaultStyle.button(activity, label, action, false);
        if (swatch != null) {
            swatch.setBounds(0, 0, dp(18), dp(18));
            button.setCompoundDrawablesRelative(swatch, null, null, null);
            button.setCompoundDrawablePadding(dp(8));
        }
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-1, -2);
        size.topMargin = dp(6);
        content.addView(button, size);
    }

    private void addFontSize(LinearLayout content) {
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = new TextView(activity);
        name.setText(Tr.t("Terminal font size"));
        name.setTextSize(14);
        name.setTextColor(VaultStyle.text(activity));
        name.setPadding(dp(12), 0, dp(8), 0);
        row.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
        TextView value = new TextView(activity);
        value.setText(String.valueOf(Appearance.terminalFontSize(activity)));
        value.setTextSize(15);
        value.setTextColor(VaultStyle.text(activity));
        value.setGravity(Gravity.CENTER);
        Button smaller = VaultStyle.button(activity, "\u2212", () -> changeFontSize(value, -1), false);
        smaller.setContentDescription(Tr.t("Decrease terminal font size"));
        Button larger = VaultStyle.button(activity, "+", () -> changeFontSize(value, 1), false);
        larger.setContentDescription(Tr.t("Increase terminal font size"));
        row.addView(smaller, new LinearLayout.LayoutParams(dp(48), -2));
        row.addView(value, new LinearLayout.LayoutParams(dp(44), -2));
        row.addView(larger, new LinearLayout.LayoutParams(dp(48), -2));
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-1, -2);
        size.topMargin = dp(6);
        content.addView(row, size);
    }

    private void changeFontSize(TextView value, int step) {
        int size = Appearance.clampFontSize(Appearance.terminalFontSize(activity) + step);
        Appearance.setTerminalFontSize(activity, size);
        value.setText(String.valueOf(size));
        host.terminalFontSizeChanged(size);
    }

    private static String modeName(String mode) {
        return Appearance.SYSTEM.equals(mode) ? Tr.t("System")
                : Appearance.DARK.equals(mode) ? Tr.t("Dark") : Tr.t("Light");
    }

    private static String languageName(String language) {
        return Lang.RUSSIAN.equals(language) ? "\u0420\u0443\u0441\u0441\u043a\u0438\u0439" : "English";
    }

    private static String presetName(boolean dark, String id) {
        String[] preset = ThemePalette.find(dark, id);
        return preset == null ? Tr.t("Netcatty default") : preset[1];
    }

    private LayerDrawable presetSwatch(boolean dark, String id) {
        ThemePalette palette = ThemePalette.of(dark, id, "");
        return circle(palette.background, palette.accent);
    }

    private LayerDrawable circle(int fill, int dot) {
        GradientDrawable outer = new GradientDrawable();
        outer.setShape(GradientDrawable.OVAL);
        outer.setColor(fill);
        outer.setStroke(dp(1), VaultStyle.muted(activity));
        outer.setSize(dp(24), dp(24));
        GradientDrawable inner = new GradientDrawable();
        inner.setShape(GradientDrawable.OVAL);
        inner.setColor(dot);
        LayerDrawable layers = new LayerDrawable(new android.graphics.drawable.Drawable[] {outer, inner});
        layers.setLayerInset(1, dp(5), dp(5), dp(5), dp(5));
        return layers;
    }

    private void chooseMode() {
        String[] modes = {Appearance.SYSTEM, Appearance.LIGHT, Appearance.DARK};
        Appearance current = Appearance.read(activity);
        int checked = 0;
        for (int i = 0; i < modes.length; i++) if (modes[i].equals(current.mode)) checked = i;
        new VaultDialog.Builder(activity).setTitle(Tr.t("Theme"))
                .setSingleChoiceItems(new String[] {modeName(modes[0]), modeName(modes[1]), modeName(modes[2])},
                        checked, (dialog, index) -> {
                            dialog.dismiss();
                            Appearance next = Appearance.read(activity);
                            next.mode = modes[index];
                            apply(next);
                        })
                .setNegativeButton(Tr.t("Cancel"), null)
                .show();
    }

    private void apply(Appearance next) {
        boolean systemDark = Appearance.night(Resources.getSystem().getConfiguration());
        if (next.palette(systemDark).signature().equals(VaultStyle.current().signature())) {
            next.write(activity);
            host.refresh();
            return;
        }
        host.restart(() -> next.write(activity), Tr.t("Change theme?"),
                Tr.t("Changing the theme will close your open terminals."), Tr.t("Change theme"));
    }

    private void choosePreset(boolean dark) {
        Appearance current = Appearance.read(activity);
        String selected = dark ? current.darkTheme : current.lightTheme;
        List<String> ids = new ArrayList<>();
        ids.add(ThemePalette.DEFAULT_ID);
        for (String[] preset : dark ? UiThemes.DARK : UiThemes.LIGHT) ids.add(preset[0]);
        LinearLayout list = column();
        VaultDialog[] dialog = new VaultDialog[1];
        for (String id : ids) {
            list.addView(option(presetName(dark, id), presetSwatch(dark, id), id.equals(selected), () -> {
                dialog[0].dismiss();
                Appearance next = Appearance.read(activity);
                if (dark) next.darkTheme = id;
                else next.lightTheme = id;
                apply(next);
            }), rowSize());
        }
        dialog[0] = picker(dark ? Tr.t("Dark theme") : Tr.t("Light theme"), list);
    }

    private void chooseAccent() {
        Appearance current = Appearance.read(activity);
        LinearLayout list = column();
        VaultDialog[] dialog = new VaultDialog[1];
        list.addView(option(Tr.t("From theme"), null, current.accent.isEmpty(), () -> {
            dialog[0].dismiss();
            Appearance next = Appearance.read(activity);
            next.accent = "";
            apply(next);
        }), rowSize());
        LinearLayout row = null;
        for (int i = 0; i < UiThemes.ACCENTS.length; i++) {
            if (i % 5 == 0) {
                row = new LinearLayout(activity);
                list.addView(row, rowSize());
            }
            int color = ThemePalette.hsl(UiThemes.ACCENTS[i]);
            String hex = String.format(java.util.Locale.ROOT, "#%06x", color & 0xFFFFFF);
            TextView swatch = new TextView(activity);
            swatch.setText(hex.equals(current.accent) ? "\u2713" : "");
            swatch.setTextColor(ThemePalette.readable(color));
            swatch.setTextSize(18);
            swatch.setGravity(Gravity.CENTER);
            swatch.setContentDescription(Tr.f("Accent color %s", hex));
            GradientDrawable fill = VaultStyle.background(activity, color, 0, 22);
            swatch.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33000000), fill, null));
            swatch.setClickable(true);
            swatch.setFocusable(true);
            swatch.setOnClickListener(view -> {
                dialog[0].dismiss();
                Appearance next = Appearance.read(activity);
                next.accent = hex;
                apply(next);
            });
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, dp(44), 1);
            size.setMargins(dp(3), 0, dp(3), 0);
            row.addView(swatch, size);
        }
        for (int i = UiThemes.ACCENTS.length; i % 5 != 0; i++) {
            row.addView(new View(activity), new LinearLayout.LayoutParams(0, 0, 1));
        }
        dialog[0] = picker(Tr.t("Accent color"), list);
    }

    private void chooseTerminalTheme() {
        String selected = Appearance.terminalTheme(activity);
        LinearLayout list = column();
        VaultDialog[] dialog = new VaultDialog[1];
        list.addView(option(Tr.t("Automatic (from synced settings)"), null, selected.isEmpty(), () -> {
            dialog[0].dismiss();
            pickTerminalTheme("");
        }), rowSize());
        for (Map.Entry<String, TerminalTheme> entry : terminalThemes().entrySet()) {
            TerminalTheme theme = entry.getValue();
            list.addView(option(theme.name, circle(theme.background, theme.foreground),
                    entry.getKey().equals(selected), () -> {
                        dialog[0].dismiss();
                        pickTerminalTheme(entry.getKey());
                    }), rowSize());
        }
        dialog[0] = picker(Tr.t("Terminal theme"), list);
    }

    private void pickTerminalTheme(String id) {
        Appearance.setTerminalTheme(activity, id);
        host.terminalThemeChanged(id);
        host.refresh();
    }

    private void chooseLanguage() {
        String[] languages = {Lang.ENGLISH, Lang.RUSSIAN};
        String current = Lang.current(activity);
        new VaultDialog.Builder(activity).setTitle(Tr.t("Language"))
                .setSingleChoiceItems(new String[] {languageName(languages[0]), languageName(languages[1])},
                        Lang.RUSSIAN.equals(current) ? 1 : 0, (dialog, index) -> {
                            dialog.dismiss();
                            if (languages[index].equals(current)) return;
                            host.restart(() -> Appearance.preferences(activity).edit()
                                            .putString(Lang.KEY, languages[index]).apply(),
                                    Tr.t("Change language?"),
                                    Tr.t("Changing the language will close your open terminals."),
                                    Tr.t("Change language"));
                        })
                .setNegativeButton(Tr.t("Cancel"), null)
                .show();
    }

    private VaultDialog picker(String title, LinearLayout list) {
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(list);
        return new VaultDialog.Builder(activity).setTitle(title).setView(scroll)
                .setNegativeButton(Tr.t("Cancel"), null).show();
    }

    private View option(String name, LayerDrawable swatch, boolean selected, Runnable action) {
        TextView row = new TextView(activity);
        row.setText(selected ? name + "  \u2713" : name);
        row.setTextSize(15);
        row.setTextColor(selected ? VaultStyle.accent(activity) : VaultStyle.text(activity));
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setSingleLine(true);
        row.setEllipsize(TextUtils.TruncateAt.END);
        row.setMinHeight(dp(48));
        row.setPadding(dp(12), dp(6), dp(12), dp(6));
        row.setSelected(selected);
        row.setClickable(true);
        row.setFocusable(true);
        if (swatch != null) {
            swatch.setBounds(0, 0, dp(24), dp(24));
            row.setCompoundDrawablesRelative(swatch, null, null, null);
            row.setCompoundDrawablePadding(dp(10));
        }
        row.setBackground(new RippleDrawable(
                ColorStateList.valueOf((VaultStyle.accent(activity) & 0x00FFFFFF) | 0x33000000),
                VaultStyle.background(activity, selected ? VaultStyle.selected(activity)
                        : VaultStyle.control(activity), VaultStyle.border(activity), 10), null));
        row.setOnClickListener(view -> action.run());
        return row;
    }

    private Map<String, TerminalTheme> terminalThemes() {
        if (terminalThemes != null) return terminalThemes;
        terminalThemes = new LinkedHashMap<>();
        try (InputStream input = activity.getAssets().open("terminal/desktop-themes.js")) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) bytes.write(buffer, 0, count);
            Matcher match = TERMINAL_THEME.matcher(bytes.toString("UTF-8"));
            while (match.find()) {
                if (match.group(1).startsWith("ui-")) continue;
                terminalThemes.put(match.group(1), new TerminalTheme(match.group(2),
                        0xFF000000 | Integer.parseInt(match.group(3), 16),
                        0xFF000000 | Integer.parseInt(match.group(4), 16)));
            }
        } catch (java.io.IOException unreadable) {
            terminalThemes.clear();
        }
        return terminalThemes;
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(activity);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout.LayoutParams rowSize() {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = dp(6);
        return params;
    }

    private int dp(int value) {
        return VaultStyle.dp(activity, value);
    }
}
