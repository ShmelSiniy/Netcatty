# Netcatty for Android

This build requires Android 8.0 (API 26) or later and an up-to-date Android
System WebView for the terminal. It bundles the same xterm.js release as the
desktop project and uses an Android-native SSH transport.
It supports interactive SSH with a password, terminal shortcuts, server
fingerprint verification, and local saved hosts. Saved hosts contain the
address, port, and username. The app does not save SSH passwords.

On first connection, compare the SHA-256 fingerprint with the one supplied by
your server administrator before approving it. The app refuses a subsequent
connection if that endpoint presents a different host key.

Google Drive sync shares the desktop Netcatty vault. It imports direct SSH
profiles, plain-text snippets, and supported terminal settings. The Android app
does not resume running terminals, execute desktop scripts, import saved
passwords or private keys, or provide desktop features such as SFTP and plugins.

## Build a signed debug APK

From the repository root on x86-64 Linux, use JDK 17 or 21, Bash, curl, unzip,
and sha256sum. With Android Platform 35 and Build Tools 35.0.0 already
installed, set `ANDROID_HOME` to the SDK and run:

```sh
./android/build.sh
```

With no installed SDK, accept the
[Android SDK terms](https://developer.android.com/studio/terms), then run
`./android/build.sh --install-sdk`. The script downloads the pinned build
tools, checks their hashes, builds the APK, and verifies its alignment and
signature. It prints the APK path and its signing certificate fingerprints.
The output is `android/app/build/outputs/apk/debug/app-debug.apk`.

The script keeps the debug signing key in `android/.cache/debug.keystore`.
Keep this key if you need to install an update over a previous build or keep
an existing Android OAuth registration. A different signing key requires a
matching OAuth registration and cannot install over the existing package.

## Configure Google Drive authorization

1. Use the **same Google Cloud project as the desktop OAuth client**. Enable
   the Google Drive API and configure the OAuth consent screen in
   [Google Cloud](https://console.cloud.google.com/auth/overview). A different
   project cannot see the desktop app's private Drive folder.
2. Create an OAuth client of type **Android** for
   `io.github.shmelsiniy.netcatty.android`, using the SHA-1 of the APK's signing
   certificate printed by the build. If the Google Cloud app is in testing
   mode, add your Google account to its test users.
3. On a device with Google Play services, install the APK and tap **Connect
   Google Drive**. Choose the same Google account that you use on the PC and
   grant access.

Google Play services handles authorization using the Android package and
certificate. No OAuth client secret is needed in the APK. The app requests
`drive.appdata` and keeps the token in memory only while authorizing or syncing.

## Sync with the desktop app

1. Run Google Drive sync in Netcatty on the PC to create or update its encrypted
   `netcatty-vault.json` in Drive.
2. In **Settings**, tap **Download from PC** and enter the desktop sync
   passphrase. Find imported SSH profiles in **Hosts** and static text in
   **Snippets**.
   Supported font size, cursor, scrollback, and built-in theme settings apply on
   the next terminal connection. A later download replaces the imported copy
   and leaves locally saved Android hosts available. Android encrypts the
   imported copy with AndroidKeyStore and does not save the passphrase.
3. To send Android hosts back, save them in **Hosts**, choose
   **Send new hosts to PC** in **Settings**, then run sync on the PC again. Android only adds
   missing endpoints to the existing encrypted vault. Before writing, it
   checks on a temporary app-private Drive file that conditional updates reject
   stale versions. If Drive cannot confirm that behavior, or a concurrent
   change invalidates the version, Android stops the upload without overwriting
   the PC's data.

Sync is manual. Android does not upload snippet or terminal setting edits.
Rebuild and compatibility checks for the shared vault code are described in
[sync-source](sync-source/README.md).
