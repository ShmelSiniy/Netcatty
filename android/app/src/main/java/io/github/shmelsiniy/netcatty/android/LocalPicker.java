package io.github.shmelsiniy.netcatty.android;

import android.app.Activity;
import android.app.Dialog;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Chooses local files and folders inside the app, so that it never leaves the foreground. */
final class LocalPicker extends Dialog {
    interface Result {
        void chosen(List<File> files);
    }

    private static final String PREFS = "local_picker";

    private static final class Root {
        final String label;
        final File folder;

        Root(String label, File folder) {
            this.label = label;
            this.folder = folder;
        }
    }

    private final Activity activity;
    private final boolean upload;
    private final Result result;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor(task -> new Thread(task, "local-files"));
    private final List<Root> roots = new ArrayList<>();
    private final List<File> excluded;
    private final Set<String> selected = new LinkedHashSet<>();
    private final Rows rows = new Rows();
    private List<SftpEntry> entries = new ArrayList<>();
    private File folder;
    private long ticket;

    private final ImageButton up;
    private final TextView path;
    private final TextView status;
    private final ListView list;
    private final Button confirm;
    private Button newFolder;

    LocalPicker(Activity activity, boolean upload, Result result) {
        super(activity, R.style.Theme_Netcatty_Dialog);
        this.activity = activity;
        this.upload = upload;
        this.result = result;
        excluded = SftpClient.privateFolders(activity);
        findRoots();
        requestWindowFeature(Window.FEATURE_NO_TITLE);

        VaultDialog.Panel panel = new VaultDialog.Panel(activity, 640);
        int padding = dp(12);
        panel.setPadding(padding, padding, padding, padding);
        panel.setClickable(true);

        LinearLayout heading = line();
        TextView title = VaultDialog.title(activity,
                upload ? Tr.t("Choose files to upload") : Tr.t("Choose where to save"));
        heading.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        heading.addView(VaultStyle.iconButton(activity, R.drawable.dock_close, Tr.t("Close"), this::cancel, false),
                new LinearLayout.LayoutParams(dp(44), dp(44)));
        panel.addView(heading, new LinearLayout.LayoutParams(-1, -2));

        HorizontalScrollView places = new HorizontalScrollView(activity);
        places.setHorizontalScrollBarEnabled(false);
        LinearLayout buttons = line();
        places.addView(buttons);
        up = VaultStyle.iconButton(activity, R.drawable.files_up, Tr.t("Parent folder"), () -> {
            if (!atRoot()) open(folder.getParentFile());
        }, false);
        add(buttons, up, dp(44));
        for (Root root : roots) {
            add(buttons, VaultStyle.button(activity, root.label, () -> open(root.folder), false), -2);
        }
        File downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        add(buttons, VaultStyle.button(activity, Tr.t("Downloads folder"), () -> open(downloads), false), -2);
        LinearLayout.LayoutParams placesSize = new LinearLayout.LayoutParams(-1, -2);
        placesSize.topMargin = dp(8);
        panel.addView(places, placesSize);

        path = text(13, VaultStyle.text(activity));
        path.setSingleLine(true);
        path.setEllipsize(TextUtils.TruncateAt.START);
        path.setPadding(0, dp(8), 0, dp(8));
        panel.addView(path, new LinearLayout.LayoutParams(-1, -2));

        FrameLayout body = new FrameLayout(activity);
        list = new ListView(activity);
        list.setDivider(null);
        list.setAdapter(rows);
        list.setItemsCanFocus(true);
        body.addView(list, new FrameLayout.LayoutParams(-1, -1));
        status = text(14, VaultStyle.muted(activity));
        status.setGravity(Gravity.CENTER);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        body.addView(status, new FrameLayout.LayoutParams(-1, -1));
        panel.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));

        // Always one row: stacked buttons would leave no room for the list on a phone held sideways.
        LinearLayout actions = line();
        action(actions, VaultStyle.button(activity, Tr.t("Cancel"), this::cancel, false));
        if (!upload) {
            newFolder = VaultStyle.button(activity, Tr.t("New folder"), this::askFolder, false);
            action(actions, newFolder);
        }
        confirm = VaultStyle.button(activity, upload ? Tr.t("Upload") : Tr.t("Save here"), this::confirm, true);
        action(actions, confirm);
        LinearLayout.LayoutParams actionsSize = new LinearLayout.LayoutParams(-1, -2);
        actionsSize.topMargin = dp(8);
        panel.addView(actions, actionsSize);

        FrameLayout root = new FrameLayout(activity);
        int margin = dp(8);
        root.setPadding(margin, margin, margin, margin);
        root.addView(panel, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER_HORIZONTAL));
        setContentView(root);
        Window window = getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setLayout(-1, -1);
        window.addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
        setOnDismissListener(ignored -> executor.shutdown());
        open(remembered(downloads));
    }

    private void findRoots() {
        File internal = Environment.getExternalStorageDirectory();
        roots.add(new Root(Tr.t("Internal storage"), internal));
        for (File own : activity.getExternalFilesDirs(null)) {
            if (own == null) continue;
            try {
                if (!Environment.isExternalStorageRemovable(own)) continue;
            } catch (IllegalArgumentException unknown) {
                continue;
            }
            int end = own.getPath().indexOf("/Android/data/");
            if (end > 0) roots.add(new Root(Tr.t("Removable storage"), new File(own.getPath().substring(0, end))));
        }
    }

    private boolean allowed(File candidate) {
        if (LocalFiles.withinAny(excluded, candidate)) return false;
        for (Root root : roots) if (LocalFiles.within(root.folder, candidate)) return true;
        return false;
    }

    private String preference() {
        return upload ? "upload_folder" : "download_folder";
    }

    private File remembered(File downloads) {
        SharedPreferences preferences = activity.getSharedPreferences(PREFS, Activity.MODE_PRIVATE);
        String saved = preferences.getString(preference(), null);
        File found = saved == null ? null : new File(saved);
        if (found != null && found.isDirectory() && allowed(found)) return found;
        return !upload && downloads.isDirectory() ? downloads : roots.get(0).folder;
    }

    private boolean atRoot() {
        for (Root root : roots) {
            if (LocalFiles.within(root.folder, folder) && LocalFiles.within(folder, root.folder)) return true;
        }
        return folder.getParentFile() == null || !allowed(folder.getParentFile());
    }

    @Override public void onBackPressed() {
        if (atRoot()) cancel();
        else open(folder.getParentFile());
    }

    private void open(File next) {
        if (executor.isShutdown()) return;
        folder = next;
        long current = ++ticket;
        selected.clear();
        entries = new ArrayList<>();
        path.setText(SftpPaths.display(next.getPath()));
        status.setText(Tr.t("Loading\u2026"));
        render(false);
        executor.execute(() -> {
            List<SftpEntry> found = allowed(next) ? LocalFiles.list(next, excluded) : null;
            boolean writable = next.canWrite();
            main.post(() -> {
                if (current != ticket || !isShowing()) return;
                if (found != null) {
                    entries = found;
                    activity.getSharedPreferences(PREFS, Activity.MODE_PRIVATE).edit()
                            .putString(preference(), next.getPath()).apply();
                }
                status.setText(found == null ? Tr.t("This folder cannot be read.")
                        : !upload && !writable ? Tr.t("This folder cannot be written to.")
                        : found.isEmpty() ? Tr.t("This folder is empty.") : "");
                render(found != null && (upload || writable));
                list.setSelection(0);
            });
        });
    }

    private void render(boolean usable) {
        status.setVisibility(status.length() == 0 ? View.GONE : View.VISIBLE);
        list.setVisibility(status.length() == 0 ? View.VISIBLE : View.INVISIBLE);
        enable(up, !atRoot());
        if (newFolder != null) enable(newFolder, usable);
        rows.notifyDataSetChanged();
        if (upload) count();
        else enable(confirm, usable);
    }

    private void count() {
        confirm.setText(selected.isEmpty() ? Tr.t("Upload") : Tr.f("Upload (%d)", selected.size()));
        enable(confirm, !selected.isEmpty());
    }

    private void toggle(String name) {
        if (!selected.remove(name)) selected.add(name);
        rows.notifyDataSetChanged();
        count();
    }

    private void confirm() {
        List<File> files = new ArrayList<>();
        if (upload) {
            for (String name : selected) files.add(new File(folder, name));
            if (files.isEmpty()) return;
        } else {
            files.add(folder);
        }
        dismiss();
        result.chosen(files);
    }

    private void askFolder() {
        File parent = folder;
        EditText field = new EditText(activity);
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        VaultStyle.styleField(field);
        new VaultDialog.Builder(activity).setTitle(Tr.t("New folder")).setView(field)
                .setNegativeButton(Tr.t("Cancel"), null)
                .setPositiveButton(Tr.t("Create"), (d, which) -> create(parent, field.getText().toString()))
                .show();
    }

    private void create(File parent, String name) {
        String problem = null;
        if (!SftpPaths.isNewName(name) || !LocalFiles.fileName(name).equals(name)) {
            problem = Tr.t("This name is not allowed.");
        } else {
            try {
                File target = LocalFiles.child(parent, name);
                if (target.exists()) problem = Tr.f("%s already exists.", SftpPaths.display(name));
                else if (!target.mkdir()) problem = Tr.t("This folder cannot be written to.");
                else open(target);
            } catch (IOException refused) {
                problem = Tr.t("This name is not allowed.");
            }
        }
        if (problem != null) {
            new VaultDialog.Builder(activity).setMessage(problem).setPositiveButton(Tr.t("OK"), null).show();
        }
    }

    private void action(LinearLayout row, Button button) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -1, 1);
        params.setMarginStart(row.getChildCount() == 0 ? 0 : dp(8));
        row.addView(button, params);
    }

    private void add(LinearLayout row, View view, int width) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(width, dp(44));
        params.setMarginEnd(dp(6));
        row.addView(view, params);
    }

    private LinearLayout line() {
        LinearLayout result = new LinearLayout(activity);
        result.setGravity(Gravity.CENTER_VERTICAL);
        return result;
    }

    private TextView text(int size, int color) {
        TextView result = new TextView(activity);
        result.setTextSize(size);
        result.setTextColor(color);
        return result;
    }

    private static void enable(View view, boolean value) {
        view.setEnabled(value);
        view.setAlpha(value ? 1f : 0.4f);
    }

    private int dp(int value) {
        return VaultStyle.dp(activity, value);
    }

    private final class Row {
        final LinearLayout view = line();
        final ImageView icon = new ImageView(activity);
        final TextView name = text(14, VaultStyle.text(activity));
        final TextView meta = text(12, VaultStyle.muted(activity));
        final CheckBox box = new CheckBox(activity);
        SftpEntry entry;

        Row() {
            view.setMinimumHeight(dp(56));
            view.setPadding(dp(8), dp(4), 0, dp(4));
            view.addView(icon, new LinearLayout.LayoutParams(dp(24), dp(24)));
            LinearLayout column = new LinearLayout(activity);
            column.setOrientation(LinearLayout.VERTICAL);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            name.setTypeface(Typeface.DEFAULT);
            meta.setSingleLine(true);
            column.addView(name);
            column.addView(meta);
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, -2, 1);
            size.leftMargin = dp(12);
            view.addView(column, size);
            VaultStyle.styleCheckBox(box);
            box.setVisibility(upload ? View.VISIBLE : View.GONE);
            box.setOnClickListener(ignored -> toggle(entry.name));
            view.addView(box, new LinearLayout.LayoutParams(dp(48), dp(48)));
            view.setClickable(true);
            view.setOnClickListener(ignored -> {
                if (entry.directory) open(new File(folder, entry.name));
                else if (upload) toggle(entry.name);
            });
            view.setTag(this);
        }

        void show(SftpEntry next) {
            entry = next;
            boolean chosen = selected.contains(next.name);
            view.setBackgroundColor(chosen ? VaultStyle.selected(activity) : 0);
            icon.setImageResource(next.directory ? R.drawable.files_folder : R.drawable.files_file);
            icon.setImageTintList(ColorStateList.valueOf(
                    next.directory ? VaultStyle.accent(activity) : VaultStyle.muted(activity)));
            icon.setContentDescription(next.directory ? Tr.t("Folder") : Tr.t("File"));
            name.setText(SftpPaths.display(next.name));
            Date date = new Date(next.modified);
            meta.setText((next.directory ? "" : SftpPaths.size(next.size) + " \u00b7 ")
                    + DateFormat.getDateFormat(activity).format(date) + " "
                    + DateFormat.getTimeFormat(activity).format(date));
            box.setChecked(chosen);
            box.setContentDescription(Tr.f("Select %s", SftpPaths.display(next.name)));
        }
    }

    private final class Rows extends BaseAdapter {
        @Override public int getCount() { return entries.size(); }
        @Override public Object getItem(int position) { return entries.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View recycled, ViewGroup parent) {
            Row row = recycled == null ? new Row() : (Row) recycled.getTag();
            row.show(entries.get(position));
            return row.view;
        }
    }
}
