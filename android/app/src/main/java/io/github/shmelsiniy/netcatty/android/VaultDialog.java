package io.github.shmelsiniy.netcatty.android;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.DialogInterface;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.SparseArray;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

final class VaultDialog extends Dialog {
    static final class Panel extends LinearLayout {
        private final int maxWidth;

        Panel(Context context, int maxWidthDp) {
            super(context);
            maxWidth = VaultStyle.dp(context, maxWidthDp);
            setOrientation(VERTICAL);
            int padding = VaultStyle.dp(context, 22);
            setPadding(padding, padding, padding, padding);
            setBackground(VaultStyle.background(context, VaultStyle.surface(context),
                    VaultStyle.border(context), 20));
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            if (MeasureSpec.getSize(widthSpec) > maxWidth) {
                widthSpec = MeasureSpec.makeMeasureSpec(maxWidth, MeasureSpec.getMode(widthSpec));
            }
            super.onMeasure(widthSpec, heightSpec);
        }
    }

    static final class Buttons extends LinearLayout {
        Buttons(Context context) {
            super(context);
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int count = getChildCount();
            int gap = VaultStyle.dp(getContext(), 10);
            boolean stack = count > 2;
            if (!stack && count > 0) {
                int share = (MeasureSpec.getSize(widthSpec) - gap * (count - 1)) / count;
                for (int i = 0; i < count; i++) {
                    Button button = (Button) getChildAt(i);
                    float needed = button.getPaint().measureText(button.getText().toString())
                            + button.getPaddingLeft() + button.getPaddingRight();
                    if (needed > share) stack = true;
                }
            }
            for (int i = 0; i < count; i++) {
                LayoutParams params = (LayoutParams) getChildAt(i).getLayoutParams();
                params.width = stack ? LayoutParams.MATCH_PARENT : 0;
                params.height = stack ? LayoutParams.WRAP_CONTENT : LayoutParams.MATCH_PARENT;
                params.weight = stack ? 0 : 1;
                params.setMarginStart(stack || i == 0 ? 0 : gap);
                params.topMargin = stack && i > 0 ? gap : 0;
            }
            int orientation = stack ? VERTICAL : HORIZONTAL;
            if (getOrientation() != orientation) setOrientation(orientation);
            super.onMeasure(widthSpec, heightSpec);
        }

        void add(Button button) {
            addView(button, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        }
    }

    static TextView title(Context context, CharSequence value) {
        TextView view = new TextView(context);
        view.setText(value);
        view.setTextSize(18);
        view.setTypeface(Typeface.DEFAULT_BOLD);
        view.setTextColor(VaultStyle.text(context));
        return view;
    }

    static TextView message(Context context, CharSequence value) {
        TextView view = new TextView(context);
        view.setText(value);
        view.setTextSize(14);
        view.setTextColor(VaultStyle.muted(context));
        return view;
    }

    private final Panel panel;
    private final SparseArray<Button> buttons = new SparseArray<>();
    private TextView messageView;
    private EditText soleField;
    private boolean cancelable = true;

    private VaultDialog(Builder builder) {
        super(builder.context, R.style.Theme_Netcatty_Dialog);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        Context context = getContext();
        panel = new Panel(context, 400);
        panel.setClickable(true);
        build(builder);

        FrameLayout root = new FrameLayout(context);
        int margin = VaultStyle.dp(context, 16);
        root.setPadding(margin, margin, margin, margin);
        root.addView(panel, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        root.setOnClickListener(view -> { if (cancelable) cancel(); });
        setContentView(root);
        setCancelable(builder.cancelable);
        setOnDismissListener(builder.dismissListener);
        setOnCancelListener(builder.cancelListener);

        Window window = getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setLayout(-1, -1);
        int inputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE;
        if (soleField != null) inputMode |= WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE;
        window.setSoftInputMode(inputMode);
        if (builder.view == null || fields(builder.view).isEmpty()) {
            window.addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
        }
    }

    private void build(Builder builder) {
        Context context = getContext();
        LinearLayout body = new LinearLayout(context);
        body.setOrientation(LinearLayout.VERTICAL);
        if (builder.title != null) body.addView(title(context, builder.title), new LinearLayout.LayoutParams(-1, -2));
        messageView = message(context, builder.message);
        messageView.setTextIsSelectable(true);
        messageView.setVisibility(builder.message == null ? View.GONE : View.VISIBLE);
        LinearLayout.LayoutParams messageParams = new LinearLayout.LayoutParams(-1, -2);
        if (builder.title != null) messageParams.topMargin = VaultStyle.dp(context, 10);
        body.addView(messageView, messageParams);
        if (builder.items != null) addItems(body, builder);

        boolean scrollingView = builder.view instanceof ScrollView;
        if (builder.view != null && !scrollingView) {
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
            params.topMargin = VaultStyle.dp(context, 12);
            body.addView(builder.view, params);
            List<EditText> found = fields(builder.view);
            if (found.size() == 1) soleField = found.get(0);
        }
        if (scrollingView) {
            panel.addView(body, new LinearLayout.LayoutParams(-1, -2));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2, 1);
            params.topMargin = VaultStyle.dp(context, 12);
            panel.addView(builder.view, params);
        } else {
            ScrollView scroll = new ScrollView(context);
            scroll.addView(body, new ScrollView.LayoutParams(-1, -2));
            panel.addView(scroll, new LinearLayout.LayoutParams(-1, -2, 1));
        }
        addButtons(builder);
        if (soleField != null) submitOnDone(soleField);
    }

    private void addButtons(Builder builder) {
        int[] order = builder.listeners.size() > 2
                ? new int[] {DialogInterface.BUTTON_POSITIVE, DialogInterface.BUTTON_NEUTRAL, DialogInterface.BUTTON_NEGATIVE}
                : new int[] {DialogInterface.BUTTON_NEGATIVE, DialogInterface.BUTTON_NEUTRAL, DialogInterface.BUTTON_POSITIVE};
        Buttons row = new Buttons(getContext());
        for (int which : order) {
            if (builder.labels.get(which) == null) continue;
            DialogInterface.OnClickListener listener = builder.listeners.get(which);
            Button button = VaultStyle.button(getContext(), builder.labels.get(which).toString(), () -> {
                if (listener != null) listener.onClick(this, which);
                dismiss();
            }, which == DialogInterface.BUTTON_POSITIVE);
            if (which == builder.destructive) VaultStyle.makeDestructive(button);
            buttons.put(which, button);
            row.add(button);
        }
        if (buttons.size() == 0) return;
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = VaultStyle.dp(getContext(), 18);
        panel.addView(row, params);
    }

    private void addItems(LinearLayout body, Builder builder) {
        Context context = getContext();
        for (int i = 0; i < builder.items.length; i++) {
            int index = i;
            TextView row;
            if (builder.checkedItems != null) {
                CheckBox box = new CheckBox(context);
                VaultStyle.styleCheckBox(box);
                box.setChecked(builder.checkedItems[i]);
                box.setOnCheckedChangeListener((view, checked) -> builder.multiListener.onClick(this, index, checked));
                row = box;
            } else {
                row = new TextView(context);
                row.setClickable(true);
                row.setFocusable(true);
                row.setOnClickListener(view -> {
                    builder.itemListener.onClick(this, index);
                    if (!builder.singleChoice) dismiss();
                });
            }
            boolean selected = builder.singleChoice && i == builder.selectedItem;
            row.setText(selected ? builder.items[i] + "  \u2713" : builder.items[i]);
            row.setSelected(selected);
            row.setTextSize(15);
            row.setTextColor(selected ? VaultStyle.accent(context) : VaultStyle.text(context));
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinHeight(VaultStyle.dp(context, 48));
            int padding = VaultStyle.dp(context, 12);
            row.setPadding(padding, padding / 2, padding, padding / 2);
            row.setBackground(new RippleDrawable(ColorStateList.valueOf((VaultStyle.accent(context) & 0x00FFFFFF) | 0x33000000),
                    VaultStyle.background(context, selected ? VaultStyle.selected(context) : VaultStyle.control(context),
                            VaultStyle.border(context), 10), null));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
            params.topMargin = VaultStyle.dp(context, i == 0 ? 12 : 6);
            body.addView(row, params);
        }
    }

    private static List<EditText> fields(View view) {
        List<EditText> found = new ArrayList<>();
        if (view instanceof EditText) found.add((EditText) view);
        else if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) found.addAll(fields(group.getChildAt(i)));
        }
        return found;
    }

    private void submitOnDone(EditText field) {
        field.setImeOptions(EditorInfo.IME_ACTION_DONE);
        field.setOnEditorActionListener((view, action, event) -> {
            boolean enter = event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER;
            if (action != EditorInfo.IME_ACTION_DONE && !enter) return false;
            Button positive = getButton(DialogInterface.BUTTON_POSITIVE);
            if (positive != null && positive.isEnabled() && isShowing()
                    && (event == null || event.getAction() == KeyEvent.ACTION_DOWN)) {
                positive.performClick();
            }
            return true;
        });
    }

    Button getButton(int which) {
        return buttons.get(which);
    }

    void setMessage(CharSequence value) {
        messageView.setText(value);
        messageView.setVisibility(View.VISIBLE);
    }

    @Override public void setCancelable(boolean value) {
        cancelable = value;
        super.setCancelable(value);
    }

    @Override public void show() {
        Context context = getContext();
        while (context instanceof ContextWrapper && !(context instanceof Activity)) {
            context = ((ContextWrapper) context).getBaseContext();
        }
        if (context instanceof Activity && (((Activity) context).isFinishing() || ((Activity) context).isDestroyed())) return;
        if (isShowing()) return;
        super.show();
        panel.setAlpha(0f);
        panel.setScaleX(0.94f);
        panel.setScaleY(0.94f);
        panel.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(180);
        if (soleField != null) {
            EditText field = soleField;
            field.requestFocus();
            field.postDelayed(() -> {
                InputMethodManager keyboard = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
                if (isShowing()) keyboard.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT);
            }, 100);
        }
    }

    static final class Builder {
        private final Context context;
        private CharSequence title;
        private CharSequence message;
        private View view;
        private CharSequence[] items;
        private boolean[] checkedItems;
        private boolean singleChoice;
        private int selectedItem = -1;
        private DialogInterface.OnClickListener itemListener;
        private DialogInterface.OnMultiChoiceClickListener multiListener;
        private final SparseArray<CharSequence> labels = new SparseArray<>();
        private final SparseArray<DialogInterface.OnClickListener> listeners = new SparseArray<>();
        private int destructive;
        private boolean cancelable = true;
        private DialogInterface.OnDismissListener dismissListener;
        private DialogInterface.OnCancelListener cancelListener;

        Builder(Context context) {
            this.context = context;
        }

        Builder setTitle(CharSequence value) {
            title = value;
            return this;
        }

        Builder setMessage(CharSequence value) {
            message = value;
            return this;
        }

        Builder setView(View value) {
            view = value;
            return this;
        }

        Builder setItems(CharSequence[] values, DialogInterface.OnClickListener listener) {
            items = values;
            itemListener = listener;
            return this;
        }

        Builder setSingleChoiceItems(CharSequence[] values, int checked, DialogInterface.OnClickListener listener) {
            singleChoice = true;
            selectedItem = checked;
            return setItems(values, listener);
        }

        Builder setMultiChoiceItems(CharSequence[] values, boolean[] checked,
                                    DialogInterface.OnMultiChoiceClickListener listener) {
            items = values;
            checkedItems = checked;
            multiListener = listener;
            return this;
        }

        Builder setPositiveButton(CharSequence label, DialogInterface.OnClickListener listener) {
            return button(DialogInterface.BUTTON_POSITIVE, label, listener);
        }

        Builder setNegativeButton(CharSequence label, DialogInterface.OnClickListener listener) {
            return button(DialogInterface.BUTTON_NEGATIVE, label, listener);
        }

        Builder setNeutralButton(CharSequence label, DialogInterface.OnClickListener listener) {
            return button(DialogInterface.BUTTON_NEUTRAL, label, listener);
        }

        private Builder button(int which, CharSequence label, DialogInterface.OnClickListener listener) {
            labels.put(which, label);
            listeners.put(which, listener);
            return this;
        }

        Builder setDestructive(int which) {
            destructive = which;
            return this;
        }

        Builder setCancelable(boolean value) {
            cancelable = value;
            return this;
        }

        Builder setOnDismissListener(DialogInterface.OnDismissListener listener) {
            dismissListener = listener;
            return this;
        }

        Builder setOnCancelListener(DialogInterface.OnCancelListener listener) {
            cancelListener = listener;
            return this;
        }

        VaultDialog create() {
            return new VaultDialog(this);
        }

        VaultDialog show() {
            VaultDialog dialog = create();
            dialog.show();
            return dialog;
        }
    }
}
