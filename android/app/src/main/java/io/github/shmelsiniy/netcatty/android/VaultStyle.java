package io.github.shmelsiniy.netcatty.android;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;

/** Configuration-aware desktop palette and native controls. */
final class VaultStyle {
    static final int BACKGROUND = 0xFFE7EAEE;
    static final int SURFACE = 0xFFF5F7F9;
    static final int SELECTED = 0xFFD5D8DC;
    static final int BORDER = 0xFFD7DDE3;
    static final int TEXT = 0xFF11192D;
    static final int MUTED = 0xFF676F7E;
    static final int ACCENT = 0xFF0FB77F;

    private VaultStyle() {}

    static boolean isDark(Context context) {
        return (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    static int backgroundColor(Context context) { return isDark(context) ? 0xFF121925 : BACKGROUND; }
    static int surface(Context context) { return isDark(context) ? 0xFF181E25 : SURFACE; }
    static int selected(Context context) { return isDark(context) ? 0xFF252F3B : SELECTED; }
    static int border(Context context) { return isDark(context) ? 0xFF242D38 : BORDER; }
    static int text(Context context) { return isDark(context) ? 0xFFEDF2F7 : TEXT; }
    static int muted(Context context) { return isDark(context) ? 0xFFAAB0BA : MUTED; }
    static int accent(Context context) { return isDark(context) ? 0xFF38BDF8 : ACCENT; }
    static int control(Context context) { return isDark(context) ? 0xFF202833 : Color.WHITE; }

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
        boolean dark = isDark(context);
        int top = dark ? (prominent ? 0xF2314054 : 0xE6293444)
                : (prominent ? 0xF8FFFFFF : 0xEFFFFFFF);
        int bottom = dark ? (prominent ? 0xF21B2637 : 0xEC1A2432)
                : (prominent ? 0xF2E8F0F7 : 0xEDE4ECF3);
        GradientDrawable shape = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, new int[] {top, bottom});
        shape.setCornerRadius(dp(context, prominent ? 20 : 14));
        shape.setStroke(dp(context, 1), dark ? 0x665E7795 : 0x99FFFFFF);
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
        int foreground = primary && isDark(context) ? 0xFF101A24 : text(context);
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

    static void makeDestructive(Button button) {
        Context context = button.getContext();
        boolean dark = isDark(context);
        int[] disabled = {-android.R.attr.state_enabled};
        int[] normal = {};
        button.setTextColor(new ColorStateList(new int[][] {disabled, normal},
                new int[] {muted(context), dark ? 0xFF101A24 : Color.WHITE}));
        StateListDrawable fill = new StateListDrawable();
        fill.addState(disabled, background(context, backgroundColor(context), border(context), 8));
        fill.addState(normal, background(context, dark ? 0xFFF87171 : 0xFFC62828, Color.TRANSPARENT, 14));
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
