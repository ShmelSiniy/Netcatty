# Netcatty for Android

This build requires Android 8.0 (API 26) or later and an up-to-date Android
System WebView for the terminal. It bundles the same xterm.js release as the
desktop project and uses an Android-native SSH transport.
It supports interactive SSH with a password or an imported private key,
terminal shortcuts, server fingerprint verification, and local saved hosts.
Saved hosts contain the address, port, and username. The app does not save SSH
passwords or key passphrases.

On first connection, compare the SHA-256 fingerprint with the one supplied by
your server administrator before approving it. The app refuses a subsequent
connection if that endpoint presents a different host key.

Google Drive sync shares the desktop Netcatty vault. It imports direct SSH
profiles, plain-text snippets, and supported terminal settings. The Android app
does not sync running terminals, execute desktop scripts, download saved
passwords or private keys, or provide desktop features such as SFTP and plugins.

## Keychain and workspaces

Import an OpenSSH private key from **Keychain**. Choose it under **SSH
authentication** when opening a host and enter the key passphrase if required.
Android protects imported keys with AndroidKeyStore. Key selection applies to
that connection and keys stay on the device.

Open more hosts from **Vaults** while terminals are running. Switch via the
tabs or **Workspaces**. The app keeps up to four sessions open. With two or more
sessions, use **Split** to select a second panel. The layout stacks panels on
narrow screens and places them side by side on wide screens.

## AI provider

Open **Settings → AI providers**, enter an OpenAI-compatible HTTPS base URL,
the model ID, and an API key if required. Test the connection or save the settings
for manual chat in **Catty**. The app stores the provider settings encrypted on
the device. Only chat messages you submit are sent to the configured endpoint.
Catty does not read terminal content or run commands.

## Appearance

Open **Settings → Theme** and choose **Light** or **Dark**. Netcatty remembers
the selection on this device. Changing the theme reloads the app and asks for
confirmation if any SSH sessions are open. Terminal colors follow the synced
desktop terminal settings.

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
3. On a device with Google Play services, tap **Settings → Connect Google
   Drive** and grant access. To select the same account that you use on the PC
   explicitly, tap **Choose Google account**.
4. If authorization ends immediately after account selection, open
   **Settings → Google Drive setup**. Share the installed package name and
   signing certificate SHA-1 shown there with the owner of the desktop OAuth
   project so they can verify the Android client and consent settings.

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
