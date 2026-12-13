package io.github.shmelsiniy.netcatty.android;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.widget.Button;
import android.widget.EditText;

/** Shared light desktop palette and native controls for the Android vault. */
final class VaultStyle {
    static final int BACKGROUND = 0xFFE7EAEE;
    static final int SURFACE = 0xFFF5F7F9;
    static final int SELECTED = 0xFFD5D8DC;
    static final int BORDER = 0xFFD7DDE3;
    static final int TEXT = 0xFF11192D;
    static final int MUTED = 0xFF676F7E;
    static final int ACCENT = 0xFF0FB77F;

    private VaultStyle() {}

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
        button.setTextColor(new ColorStateList(new int[][] {disabled, normal}, new int[] {MUTED, TEXT}));
        StateListDrawable fill = new StateListDrawable();
        fill.addState(disabled, background(context, BACKGROUND, BORDER, 8));
        fill.addState(normal, background(context, primary ? ACCENT : Color.WHITE, primary ? 0 : BORDER, 8));
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x2211192D), fill, null));
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(dp(context, 48));
        button.setPadding(dp(context, 12), dp(context, 8), dp(context, 12), dp(context, 8));
        button.setOnClickListener(v -> action.run());
        return button;
    }

    static void styleField(EditText field) {
        Context context = field.getContext();
        field.setBackgroundTintList(null);
        StateListDrawable fill = new StateListDrawable();
        fill.addState(new int[] {android.R.attr.state_focused}, background(context, Color.WHITE, ACCENT, 8));
        fill.addState(new int[0], background(context, Color.WHITE, BORDER, 8));
        field.setBackground(fill);
        field.setTextSize(15);
        field.setTextColor(TEXT);
        field.setHintTextColor(MUTED);
        field.setHighlightColor(0x450FB77F);
        field.setMinHeight(dp(context, 48));
        field.setPadding(dp(context, 12), dp(context, 8), dp(context, 12), dp(context, 8));
    }
}
