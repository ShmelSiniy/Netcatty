package io.github.shmelsiniy.netcatty.android;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.View;
import android.view.Window;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;

/** Configuration-aware desktop palette and native controls. */
final class VaultStyle {
    private static volatile ThemePalette palette = ThemePalette.of(false, ThemePalette.DEFAULT_ID, "");

    private VaultStyle() {}

    static void use(ThemePalette next) { palette = next; }

    static ThemePalette current() { return palette; }

    static boolean isDark(Context context) { return palette.dark; }

    static int backgroundColor(Context context) { return palette.background; }
    static int surface(Context context) { return palette.surface; }
    static int selected(Context context) { return palette.selected; }
    static int border(Context context) { return palette.border; }
    static int text(Context context) { return palette.text; }
    static int muted(Context context) { return palette.muted; }
    static int accent(Context context) { return palette.accent; }
    static int control(Context context) { return palette.control; }
    static int destructive(Context context) { return palette.destructive; }
    static int divider(Context context) { return palette.divider; }

    static void applyWindow(Window window) {
        ThemePalette current = palette;
        window.setBackgroundDrawable(new ColorDrawable(current.background));
        window.setStatusBarColor(current.background);
        window.setNavigationBarColor(current.background);
        View decor = window.getDecorView();
        int flags = decor.getSystemUiVisibility()
                & ~(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        if (!current.dark) flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        decor.setSystemUiVisibility(flags);
    }

    static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    static GradientDrawable background(Context context, int color, int stroke, int radiusDp) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(context, radiusDp));
        if (stroke != Color.TRANSPARENT) shape.setStroke(dp(context, 1), stroke);
        return shape;
    }

    /** Layered translucent gradients suggest glass without blurring readable content. */
    static GradientDrawable glass(Context context, boolean prominent) {
        GradientDrawable shape = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                (prominent ? palette.prominentGlass : palette.glass).clone());
        shape.setCornerRadius(dp(context, prominent ? 20 : 14));
        shape.setStroke(dp(context, 1), palette.glassStroke);
        return shape;
    }

    static Button button(Context context, String label, Runnable action, boolean primary) {
        Button button = new Button(context);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(14);
        button.setLetterSpacing(0);
        button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        button.setStateListAnimator(null);
        button.setElevation(0);
        button.setBackgroundTintList(null);
        int[] disabled = {-android.R.attr.state_enabled};
        int[] normal = {};
        int foreground = primary ? palette.onAccent : text(context);
        button.setTextColor(new ColorStateList(new int[][] {disabled, normal},
                new int[] {muted(context), foreground}));
        StateListDrawable fill = new StateListDrawable();
        fill.addState(disabled, background(context, backgroundColor(context), border(context), 8));
        fill.addState(normal, primary ? background(context, accent(context), 0, 14) : glass(context, false));
        int ripple = isDark(context) && !primary ? 0x22FFFFFF : 0x2211192D;
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(ripple), fill, null));
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(dp(context, 48));
        button.setPadding(dp(context, 12), dp(context, 8), dp(context, 12), dp(context, 8));
        button.setOnClickListener(v -> action.run());
        return button;
    }

    static ImageButton iconButton(Context context, int icon, String description, Runnable action, boolean primary) {
        ImageButton button = new ImageButton(context);
        button.setImageResource(icon);
        button.setScaleType(ImageView.ScaleType.CENTER);
        int[] disabled = {-android.R.attr.state_enabled};
        int[] normal = {};
        button.setImageTintList(new ColorStateList(new int[][] {disabled, normal},
                new int[] {muted(context), primary ? palette.onAccent : text(context)}));
        StateListDrawable fill = new StateListDrawable();
        fill.addState(disabled, background(context, backgroundColor(context), border(context), 8));
        fill.addState(normal, primary ? background(context, accent(context), 0, 14) : glass(context, false));
        int ripple = isDark(context) && !primary ? 0x22FFFFFF : 0x2211192D;
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(ripple), fill, null));
        button.setPadding(0, 0, 0, 0);
        button.setContentDescription(description);
        button.setTooltipText(description);
        button.setOnClickListener(v -> action.run());
        return button;
    }

    static void makeDestructive(Button button) {
        Context context = button.getContext();
        int[] disabled = {-android.R.attr.state_enabled};
        int[] normal = {};
        button.setTextColor(new ColorStateList(new int[][] {disabled, normal},
                new int[] {muted(context), palette.onDestructive}));
        StateListDrawable fill = new StateListDrawable();
        fill.addState(disabled, background(context, backgroundColor(context), border(context), 8));
        fill.addState(normal, background(context, palette.destructive, Color.TRANSPARENT, 14));
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33000000), fill, null));
        button.setPadding(dp(context, 12), dp(context, 8), dp(context, 12), dp(context, 8));
    }

    static void styleCheckBox(CheckBox box) {
        Context context = box.getContext();
        box.setButtonTintList(new ColorStateList(
                new int[][] {new int[] {android.R.attr.state_checked}, new int[0]},
                new int[] {accent(context), muted(context)}));
    }

    static void styleField(EditText field) {
        Context context = field.getContext();
        field.setBackgroundTintList(null);
        StateListDrawable fill = new StateListDrawable();
        fill.addState(new int[] {android.R.attr.state_focused}, background(context, control(context), accent(context), 8));
        fill.addState(new int[0], background(context, control(context), border(context), 8));
        field.setBackground(fill);
        field.setTextSize(15);
        field.setTextColor(text(context));
        field.setHintTextColor(muted(context));
        field.setHighlightColor((accent(context) & 0x00FFFFFF) | 0x45000000);
        field.setMinHeight(dp(context, 48));
        field.setPadding(dp(context, 12), dp(context, 8), dp(context, 12), dp(context, 8));
    }
}
