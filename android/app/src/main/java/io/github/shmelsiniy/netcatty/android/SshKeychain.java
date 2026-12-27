package io.github.shmelsiniy.netcatty.android;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ContentResolver;
import android.content.Intent;
import android.net.Uri;
import android.text.InputFilter;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Activity-owned local SSH keys. Passphrases are never stored with a key; hosts may remember them. */
final class SshKeychain implements AutoCloseable {
    private static final int PICK_KEY = 4022;
    private final Activity activity;
    private final SshKeyStore store;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private List<SshKeyStore.Entry> entries = new ArrayList<>();
    private SshKeyStore.Entry selected;
    private String pendingKeyId;
    private boolean entriesLoaded;
    private Button selector;
    private EditText secret;
    private LinearLayout container;
    private boolean closed;
    private Runnable selectionChanged = () -> {};

    SshKeychain(Activity activity) {
        this.activity = activity;
        store = new SshKeyStore(activity.getApplicationContext());
        refresh();
    }

    void render(LinearLayout content) {
        content.addView(VaultStyle.button(activity, Tr.t("+ Import SSH key"), this::pick, true));
        content.addView(text(Tr.t("Keys stay encrypted on this device. Choose a key when connecting to a host."), 14));
        container = new LinearLayout(activity);
        container.setOrientation(LinearLayout.VERTICAL);
        content.addView(container);
        showEntries();
    }

    private TextView text(String value, int size) {
        TextView view = new TextView(activity);
        view.setText(value);
        view.setTextColor(size > 14 ? VaultStyle.text(activity) : VaultStyle.muted(activity));
        view.setTextSize(size);
        int space = VaultStyle.dp(activity, 8);
        view.setPadding(0, space, 0, space);
        return view;
    }

    private void showEntries() {
        if (container == null) return;
        container.removeAllViews();
        if (entries.isEmpty()) container.addView(text(Tr.t("No SSH keys on this device"), 15));
        for (SshKeyStore.Entry entry : entries) {
            LinearLayout row = new LinearLayout(activity);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            LinearLayout details = new LinearLayout(activity);
            details.setOrientation(LinearLayout.VERTICAL);
            details.addView(text(entry.label, 16));
            details.addView(text(Tr.t(entry.type), 13));
            row.addView(details, new LinearLayout.LayoutParams(0, -2, 1));
            Button remove = VaultStyle.button(activity, Tr.t("Remove"), () -> confirmRemove(entry), false);
            VaultStyle.makeDestructive(remove);
            row.addView(remove);
            container.addView(row);
        }
    }

    private void confirmRemove(SshKeyStore.Entry entry) {
        new VaultDialog.Builder(activity).setTitle(Tr.f("Remove %s?", entry.label))
                .setMessage(Tr.t("This deletes the local copy. The original file stays in place."))
                .setNegativeButton(Tr.t("Cancel"), null)
                .setPositiveButton(Tr.t("Remove"), (dialog, which) -> worker.execute(() -> {
                    try {
                        store.remove(entry.id);
                        reload();
                    } catch (Exception failure) {
                        report(Tr.t("Could not remove the SSH key."));
                    }
                })).setDestructive(android.content.DialogInterface.BUTTON_POSITIVE).show();
    }

    private void pick() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                .putExtra(Intent.EXTRA_LOCAL_ONLY, true);
        try {
            activity.startActivityForResult(intent, PICK_KEY);
        } catch (ActivityNotFoundException unavailable) {
            report(Tr.t("No document picker is available."));
        }
    }

    boolean onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode != PICK_KEY) return false;
        Uri uri = data == null ? null : data.getData();
        if (closed || resultCode != Activity.RESULT_OK || uri == null) return true;
        if (!ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())) {
            report(Tr.t("Choose a local file from the document picker."));
            return true;
        }
        EditText name = new EditText(activity);
        name.setSingleLine(true);
        name.setHint(Tr.t("Key name"));
        name.setFilters(new InputFilter[] { new InputFilter.LengthFilter(80) });
        VaultStyle.styleField(name);
        new VaultDialog.Builder(activity).setTitle(Tr.t("Import SSH private key"))
                .setMessage(Tr.t("Choose an OpenSSH, PEM, or PuTTY PPK private key. Encrypted keys require a passphrase when connecting."))
                .setView(name).setNegativeButton(Tr.t("Cancel"), null)
                .setPositiveButton(Tr.t("Import"), (dialog, which) -> {
                    String label = name.getText().toString().replaceAll("\\p{Cntrl}", "").trim();
                    if (label.isEmpty()) {
                        report(Tr.t("Enter a key name to import."));
                        return;
                    }
                    for (SshKeyStore.Entry entry : entries) {
                        if (entry.label.equalsIgnoreCase(label)) {
                            report(Tr.t("Choose a different key name."));
                            return;
                        }
                    }
                    worker.execute(() -> {
                        try (InputStream input = activity.getContentResolver().openInputStream(uri)) {
                            store.add(label, input);
                            reload();
                            report(Tr.t("SSH key imported. Select it under Authentication when connecting."));
                        } catch (Exception | LinkageError failure) {
                            report(Tr.t("Import failed. Choose a supported OpenSSH, PEM, or PPK private key up to 64 KiB."));
                        }
                    });
                }).show();
        return true;
    }

    View selector(EditText passwordField) {
        secret = passwordField;
        selector = VaultStyle.button(activity, Tr.t("Authentication: Password"), this::choose, false);
        return selector;
    }

    private void choose() {
        List<SshKeyStore.Entry> options = entries;
        String[] names = new String[options.size() + 1];
        names[0] = Tr.t("Password");
        for (int i = 0; i < options.size(); i++) names[i + 1] = options.get(i).label;
        new VaultDialog.Builder(activity).setTitle(Tr.t("SSH authentication"))
                .setItems(names, (dialog, index) -> select(index == 0 ? null : options.get(index - 1)))
                .setNeutralButton(Tr.t("Import key"), (dialog, which) -> pick())
                .setNegativeButton(Tr.t("Cancel"), null).show();
    }

    void onSelectionChanged(Runnable listener) {
        selectionChanged = listener;
    }

    SshTerminalSession.KeySource savedKey(String id) {
        for (SshKeyStore.Entry entry : entries) {
            if (entry.id.equals(id)) return store.source(entry.id);
        }
        return null;
    }

    void resetSelection() {
        select(null);
    }

    void restoreSelection(String id) {
        pendingKeyId = id;
        selected = null;
        if (id == null) select(null);
        else if (entriesLoaded) resolvePendingKey();
        else {
            selector.setText(Tr.t("Loading saved SSH key…"));
            selectionChanged.run();
        }
    }

    String selectedKeyId() {
        return selected == null ? null : selected.id;
    }

    boolean isSavedKeyUnavailable() {
        return pendingKeyId != null && selected == null;
    }

    private void resolvePendingKey() {
        if (pendingKeyId == null) return;
        for (SshKeyStore.Entry entry : entries) {
            if (pendingKeyId.equals(entry.id)) {
                select(entry);
                return;
            }
        }
        selected = null;
        selector.setText(Tr.t("Saved SSH key unavailable — choose a key"));
        secret.setText("");
        selectionChanged.run();
    }

    private void select(SshKeyStore.Entry entry) {
        pendingKeyId = null;
        selected = entry;
        secret.setText("");
        String caption = entry == null ? Tr.t("SSH password") : Tr.t("Key passphrase (if encrypted)");
        secret.setContentDescription(caption);
        if (secret.getParent() instanceof LinearLayout) {
            LinearLayout form = (LinearLayout) secret.getParent();
            for (int i = 0; i < form.getChildCount(); i++) {
                View child = form.getChildAt(i);
                if (child instanceof TextView && child.getLabelFor() == secret.getId()) {
                    ((TextView) child).setText(caption);
                }
            }
        }
        selector.setText(entry == null ? Tr.t("Authentication: Password") : Tr.f("SSH key: %s", entry.label));
        selectionChanged.run();
    }

    SshTerminalSession.KeySource selectedKey() {
        return selected == null ? null : store.source(selected.id);
    }

    private void refresh() {
        worker.execute(() -> {
            try {
                reload();
            } catch (Exception failure) {
                report(Tr.t("Could not unlock the local SSH keychain."));
            }
        });
    }

    private void reload() throws Exception {
        List<SshKeyStore.Entry> updated = store.list();
        activity.runOnUiThread(() -> {
            if (closed) return;
            entries = updated;
            entriesLoaded = true;
            if (selected != null && entries.stream().noneMatch(entry -> entry.id.equals(selected.id))) {
                pendingKeyId = selected.id;
                selected = null;
            }
            resolvePendingKey();
            showEntries();
        });
    }

    private void report(String message) {
        activity.runOnUiThread(() -> {
            if (!closed) Toast.makeText(activity, message, Toast.LENGTH_LONG).show();
        });
    }

    @Override public void close() {
        closed = true;
        worker.shutdownNow();
    }
}
