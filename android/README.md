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

GitHub Gist, WebDAV and S3 can import the encrypted desktop Netcatty vault.
WebDAV requires HTTPS and Basic authentication. S3 requires HTTPS, path-style
access, a region, bucket and access keys. Imports are read-only and credentials
are not persisted. Sync the PC first, then download on Android using the same
sync passphrase. Google Drive is hidden in this branch.
These imports include direct SSH profiles, plain-text snippets, and supported terminal settings. The Android app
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

## Import a GitHub Gist vault

1. Sync GitHub Gist in Netcatty on the PC to create or update the encrypted
   `netcatty-vault.json` in your unlisted Gist.
2. On Android, open **Settings → GitHub Gist → Connect GitHub**. Copy the
   activation code, open GitHub, sign in with the same account, and approve
   access. Return to Netcatty.
3. Tap **Download from GitHub** and enter the PC sync passphrase. The download
   updates the imported hosts, snippets and terminal settings on Android.

GitHub Gist supports downloads to Android. The GitHub token stays in memory
for the current app session. If browser authorization is unavailable, choose
**Use GitHub access token** and enter a classic personal access token with the
`gist` scope. Builds use the desktop app's public OAuth client ID by default.
To use another GitHub OAuth app, enable its Device Flow and set
`VITE_SYNC_GITHUB_CLIENT_ID` before building.

## Import from WebDAV or S3

Sync the desktop vault to the provider first. In Android Settings, enter the
same endpoint and account settings, then download with the desktop sync
passphrase. S3 currently uses path-style requests; WebDAV uses Basic
authentication. The imported copy replaces previously imported desktop data,
while locally saved Android hosts remain available.
