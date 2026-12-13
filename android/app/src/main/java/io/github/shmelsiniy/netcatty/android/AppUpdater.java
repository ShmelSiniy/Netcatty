package io.github.shmelsiniy.netcatty.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.graphics.Typeface;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Checks releases in the Android fork and opens Android's package installer. */
final class AppUpdater implements AutoCloseable {
    private static final String API = "https://api.github.com/repos/ShmelSiniy/Netcatty/releases?per_page=100";
    private static final long MAX_APK = 100L * 1024 * 1024;
    private final Activity activity;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile boolean closed;
    private boolean busy;
    private boolean awaitingPermission;
    private AlertDialog progress;

    AppUpdater(Activity activity) { this.activity = activity; }

    void check(boolean manual) {
        if (busy || closed) return;
        busy = true;
        if (manual) showProgress("Checking for updates…");
        worker.execute(() -> {
            try {
                JSONArray releases = new JSONArray(readText(API));
                int[] current = version(BuildConfig.VERSION_NAME);
                int[] newest = current;
                String name = null;
                String url = null;
                for (int i = 0; i < releases.length(); i++) {
                    JSONObject release = releases.getJSONObject(i);
                    if (release.optBoolean("draft")) continue;
                    String tag = release.optString("tag_name");
                    if (!tag.matches("android-v[0-9]+\\.[0-9]+\\.[0-9]+")) continue;
                    int[] candidate = version(tag.substring(9));
                    if (compare(candidate, newest) <= 0) continue;
                    JSONArray assets = release.optJSONArray("assets");
                    if (assets == null) continue;
                    for (int j = 0; j < assets.length(); j++) {
                        JSONObject asset = assets.getJSONObject(j);
                        String assetName = asset.optString("name");
                        String assetUrl = asset.optString("browser_download_url");
                        if (assetName.equals("Netcatty-Android-" + tag.substring(9) + ".apk")
                                && assetUrl.startsWith("https://github.com/ShmelSiniy/Netcatty/releases/download/")) {
                            newest = candidate;
                            name = tag.substring(9);
                            url = assetUrl;
                            break;
                        }
                    }
                }
                String foundName = name;
                String foundUrl = url;
                main.post(() -> {
                    if (closed) return;
                    busy = false;
                    dismissProgress();
                    if (foundUrl != null) showUpdate(foundName, foundUrl);
                    else if (manual) message("Updates", "You have the latest Android version.");
                });
            } catch (Exception failure) {
                main.post(() -> {
                    if (closed) return;
                    busy = false;
                    dismissProgress();
                    if (manual) message("Updates", "Could not check for updates. Check your connection and try again.");
                });
            }
        });
    }

    private void showUpdate(String version, String url) {
        android.widget.LinearLayout content = new android.widget.LinearLayout(activity);
        content.setOrientation(android.widget.LinearLayout.VERTICAL);
        int padding = VaultStyle.dp(activity, 24);
        content.setPadding(padding, padding, padding, padding);
        content.setBackground(VaultStyle.glass(activity, true));

        android.widget.TextView heading = new android.widget.TextView(activity);
        heading.setText("Update available");
        heading.setTextSize(22);
        heading.setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD);
        heading.setTextColor(VaultStyle.text(activity));
        content.addView(heading);

        android.widget.TextView detail = new android.widget.TextView(activity);
        detail.setText("Netcatty " + BuildConfig.VERSION_NAME + "  →  " + version
                + "\n\nDownload the update and install it with Android?");
        detail.setTextSize(15);
        detail.setTextColor(VaultStyle.muted(activity));
        detail.setPadding(0, VaultStyle.dp(activity, 12), 0, VaultStyle.dp(activity, 16));
        content.addView(detail);

        AlertDialog dialog = new AlertDialog.Builder(activity).setView(content).create();
        content.addView(VaultStyle.button(activity, "Download and install", () -> {
            dialog.dismiss();
            download(url);
        }, true));
        content.addView(VaultStyle.button(activity, "Later", dialog::dismiss, false));
        dialog.show();
    }

    private void download(String url) {
        if (busy || closed) return;
        busy = true;
        showProgress("Downloading update…");
        worker.execute(() -> {
            File temp = new File(activity.getCacheDir(), "update-download.apk");
            try {
                HttpURLConnection connection = connect(url);
                if (connection.getResponseCode() != 200) throw new java.io.IOException();
                try (InputStream input = connection.getInputStream();
                     FileOutputStream output = new FileOutputStream(temp)) {
                    byte[] buffer = new byte[16384];
                    long total = 0;
                    int count;
                    while ((count = input.read(buffer)) != -1) {
                        total += count;
                        if (total > MAX_APK || closed) throw new java.io.IOException();
                        output.write(buffer, 0, count);
                    }
                } finally {
                    connection.disconnect();
                }
                verify(temp);
                File destination = new File(activity.getCacheDir(), "update.apk");
                if (!temp.renameTo(destination)) throw new java.io.IOException();
                main.post(() -> {
                    if (closed) return;
                    busy = false;
                    dismissProgress();
                    install();
                });
            } catch (Exception failure) {
                temp.delete();
                main.post(() -> {
                    if (closed) return;
                    busy = false;
                    dismissProgress();
                    message("Update", "Download failed or the APK signature does not match this installation.");
                });
            }
        });
    }

    private void install() {
        if (closed) return;
        if (!activity.getPackageManager().canRequestPackageInstalls()) {
            awaitingPermission = true;
            new AlertDialog.Builder(activity).setTitle("Allow installation")
                    .setMessage("Allow Netcatty to install updates in Android settings, then return to the app.")
                    .setNegativeButton("Cancel", (dialog, which) -> awaitingPermission = false)
                    .setPositiveButton("Settings", (dialog, which) -> {
                        try {
                            activity.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:" + activity.getPackageName())));
                        } catch (Exception failure) {
                            awaitingPermission = false;
                            message("Update", "Could not open Android installation settings.");
                        }
                    }).show();
            return;
        }
        awaitingPermission = false;
        Uri uri = Uri.parse("content://" + activity.getPackageName() + ".updates/update.apk");
        Intent intent = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            activity.startActivity(intent);
        } catch (Exception failure) {
            message("Update", "Could not open the Android package installer.");
        }
    }

    void onResume() {
        if (awaitingPermission && activity.getPackageManager().canRequestPackageInstalls()) install();
    }

    @SuppressWarnings("deprecation")
    private void verify(File file) throws Exception {
        PackageManager manager = activity.getPackageManager();
        int flags = Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
        PackageInfo downloaded = manager.getPackageArchiveInfo(file.getAbsolutePath(), flags);
        PackageInfo installed = manager.getPackageInfo(activity.getPackageName(), flags);
        if (downloaded == null || !activity.getPackageName().equals(downloaded.packageName)) throw new SecurityException();
        long newCode = Build.VERSION.SDK_INT >= 28 ? downloaded.getLongVersionCode() : downloaded.versionCode;
        long currentCode = Build.VERSION.SDK_INT >= 28 ? installed.getLongVersionCode() : installed.versionCode;
        if (newCode <= currentCode) throw new SecurityException();
        Signature[] oldSignatures = Build.VERSION.SDK_INT >= 28 ? installed.signingInfo.getApkContentsSigners() : installed.signatures;
        Signature[] newSignatures = Build.VERSION.SDK_INT >= 28 ? downloaded.signingInfo.getApkContentsSigners() : downloaded.signatures;
        if (oldSignatures == null || newSignatures == null || !Arrays.equals(oldSignatures, newSignatures)) {
            throw new SecurityException();
        }
    }

    private static int[] version(String value) {
        String[] parts = value.split("\\.");
        if (parts.length != 3) throw new IllegalArgumentException();
        return new int[] {Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2])};
    }

    private static int compare(int[] first, int[] second) {
        for (int i = 0; i < 3; i++) {
            if (first[i] != second[i]) return Integer.compare(first[i], second[i]);
        }
        return 0;
    }

    private static HttpURLConnection connect(String address) throws Exception {
        for (int i = 0; i < 6; i++) {
            URL url = new URL(address);
            String host = url.getHost();
            if (!"https".equals(url.getProtocol())
                    || !(host.equals("api.github.com") || host.equals("github.com")
                    || host.equals("release-assets.githubusercontent.com"))) throw new java.io.IOException();
            HttpURLConnection connection = (HttpURLConnection) url.openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(30000);
            connection.setRequestProperty("Accept", "application/vnd.github+json");
            connection.setRequestProperty("User-Agent", "Netcatty-Android");
            int status = connection.getResponseCode();
            if (status >= 300 && status < 400) {
                String location = connection.getHeaderField("Location");
                connection.disconnect();
                if (location == null) throw new java.io.IOException();
                address = new URL(url, location).toString();
                continue;
            }
            return connection;
        }
        throw new java.io.IOException();
    }

    private static String readText(String address) throws Exception {
        HttpURLConnection connection = connect(address);
        try {
            if (connection.getResponseCode() != 200) throw new java.io.IOException();
            try (InputStream input = connection.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (out.size() + count > 4 * 1024 * 1024) throw new java.io.IOException();
                    out.write(buffer, 0, count);
                }
                return out.toString("UTF-8");
            }
        } finally {
            connection.disconnect();
        }
    }

    private void showProgress(String text) {
        progress = new AlertDialog.Builder(activity).setMessage(text).setCancelable(false).show();
    }

    private void dismissProgress() {
        if (progress != null) progress.dismiss();
        progress = null;
    }

    private void message(String title, String text) {
        new AlertDialog.Builder(activity).setTitle(title).setMessage(text).setPositiveButton("OK", null).show();
    }

    @Override public void close() {
        closed = true;
        dismissProgress();
        worker.shutdownNow();
        main.removeCallbacksAndMessages(null);
    }
}
