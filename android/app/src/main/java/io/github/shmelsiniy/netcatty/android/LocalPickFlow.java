package io.github.shmelsiniy.netcatty.android;

import android.Manifest;
import android.app.Activity;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;

import java.io.File;
import java.util.List;

/** Decides how local files are chosen for a transfer: the in-app picker, or the system one. */
final class LocalPickFlow {
    interface Host {
        /** Whether a terminal still holds this file client. */
        boolean holds(SftpClient client);

        void systemPick(SftpClient.Pick pick);
    }

    /** Kept across activities: the pick that continues once access to files has been granted. */
    private static SftpClient.Pick waiting;

    private final Activity activity;
    private final Host host;
    private Dialog shown;
    private boolean settingsOnly;

    LocalPickFlow(Activity activity, Host host) {
        this.activity = activity;
        this.host = host;
    }

    void start(SftpClient.Pick pick) {
        waiting = null;
        dismiss();
        if (granted()) browse(pick);
        else ask(pick);
    }

    private boolean granted() {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        return activity.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void ask(SftpClient.Pick pick) {
        shown = new VaultDialog.Builder(activity)
                .setTitle(Tr.t("Choose files inside Netcatty"))
                .setMessage(Tr.t("With access to files, Netcatty shows its own file picker: you stay in the app and "
                        + "the connection is not interrupted. The system picker is a separate app, and some devices "
                        + "drop the connection while it is open."))
                .setPositiveButton(Tr.t("Allow"), (dialog, which) -> request(pick))
                .setNeutralButton(Tr.t("System picker"), (dialog, which) -> system(pick))
                .setNegativeButton(Tr.t("Cancel"), null)
                .show();
    }

    private void request(SftpClient.Pick pick) {
        waiting = pick;
        if (Build.VERSION.SDK_INT >= 30) {
            Uri self = Uri.fromParts("package", activity.getPackageName(), null);
            if (!settings(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, self))
                    && !settings(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))) {
                waiting = null;
                system(pick);
            }
        } else if (settingsOnly && settings(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", activity.getPackageName(), null)))) {
            settingsOnly = false;
        } else {
            activity.requestPermissions(new String[] {Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE}, SftpClient.PICK_ACCESS);
        }
    }

    private boolean settings(Intent screen) {
        try {
            activity.startActivityForResult(screen, SftpClient.PICK_ACCESS);
            return true;
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            return false;
        }
    }

    /** Called when the settings screen or the permission request is over. */
    void returned() {
        SftpClient.Pick pick = waiting;
        waiting = null;
        if (pick == null || !host.holds(pick.client)) return;
        if (granted()) {
            browse(pick);
            return;
        }
        // Android no longer shows the request once it was refused for good.
        if (Build.VERSION.SDK_INT < 30
                && !activity.shouldShowRequestPermissionRationale(Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
            settingsOnly = true;
        }
        ask(pick);
    }

    private void system(SftpClient.Pick pick) {
        if (!host.holds(pick.client)) return;
        if (pick.code != SftpClient.PICK_UPLOAD) {
            host.systemPick(pick);
            return;
        }
        String[] kinds = {Tr.t("Files"), Tr.t("Folder")};
        shown = new VaultDialog.Builder(activity)
                .setTitle(Tr.t("What to upload"))
                .setItems(kinds, (dialog, index) -> {
                    if (!host.holds(pick.client)) return;
                    host.systemPick(index == 0 ? pick : new SftpClient.Pick(pick.client, SftpClient.PICK_FOLDER,
                            pick.directory, null, null));
                })
                .setNegativeButton(Tr.t("Cancel"), null)
                .show();
    }

    private void browse(SftpClient.Pick pick) {
        if (!host.holds(pick.client)) return;
        boolean upload = pick.code == SftpClient.PICK_UPLOAD;
        shown = new LocalPicker(activity, upload, files -> deliver(pick, files));
        shown.show();
    }

    private void deliver(SftpClient.Pick pick, List<File> files) {
        if (!host.holds(pick.client)) return;
        if (pick.code == SftpClient.PICK_UPLOAD) pick.client.uploadFiles(files, pick.directory);
        else if (pick.retry != null) pick.client.retryInto(pick.retry, files.get(0));
        else pick.client.downloadTo(pick.directory, pick.items, files.get(0));
    }

    void dismiss() {
        if (shown != null) shown.dismiss();
        shown = null;
    }
}
