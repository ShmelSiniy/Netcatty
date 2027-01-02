package io.github.shmelsiniy.netcatty.android;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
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
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;

final class SftpPanel extends LinearLayout {
    interface Host {
        void pick(SftpClient.Pick pick);
        void closeFiles();
    }

    private static final long TICK_MS = 250;

    private final Activity activity;
    private final Host host;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable tick = this::tick;
    private final Runnable changed = this::render;
    private SftpClient client;
    private List<SftpEntry> items = new ArrayList<>();
    private VaultDialog dialog;
    private VaultDialog conflictDialog;
    private boolean ticking;

    private final LinearLayout titleRow;
    private final TextView title;
    private final HorizontalScrollView toolbar;
    private final ImageButton up;
    private final ImageButton home;
    private final ImageButton refresh;
    private final ImageButton upload;
    private final ImageButton newFolder;
    private final ImageButton hidden;
    private final ImageButton sort;
    private final HorizontalScrollView selectionBar;
    private final TextView selectionCount;
    private final Button downloadSelected;
    private final Button deleteSelected;
    private final Button renameSelected;
    private final Button copySelected;
    private final Button propertiesSelected;
    private final TextView path;
    private final TextView limit;
    private final TextView notes;
    private final ListView list;
    private final LinearLayout message;
    private final TextView messageText;
    private final Button messageRetry;
    private final LinearLayout operationRow;
    private final TextView operationText;
    private final LinearLayout transferHeader;
    private final TextView transferTitle;
    private final Button clearFinished;
    private final ListView transferList;
    private final Files files = new Files();
    private final Transfers transfers = new Transfers();

    SftpPanel(Activity activity, Host host) {
        super(activity);
        this.activity = activity;
        this.host = host;
        setOrientation(VERTICAL);
        setBackgroundColor(VaultStyle.surface(activity));

        titleRow = line();
        title = text(15, VaultStyle.text(activity));
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setPadding(dp(12), 0, dp(8), 0);
        titleRow.addView(title, new LayoutParams(0, -2, 1));
        titleRow.addView(VaultStyle.iconButton(activity, R.drawable.dock_close, Tr.t("Close files"),
                host::closeFiles, false), new LayoutParams(dp(44), dp(44)));
        addView(titleRow, new LayoutParams(-1, -2));

        toolbar = new HorizontalScrollView(activity);
        toolbar.setHorizontalScrollBarEnabled(false);
        LinearLayout tools = line();
        tools.setPadding(dp(4), dp(2), dp(4), dp(2));
        toolbar.addView(tools);
        up = tool(tools, R.drawable.files_up, Tr.t("Parent folder"),
                () -> client.go(SftpPaths.parent(client.path), false));
        home = tool(tools, R.drawable.files_home, Tr.t("Home folder"), () -> client.go(client.home, false));
        refresh = tool(tools, R.drawable.files_refresh, Tr.t("Refresh"), () -> client.refresh());
        upload = tool(tools, R.drawable.files_upload, Tr.t("Upload files"), () -> host.pick(
                new SftpClient.Pick(client, SftpClient.PICK_UPLOAD, client.path, null, null)));
        newFolder = tool(tools, R.drawable.files_new_folder, Tr.t("New folder"), this::askFolder);
        hidden = tool(tools, R.drawable.files_hidden, Tr.t("Show hidden files"), () -> {
            client.showHidden = !client.showHidden;
            client.selected.clear();
            render();
        });
        sort = tool(tools, R.drawable.files_sort, Tr.t("Sort"), this::askSort);
        addView(toolbar, new LayoutParams(-1, -2));

        selectionBar = new HorizontalScrollView(activity);
        selectionBar.setHorizontalScrollBarEnabled(false);
        LinearLayout actions = line();
        actions.setPadding(dp(8), dp(2), dp(8), dp(2));
        selectionBar.addView(actions);
        selectionCount = text(14, VaultStyle.text(activity));
        selectionCount.setPadding(0, 0, dp(8), 0);
        actions.addView(selectionCount);
        downloadSelected = action(actions, Tr.t("Download"), () -> download(selection()));
        deleteSelected = action(actions, Tr.t("Delete"), () -> askDelete(selection()));
        renameSelected = action(actions, Tr.t("Rename"), () -> askRename(selection().get(0)));
        copySelected = action(actions, Tr.t("Copy path"), () -> copy(selection()));
        propertiesSelected = action(actions, Tr.t("Properties"), () -> properties(selection().get(0)));
        action(actions, Tr.t("Done"), () -> {
            client.selected.clear();
            render();
        });
        addView(selectionBar, new LayoutParams(-1, -2));

        path = text(13, VaultStyle.text(activity));
        path.setSingleLine(true);
        path.setEllipsize(TextUtils.TruncateAt.START);
        path.setGravity(Gravity.CENTER_VERTICAL);
        path.setPadding(dp(12), 0, dp(12), 0);
        path.setBackground(VaultStyle.background(activity, VaultStyle.control(activity),
                VaultStyle.border(activity), 8));
        path.setClickable(true);
        path.setFocusable(true);
        path.setOnClickListener(view -> askPath());
        LayoutParams pathSize = new LayoutParams(-1, dp(44));
        pathSize.setMargins(dp(8), 0, dp(8), dp(4));
        addView(path, pathSize);

        limit = text(12, VaultStyle.muted(activity));
        limit.setText(Tr.f("Only the first %d entries are shown.", SftpOps.MAX_LISTED));
        limit.setPadding(dp(12), 0, dp(12), dp(4));
        limit.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        addView(limit, new LayoutParams(-1, -2));

        notes = text(12, VaultStyle.muted(activity));
        notes.setPadding(dp(12), 0, dp(12), dp(4));
        addView(notes, new LayoutParams(-1, -2));

        FrameLayout body = new FrameLayout(activity);
        list = new ListView(activity);
        list.setDivider(null);
        list.setAdapter(files);
        list.setOnItemClickListener((parent, view, position, id) -> tap(items.get(position)));
        list.setOnItemLongClickListener((parent, view, position, id) -> {
            toggle(items.get(position));
            return true;
        });
        body.addView(list, new FrameLayout.LayoutParams(-1, -1));
        message = new LinearLayout(activity);
        message.setOrientation(VERTICAL);
        message.setGravity(Gravity.CENTER);
        message.setPadding(dp(16), dp(16), dp(16), dp(16));
        messageText = text(14, VaultStyle.muted(activity));
        messageText.setGravity(Gravity.CENTER);
        messageText.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        message.addView(messageText, new LayoutParams(-1, -2));
        messageRetry = VaultStyle.button(activity, Tr.t("Retry"), () -> client.refresh(), false);
        LayoutParams retrySize = new LayoutParams(-2, -2);
        retrySize.topMargin = dp(12);
        message.addView(messageRetry, retrySize);
        body.addView(message, new FrameLayout.LayoutParams(-1, -1));
        addView(body, new LayoutParams(-1, 0, 1));

        operationRow = line();
        operationRow.setPadding(dp(12), dp(2), dp(8), dp(2));
        operationText = text(13, VaultStyle.text(activity));
        operationRow.addView(operationText, new LayoutParams(0, -2, 1));
        operationRow.addView(VaultStyle.button(activity, Tr.t("Cancel"), () -> client.cancelOperation(), false),
                new LayoutParams(-2, dp(44)));
        addView(operationRow, new LayoutParams(-1, -2));

        transferHeader = line();
        transferHeader.setPadding(dp(12), dp(4), dp(8), dp(2));
        transferTitle = text(14, VaultStyle.text(activity));
        transferTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        transferHeader.addView(transferTitle, new LayoutParams(0, -2, 1));
        clearFinished = VaultStyle.button(activity, Tr.t("Clear finished"), () -> client.clearFinished(), false);
        transferHeader.addView(clearFinished, new LayoutParams(-2, dp(44)));
        addView(transferHeader, new LayoutParams(-1, -2));
        transferList = new ListView(activity);
        transferList.setDivider(null);
        transferList.setAdapter(transfers);
        transferList.setItemsCanFocus(true);
        addView(transferList, new LayoutParams(-1, 0));
    }

    void bind(SftpClient next, String name, boolean closable) {
        title.setText(Tr.f("Files \u00b7 %s", SftpPaths.display(name == null ? "" : name)));
        titleRow.setVisibility(closable ? VISIBLE : GONE);
        if (next == client) return;
        unbind();
        client = next;
        if (client == null) return;
        client.listener = changed;
        client.ensureLoaded();
        render();
        int position = client.scrollPosition;
        int offset = client.scrollOffset;
        list.post(() -> list.setSelectionFromTop(position, offset));
    }

    void unbind() {
        if (client == null) return;
        View first = list.getChildAt(0);
        client.scrollPosition = list.getFirstVisiblePosition();
        client.scrollOffset = first == null ? 0 : first.getTop() - list.getPaddingTop();
        if (client.listener == changed) client.listener = null;
        client = null;
        items = new ArrayList<>();
        files.notifyDataSetChanged();
        transfers.notifyDataSetChanged();
        stopTick();
        dismiss();
    }

    boolean clearSelection() {
        if (client == null || client.selected.isEmpty()) return false;
        client.selected.clear();
        render();
        return true;
    }

    private void dismiss() {
        if (dialog != null) dialog.dismiss();
        dialog = null;
        if (conflictDialog != null) {
            conflictDialog.setOnDismissListener(null);
            conflictDialog.dismiss();
            conflictDialog = null;
        }
    }

    @Override protected void onDetachedFromWindow() {
        unbind();
        super.onDetachedFromWindow();
    }

    @Override public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        if (visible) post(this::prompts);
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        post(this::sizeTransfers);
    }

    private void render() {
        if (client == null) return;
        boolean ready = client.connected && client.path != null;
        boolean idle = ready && client.operation == null;
        String shown = client.path == null ? "" : SftpPaths.display(client.path);
        if (!shown.contentEquals(path.getText())) {
            path.setText(shown);
            list.setSelection(0);
        }
        path.setContentDescription(Tr.f("Current folder %s, tap to type a path", shown));
        path.setEnabled(ready);
        items = client.visible();
        client.selected.retainAll(names(items));
        files.notifyDataSetChanged();
        boolean selecting = !client.selected.isEmpty();
        toolbar.setVisibility(selecting ? GONE : VISIBLE);
        selectionBar.setVisibility(selecting ? VISIBLE : GONE);
        selectionCount.setText(Tr.f("%d selected", client.selected.size()));
        downloadSelected.setEnabled(idle);
        deleteSelected.setEnabled(idle);
        copySelected.setEnabled(ready);
        renameSelected.setEnabled(idle && client.selected.size() == 1);
        propertiesSelected.setEnabled(ready && client.selected.size() == 1);
        enable(up, ready && !"/".equals(client.path));
        enable(home, ready && client.home != null);
        enable(refresh, ready && !client.loading);
        enable(upload, idle && client.loaded());
        enable(newFolder, idle && client.loaded());
        enable(hidden, ready);
        enable(sort, ready);
        hidden.setSelected(client.showHidden);
        hidden.setContentDescription(client.showHidden ? Tr.t("Hide hidden files") : Tr.t("Show hidden files"));
        hidden.setImageResource(client.showHidden ? R.drawable.files_visible : R.drawable.files_hidden);

        String status = null;
        if (!client.connected) status = Tr.t("Files are available once the terminal is connected.");
        else if (client.loading && !client.loaded()) status = Tr.t("Loading\u2026");
        else if (client.error != null) status = client.error;
        else if (items.isEmpty()) status = Tr.t("This folder is empty.");
        limit.setVisibility(client.loaded() && client.truncated ? VISIBLE : GONE);
        String note = "";
        if (client.loaded() && client.shellMode) note = Tr.t("No SFTP server found, using shell commands");
        if (client.loaded() && client.unusable > 0) {
            note += (note.isEmpty() ? "" : "\n") + Tr.f("Names that cannot be shown: %d", client.unusable);
        }
        notes.setText(note);
        notes.setVisibility(note.isEmpty() ? GONE : VISIBLE);
        message.setVisibility(status == null ? GONE : VISIBLE);
        list.setVisibility(status == null ? VISIBLE : INVISIBLE);
        messageText.setText(status == null ? "" : status);
        messageRetry.setVisibility(client.connected && !client.loading && client.error != null ? VISIBLE : GONE);

        operationRow.setVisibility(client.operation == null ? GONE : VISIBLE);
        renderOperation();

        int active = 0;
        boolean finished = false;
        for (SftpClient.Transfer item : client.transfers) {
            if (item.finished()) finished = true;
            else active++;
        }
        transferHeader.setVisibility(client.transfers.isEmpty() ? GONE : VISIBLE);
        transferList.setVisibility(client.transfers.isEmpty() ? GONE : VISIBLE);
        transferTitle.setText(Tr.f("Transfers (%d active)", active));
        clearFinished.setVisibility(finished ? VISIBLE : GONE);
        transfers.notifyDataSetChanged();
        sizeTransfers();
        if (client.busy()) startTick();
        else stopTick();
        post(this::prompts);
    }

    private void renderOperation() {
        if (client.operation == null) return;
        long count = client.operationCount;
        operationText.setText(count > 0 ? client.operation + " " + count : client.operation);
    }

    private void sizeTransfers() {
        if (client == null) return;
        int wanted = client.transfers.size() * dp(76);
        int limit = getHeight() > 0 ? getHeight() * 2 / 5 : dp(152);
        int height = Math.min(wanted, Math.max(dp(76), limit));
        ViewGroup.LayoutParams params = transferList.getLayoutParams();
        if (params.height != height) {
            params.height = height;
            transferList.setLayoutParams(params);
        }
    }

    private void startTick() {
        if (ticking) return;
        ticking = true;
        handler.postDelayed(tick, TICK_MS);
    }

    private void stopTick() {
        ticking = false;
        handler.removeCallbacks(tick);
    }

    private void tick() {
        if (client == null || !client.busy()) {
            ticking = false;
            return;
        }
        renderOperation();
        for (int i = 0; i < transferList.getChildCount(); i++) {
            Object holder = transferList.getChildAt(i).getTag();
            if (holder instanceof TransferRow) ((TransferRow) holder).progress();
        }
        handler.postDelayed(tick, TICK_MS);
    }

    private void prompts() {
        if (client == null || !isShown() || activity.isFinishing()) return;
        if (client.notice != null) {
            String text = client.notice;
            client.notice = null;
            show(new VaultDialog.Builder(activity).setMessage(text).setPositiveButton(Tr.t("OK"), null));
            return;
        }
        if (conflictDialog != null || (dialog != null && dialog.isShowing())) return;
        for (SftpClient.Transfer item : client.transfers) {
            if (item.state == SftpClient.State.CONFLICT) {
                askConflict(item);
                return;
            }
        }
    }

    private void askConflict(SftpClient.Transfer item) {
        SftpClient owner = client;
        CheckBox all = new CheckBox(activity);
        all.setText(Tr.t("Apply to all"));
        all.setTextColor(VaultStyle.text(activity));
        all.setMinHeight(dp(48));
        VaultStyle.styleCheckBox(all);
        String name = SftpPaths.display(item.name);
        String text = item.conflictLink
                ? Tr.f("%s is a symbolic link. Replacing removes the link and leaves its target unchanged.", name)
                : item.conflictDirectory ? Tr.f("A folder named %s already exists.", name)
                : Tr.f("%s already exists.", name);
        VaultDialog.Builder builder = new VaultDialog.Builder(activity)
                .setTitle(Tr.t("File already exists"))
                .setMessage(text + "\n" + SftpPaths.display(item.remote))
                .setView(all)
                .setNegativeButton(Tr.t("Skip"),
                        (d, which) -> owner.resolve(item, SftpClient.Policy.SKIP, all.isChecked()))
                .setNeutralButton(Tr.t("Keep both"),
                        (d, which) -> owner.resolve(item, SftpClient.Policy.KEEP, all.isChecked()));
        if (!item.conflictDirectory && !(item.upload && item.folder)) {
            builder.setPositiveButton(Tr.t("Replace"),
                    (d, which) -> owner.resolve(item, SftpClient.Policy.REPLACE, all.isChecked()));
        }
        conflictDialog = builder.setCancelable(false).create();
        conflictDialog.setOnDismissListener(d -> {
            conflictDialog = null;
            post(this::prompts);
        });
        conflictDialog.show();
    }

    private void show(VaultDialog.Builder builder) {
        dialog = builder.show();
        dialog.setOnDismissListener(d -> post(this::prompts));
    }

    private void tap(SftpEntry entry) {
        if (!client.selected.isEmpty()) {
            toggle(entry);
            return;
        }
        if (!addressable(entry)) return;
        String target = SftpPaths.join(client.path, entry.name);
        if (entry.directory) {
            client.go(target, false);
            return;
        }
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        if (entry.link) {
            labels.add(Tr.t("Open as folder"));
            actions.add(() -> client.go(target, true));
        }
        List<SftpEntry> one = new ArrayList<>();
        one.add(entry);
        if (client.operation == null) {
            labels.add(Tr.t("Download"));
            actions.add(() -> download(one));
            labels.add(Tr.t("Rename"));
            actions.add(() -> askRename(entry));
            labels.add(Tr.t("Delete"));
            actions.add(() -> askDelete(one));
        }
        labels.add(Tr.t("Copy path"));
        actions.add(() -> copy(one));
        labels.add(Tr.t("Properties"));
        actions.add(() -> properties(entry));
        labels.add(Tr.t("Select"));
        actions.add(() -> toggle(entry));
        show(new VaultDialog.Builder(activity).setTitle(SftpPaths.display(entry.name))
                .setItems(labels.toArray(new String[0]), (d, index) -> {
                    if (client != null) actions.get(index).run();
                })
                .setNegativeButton(Tr.t("Cancel"), null));
    }

    private boolean addressable(SftpEntry entry) {
        if (SftpPaths.isAddressable(entry.name)) return true;
        show(new VaultDialog.Builder(activity)
                .setMessage(Tr.t("This name is not valid UTF-8 and cannot be handled by the app."))
                .setPositiveButton(Tr.t("OK"), null));
        return false;
    }

    private void toggle(SftpEntry entry) {
        if (!addressable(entry)) return;
        if (!client.selected.remove(entry.name)) client.selected.add(entry.name);
        render();
    }

    private List<SftpEntry> selection() {
        List<SftpEntry> result = new ArrayList<>();
        for (SftpEntry entry : items) if (client.selected.contains(entry.name)) result.add(entry);
        return result;
    }

    private static List<String> names(List<SftpEntry> entries) {
        List<String> result = new ArrayList<>();
        for (SftpEntry entry : entries) result.add(entry.name);
        return result;
    }

    private void download(List<SftpEntry> chosen) {
        if (chosen.isEmpty()) return;
        boolean single = chosen.size() == 1 && !chosen.get(0).directory;
        host.pick(new SftpClient.Pick(client, single ? SftpClient.PICK_SAVE : SftpClient.PICK_TREE,
                client.path, chosen, null));
        client.selected.clear();
        render();
    }

    private void copy(List<SftpEntry> chosen) {
        List<String> paths = new ArrayList<>();
        for (SftpEntry entry : chosen) paths.add(SftpPaths.join(client.path, entry.name));
        activity.getSystemService(ClipboardManager.class)
                .setPrimaryClip(ClipData.newPlainText("path", String.join("\n", paths)));
        client.selected.clear();
        render();
    }

    private EditText field(String value) {
        EditText field = new EditText(activity);
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setSaveEnabled(false);
        VaultStyle.styleField(field);
        field.setText(value);
        field.setSelection(field.length());
        return field;
    }

    private void askPath() {
        if (client == null || !client.connected || client.path == null) return;
        SftpClient owner = client;
        String current = owner.path;
        EditText field = field(current);
        show(new VaultDialog.Builder(activity).setTitle(Tr.t("Go to folder")).setView(field)
                .setNegativeButton(Tr.t("Cancel"), null)
                .setPositiveButton(Tr.t("Open"), (d, which) -> {
                    String value = field.getText().toString();
                    if (!value.isEmpty() && owner.home != null) {
                        owner.go(SftpPaths.typed(current, owner.home, value), true);
                    }
                }));
    }

    private void askFolder() {
        SftpClient owner = client;
        String directory = owner.path;
        EditText field = field("");
        show(new VaultDialog.Builder(activity).setTitle(Tr.t("New folder")).setView(field)
                .setNegativeButton(Tr.t("Cancel"), null)
                .setPositiveButton(Tr.t("Create"), (d, which) -> {
                    String name = field.getText().toString();
                    if (SftpPaths.isNewName(name)) owner.newFolder(directory, name);
                    else refuseName(owner);
                }));
    }

    private void askRename(SftpEntry entry) {
        SftpClient owner = client;
        String directory = owner.path;
        EditText field = field(entry.name);
        show(new VaultDialog.Builder(activity).setTitle(Tr.t("Rename")).setView(field)
                .setNegativeButton(Tr.t("Cancel"), null)
                .setPositiveButton(Tr.t("Rename"), (d, which) -> {
                    String name = field.getText().toString();
                    if (name.equals(entry.name)) return;
                    if (SftpPaths.isNewName(name)) owner.rename(directory, entry.name, name);
                    else refuseName(owner);
                }));
    }

    private void refuseName(SftpClient owner) {
        owner.notice = Tr.t("This name is not allowed.");
        post(this::prompts);
    }

    private void askDelete(List<SftpEntry> chosen) {
        if (chosen.isEmpty()) return;
        SftpClient owner = client;
        String directory = owner.path;
        StringBuilder text = new StringBuilder();
        int folders = 0;
        for (SftpEntry entry : chosen) if (entry.directory && !entry.link) folders++;
        if (chosen.size() == 1) {
            text.append(Tr.f("Delete %s?", SftpPaths.display(chosen.get(0).name)));
        } else {
            text.append(Tr.f("Delete %d items?", chosen.size()));
            for (int i = 0; i < Math.min(5, chosen.size()); i++) {
                text.append('\n').append(SftpPaths.display(chosen.get(i).name));
            }
            if (chosen.size() > 5) text.append("\n\u2026");
        }
        if (folders > 0) text.append("\n\n").append(Tr.f("Folders deleted with everything inside: %d", folders));
        show(new VaultDialog.Builder(activity).setTitle(Tr.t("Delete")).setMessage(text.toString())
                .setNegativeButton(Tr.t("Cancel"), null)
                .setPositiveButton(Tr.t("Delete"), (d, which) -> owner.delete(directory, chosen))
                .setDestructive(android.content.DialogInterface.BUTTON_POSITIVE));
    }

    private void askSort() {
        SftpClient owner = client;
        String[] labels = {Tr.t("Name (A to Z)"), Tr.t("Name (Z to A)"), Tr.t("Size (largest first)"),
                Tr.t("Date (newest first)")};
        show(new VaultDialog.Builder(activity).setTitle(Tr.t("Sort"))
                .setSingleChoiceItems(labels, owner.sort, (d, index) -> {
                    owner.sort = index;
                    d.dismiss();
                    if (client == owner) render();
                })
                .setNegativeButton(Tr.t("Cancel"), null));
    }

    private String date(long millis) {
        if (millis <= 0) return "";
        Date value = new Date(millis);
        return DateFormat.getDateFormat(activity).format(value) + " " + DateFormat.getTimeFormat(activity).format(value);
    }

    private void properties(SftpEntry entry) {
        SftpClient owner = client;
        String full = SftpPaths.join(owner.path, entry.name);
        StringBuilder text = new StringBuilder()
                .append(Tr.f("Name: %s", SftpPaths.display(entry.name))).append('\n')
                .append(Tr.f("Path: %s", SftpPaths.display(full))).append('\n')
                .append(Tr.f("Type: %s", entry.link ? Tr.t("Symbolic link")
                        : entry.directory ? Tr.t("Folder") : Tr.t("File"))).append('\n')
                .append(Tr.f("Size: %1$s (%2$d bytes)", SftpPaths.size(entry.size), entry.size)).append('\n')
                .append(Tr.f("Modified: %s", date(entry.modified))).append('\n')
                .append(Tr.f("Permissions: %1$s (%2$s)",
                        SftpPaths.mode(entry.permissions, entry.directory, entry.link),
                        Integer.toOctalString(entry.permissions))).append('\n')
                .append(Tr.f("Owner: %1$d, group: %2$d", entry.owner, entry.group));
        show(new VaultDialog.Builder(activity).setTitle(Tr.t("Properties")).setMessage(text.toString())
                .setPositiveButton(Tr.t("Close"), null));
        if (!entry.link) return;
        VaultDialog shown = dialog;
        owner.linkTarget(full, target -> {
            if (target != null && shown.isShowing()) {
                shown.setMessage(text + "\n" + Tr.f("Link target: %s", SftpPaths.display(target)));
            }
        });
    }

    private String describe(SftpClient.Transfer item) {
        String amount = item.total >= 0
                ? Tr.f("%1$s of %2$s", SftpPaths.size(item.done), SftpPaths.size(item.total))
                : SftpPaths.size(item.done);
        switch (item.state) {
            case QUEUED:
                return Tr.t("Waiting");
            case RUNNING: {
                if (!item.note.isEmpty()) return item.note;
                long elapsed = Math.max(1, SystemClock.elapsedRealtime() - item.started);
                String percent = item.total > 0 ? Math.min(100, item.done * 100 / item.total) + "% \u00b7 " : "";
                return percent + amount + " \u00b7 " + Tr.f("%s/s", SftpPaths.size(item.done * 1000 / elapsed));
            }
            case DONE: {
                String done = Tr.f("Done \u00b7 %s", SftpPaths.size(item.done));
                return item.note.isEmpty() ? done : done + " \u00b7 " + item.note;
            }
            case FAILED:
                return item.note.isEmpty() ? Tr.t("Failed") : Tr.f("Failed: %s", item.note);
            case CANCELLED:
                return Tr.t("Cancelled");
            case SKIPPED:
                return Tr.t("Skipped");
            default:
                return Tr.t("File already exists");
        }
    }

    private void act(SftpClient.Transfer item) {
        if (client == null) return;
        if (item.state == SftpClient.State.FAILED || item.state == SftpClient.State.CANCELLED) {
            if (!client.retry(item)) {
                host.pick(new SftpClient.Pick(client, SftpClient.PICK_SAVE, null, null, item));
            }
        } else if (item.state == SftpClient.State.CONFLICT) {
            askConflict(item);
        } else {
            client.cancel(item);
        }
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

    private ImageButton tool(LinearLayout row, int icon, String description, Runnable action) {
        ImageButton button = VaultStyle.iconButton(activity, icon, description, () -> {
            if (client != null) action.run();
        }, false);
        LayoutParams params = new LayoutParams(dp(44), dp(44));
        params.setMarginEnd(dp(4));
        row.addView(button, params);
        return button;
    }

    private Button action(LinearLayout row, String label, Runnable action) {
        Button button = VaultStyle.button(activity, label, () -> {
            if (client != null) action.run();
        }, false);
        LayoutParams params = new LayoutParams(-2, dp(48));
        params.setMarginEnd(dp(6));
        row.addView(button, params);
        return button;
    }

    private static void enable(View view, boolean value) {
        view.setEnabled(value);
        view.setAlpha(value ? 1f : 0.4f);
    }

    private int dp(int value) {
        return VaultStyle.dp(activity, value);
    }

    private final class EntryRow {
        final LinearLayout view = line();
        final ImageView icon = new ImageView(activity);
        final TextView name = text(14, VaultStyle.text(activity));
        final TextView meta = text(12, VaultStyle.muted(activity));

        EntryRow() {
            view.setMinimumHeight(dp(56));
            view.setPadding(dp(12), dp(6), dp(12), dp(6));
            view.addView(icon, new LayoutParams(dp(24), dp(24)));
            LinearLayout column = new LinearLayout(activity);
            column.setOrientation(VERTICAL);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            meta.setSingleLine(true);
            meta.setEllipsize(TextUtils.TruncateAt.END);
            column.addView(name);
            column.addView(meta);
            LayoutParams size = new LayoutParams(0, -2, 1);
            size.leftMargin = dp(12);
            view.addView(column, size);
            view.setTag(this);
        }

        void show(SftpEntry entry) {
            boolean chosen = client != null && client.selected.contains(entry.name);
            view.setBackgroundColor(chosen ? VaultStyle.selected(activity) : 0);
            view.setSelected(chosen);
            icon.setImageResource(chosen ? R.drawable.files_check : entry.link ? R.drawable.files_link
                    : entry.directory ? R.drawable.files_folder : R.drawable.files_file);
            icon.setImageTintList(ColorStateList.valueOf(chosen || entry.directory
                    ? VaultStyle.accent(activity) : VaultStyle.muted(activity)));
            icon.setContentDescription(entry.link ? Tr.t("Symbolic link")
                    : entry.directory ? Tr.t("Folder") : Tr.t("File"));
            name.setText(SftpPaths.display(entry.name));
            StringBuilder details = new StringBuilder();
            if (!entry.directory && !entry.link) details.append(SftpPaths.size(entry.size)).append(" \u00b7 ");
            details.append(date(entry.modified));
            if (list.getWidth() >= dp(360)) {
                details.append(" \u00b7 ").append(SftpPaths.mode(entry.permissions, entry.directory, entry.link));
            }
            meta.setText(details);
        }
    }

    private final class Files extends BaseAdapter {
        @Override public int getCount() { return items.size(); }
        @Override public Object getItem(int position) { return items.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View recycled, ViewGroup parent) {
            EntryRow row = recycled == null ? new EntryRow() : (EntryRow) recycled.getTag();
            row.show(items.get(position));
            return row.view;
        }
    }

    private final class TransferRow {
        final LinearLayout view = line();
        final TextView name = text(13, VaultStyle.text(activity));
        final TextView state = text(12, VaultStyle.muted(activity));
        final ProgressBar bar = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        final Button button = VaultStyle.button(activity, "", () -> {}, false);
        SftpClient.Transfer item;

        TransferRow() {
            view.setMinimumHeight(dp(76));
            view.setPadding(dp(12), dp(4), dp(8), dp(4));
            LinearLayout column = new LinearLayout(activity);
            column.setOrientation(VERTICAL);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            state.setMaxLines(2);
            state.setEllipsize(TextUtils.TruncateAt.END);
            bar.setMax(1000);
            bar.setProgressTintList(ColorStateList.valueOf(VaultStyle.accent(activity)));
            bar.setProgressBackgroundTintList(ColorStateList.valueOf(VaultStyle.border(activity)));
            column.addView(name);
            column.addView(state);
            column.addView(bar, new LayoutParams(-1, dp(6)));
            view.addView(column, new LayoutParams(0, -2, 1));
            button.setOnClickListener(ignored -> {
                if (item != null) act(item);
            });
            LayoutParams size = new LayoutParams(-2, dp(48));
            size.leftMargin = dp(8);
            view.addView(button, size);
            view.setTag(this);
        }

        void show(SftpClient.Transfer next) {
            item = next;
            String label = SftpPaths.display(item.name) + (item.folder ? "/" : "");
            name.setText((item.upload ? "\u2191 " : "\u2193 ") + label);
            name.setContentDescription(item.upload ? Tr.f("Upload of %s", label) : Tr.f("Download of %s", label));
            SftpClient.State current = item.state;
            boolean retry = current == SftpClient.State.FAILED || current == SftpClient.State.CANCELLED;
            boolean over = current == SftpClient.State.DONE || current == SftpClient.State.SKIPPED;
            button.setVisibility(over ? GONE : VISIBLE);
            button.setText(retry ? Tr.t("Retry") : current == SftpClient.State.CONFLICT ? Tr.t("Choose")
                    : Tr.t("Cancel"));
            progress();
        }

        void progress() {
            if (item == null) return;
            state.setText(describe(item));
            bar.setVisibility(item.state == SftpClient.State.RUNNING ? VISIBLE : GONE);
            bar.setIndeterminate(item.total < 0);
            if (item.total > 0) bar.setProgress((int) Math.min(1000, item.done * 1000 / item.total));
        }
    }

    private final class Transfers extends BaseAdapter {
        @Override public int getCount() { return client == null ? 0 : client.transfers.size(); }
        @Override public Object getItem(int position) { return client.transfers.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View recycled, ViewGroup parent) {
            TransferRow row = recycled == null ? new TransferRow() : (TransferRow) recycled.getTag();
            row.show(client.transfers.get(position));
            return row.view;
        }
    }
}
