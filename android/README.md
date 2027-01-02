# Netcatty for Android

A native Android SSH client that works with hosts, snippets and terminal
settings from desktop Netcatty. This page describes version **0.10.4**. Get the APK from
[Releases](https://github.com/ShmelSiniy/Netcatty/releases) and install it over
an earlier release to keep your data. The app is not on Google Play.

| Hosts | Terminal | Key panel |
|---|---|---|
| <img src="docs/screenshots/hosts.png" width="240" alt="Host list with search"> | <img src="docs/screenshots/terminal.png" width="240" alt="SSH terminal with server statistics"> | <img src="docs/screenshots/keys.png" width="240" alt="Full key panel"> |

| AI | Settings | Disconnected |
|---|---|---|
| <img src="docs/screenshots/ai.png" width="240" alt="AI panel with the keyboard open"> | <img src="docs/screenshots/appearance.png" width="240" alt="Appearance settings"> | <img src="docs/screenshots/disconnected.png" width="240" alt="Window shown after the connection is lost"> |

The AI panel in landscape:

<img src="docs/screenshots/ai-landscape.png" width="640" alt="AI panel in landscape with the keyboard open">

The screenshots show made-up hosts and a demo server.

## Overview

This build requires Android 8.0 (API 26) or later and an up-to-date Android
System WebView for the terminal. It bundles the same xterm.js release as the
desktop project and uses an Android-native SSH transport.
It supports interactive SSH with a password or an imported private key,
terminal shortcuts, server fingerprint verification, and local saved hosts.
Saved hosts contain the address, port, and username. SSH passwords and key
passphrases are not saved unless you tick **Remember credentials for this host**,
which is off by default. The secret is then encrypted with AndroidKeyStore on
the device, along with the choice of SSH key, when you connect or save the host.
The password field stays empty; leave it that way to use the saved secret. To
forget it, untick the box and connect or save the host, or remove the host.

Update checks, automatic and manual, offer only the latest full release, never a
pre-release.

On first connection, compare the SHA-256 fingerprint with the one supplied by
your server administrator before approving it. The app refuses a subsequent
connection if that endpoint presents a different host key.

The icon next to **+ New Host** selects several hosts to open or remove at once.
Long-press it to see its name.

## Import from the desktop app

GitHub Gist, WebDAV and S3 can import the encrypted desktop Netcatty vault.
WebDAV requires HTTPS and Basic authentication. S3 requires HTTPS, path-style
access, a region, bucket and access keys. Imports are read-only. GitHub
authorization is stored encrypted on the device; WebDAV and S3 credentials are
kept for the current app session. Sync the PC first, then download on Android
using the same sync passphrase. Google Drive is hidden in this branch.
These imports include direct SSH profiles, plain-text snippets, and supported terminal settings. The Android app
does not sync running terminals, execute desktop scripts, download saved
passwords or private keys, or provide desktop features such as plugins.

## Files over SFTP

Tap the folder icon in the dock of a connected terminal. On tablets the files
open in a side panel next to the terminal, on phones in a separate tab. SFTP runs
inside the SSH connection that is already open and verified, so nothing is asked
again. Files open only when you tap the icon.

Servers without SFTP, such as routers with Entware, work too: the app then uses
ordinary shell commands over the same connection and says so in the panel. This
needs a POSIX shell; a router's own command line is not enough. In this mode,
names containing line breaks are not shown, only counted.

You can upload and download files and folders, create folders, rename and
delete. Long-press an entry to select several.

Local files are chosen in the app's own picker, if you allow access to files
(asked at the first transfer; Android 11 and later call it access to all files).
The app then stays in the foreground, which matters on devices such as Huawei
tablets that cut the connection of an app in the background. Without that access,
choose **System picker**: Android's own picker works and needs no permission, but
it is a separate app. A download never overwrites a local file; a taken name gets
a number. The app's own private folders are not offered.

Transfers continue in the background while the connection lasts. An upload, and a
download made with the in-app picker, is written under a temporary name and
renamed when it is complete. A folder is never merged into or put in place of an
existing one: skip it or keep both. Links and special files are skipped. If the
connection drops midway, a hidden `.netcatty-*.part` file or folder may stay on
the server until the transfer is retried.

## Keychain and workspaces

Import an OpenSSH private key from **Keychain**. Choose it under **SSH
authentication** when opening a host and enter the key passphrase if required.
Android protects imported keys with AndroidKeyStore. Key selection applies to
that connection and keys stay on the device.

The dock at the bottom of a terminal holds the sessions and the shortcut keys.
Use the back button to return to the vaults, or **+** to open the host list
while terminals are running. Switch sessions by tapping their pills or from
**Sessions**, and close the active one with the x on its pill. The app keeps up
to four sessions open.

The row under the pills has icons for AI, snippets and paste, followed by the
keys you picked. The grid button replaces the soft keyboard with the full key
panel; press it again (now a keyboard icon) to get the keyboard back. **Back**
closes the panel. **Customize** at the top of the panel chooses the keys shown
in the row. `ctrl` and `alt` stay on until tapped again. Arrows, page up, page
down and delete repeat while held.

While you type a command, up to three matching single-line snippets appear above
the dock. Tap one to complete the command; press Enter yourself to run it.

The server icon on a session pill blinks while a command runs and stays steady
when the shell is ready for the next one, also on sessions in the background.
The app recognizes the prompt by its appearance, so inside `tmux` or `screen`
the icon may keep blinking.

With two or more sessions, use the split icon in the panel to choose a second
terminal. **Split layout** places the terminals side by side or one above the
other, and the divider resizes them. **AI layout** does the same for the AI
panel.

A long press in a terminal selects text. Drag the handles to adjust the
selection and use **Copy** or **Paste** in the floating menu.

Pinch the terminal to change its font size. The app remembers the size for new
sessions; you can also set it in **Settings → Appearance**.

When a connection ends or fails, a window over the terminal shows the reason.
**Start over** reconnects in the same place and asks for a password or passphrase
only if none is saved or the saved one was rejected. **Close** closes the
session. If the server disappears without closing the connection, this can take
about 30 seconds.

The bar above the terminal shows Linux server statistics: CPU usage and core
count, memory, disk, system-wide file descriptors (shortened, for example
`1.8K/∞`), download and upload speed, and latency. It updates about every five
seconds. The app detects the Linux distribution after connecting
and uses the detected icon unless a manual icon was selected on the PC. A
foreground service keeps the network awake while SSH sessions are open in the
background. If the system still drops a connection there, the app reconnects once
when you return, provided the login is saved or the key has no passphrase; the
server then starts a new shell. The app then shows why the connection was lost
and how long after you left the app it happened. If the system stops the whole
app, its sessions end. **Settings → Background connections** opens the battery
settings. It can also request the battery optimization exemption and, on Huawei
and Honor, open the app launch settings.

## AI provider

Open **Settings → AI providers**, choose the OpenAI-compatible or Anthropic
Messages API format, and enter the HTTPS base URL, model ID and API key. Test or
save the settings, then open the **AI** tab for chat. **Reasoning effort** sets
the level for models that support it; otherwise keep the provider default. Settings are encrypted on
the device. The provider receives your messages and up to ten previous exchanges.

Use the AI icon in the terminal dock to open or close the chat panel. It opens
above the terminal in portrait and beside it in landscape. On a phone it takes
the terminal's place while you type, and the terminal returns when the keyboard
closes. Sending a message closes the keyboard. The header holds the permission
mode, **New chat** and **AI settings**. The active
terminal's visible output is included automatically in the next request. This
output is sent to the configured provider and can contain
sensitive information; previous exchanges can also include earlier terminal output
and tool results. The AI can use the active SSH session with these modes:

- **Observer** reads permitted terminal context and does not run commands.
- **Confirm** asks before each command. On a standard Bash or BusyBox ash prompt
  it can use a best-effort prompt check; check that the shell is idle and the
  command line is empty before approving.
- **Auto** runs commands without a separate approval when the terminal appears
  to be ready. Like the desktop prompt detection, the fallback for an ordinary
  Bash prompt is a best-effort estimate.

Commands run in the current terminal and their output is returned to the model.
The provider must support tool calls. Shells whose prompt cannot be recognized
may be unable to run commands. **Stop AI** cancels the AI request; a command already
sent can continue, and can be interrupted with Ctrl+C in the terminal.

AI settings also offer **Codex** and **Claude Code** buttons that insert their
commands into the connected SSH terminal. These agents must already be installed
and authenticated on the server. Review the command and press Enter to run it.

## AI agent: Auto mode and shell integration

Selecting **Auto** in the AI panel asks for confirmation (terminal output can contain prompt injection; Auto runs commands without asking). The mode resets to Confirm on a new chat or when the terminal changes.

Auto needs no manual setup. The first command in each shell asks for one confirmation; it also tags that bash shell's prompt (`PS1`, current shell only, not persisted) with OSC 133 markers carrying a per-session secret. Later commands in that shell then run without asking. A nested SSH/su/sudo shell or a shell that resets `PS1` is not tagged, so Auto asks again instead of running on another host. Non-bash shells, and bash without bracketed paste (by default older than 5.1), ask every time.

## Appearance

**Settings → Appearance** contains:

- **Theme:** system, light or dark mode.
- **Light theme** and **Dark theme:** the theme presets from the desktop app.
- **Accent color:** from the theme or your own choice.
- **Terminal theme:** automatic, which follows the synced desktop settings, or a
  specific theme. It applies to open terminals immediately.
- **Terminal font size:** 8 to 32, 11 by default. The size synced from the
  desktop app is not used.
- **Language:** English (default), Russian or Simplified Chinese.

Changing the app theme or language closes open terminals; the app asks first.

## Build a signed debug APK

From the repository root on x86-64 Linux, use JDK 17 or 21, Bash, curl, unzip,
and sha256sum. With Android Platform 35 and Build Tools 35.0.0 already
installed, set `ANDROID_HOME` to the SDK and run:

```sh
./android/build.sh --debug
```

With no installed SDK, accept the
[Android SDK terms](https://developer.android.com/studio/terms), then run
`./android/build.sh --install-sdk --debug`. The script downloads the pinned build
tools, checks their hashes, builds the APK, and verifies its alignment and
signature. It prints the APK path and its signing certificate fingerprints.
The output is `android/app/build/outputs/apk/debug/app-debug.apk`. The debug
build has its own application ID (`io.github.shmelsiniy.netcatty.android.debug`)
and is labelled **Netcatty Debug**, so it installs next to the release app and
keeps separate data.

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

GitHub Gist supports downloads to Android. The GitHub token is stored encrypted
on the device and restored after restarting the app. **Disconnect GitHub**
removes the stored authorization. If browser authorization is unavailable, choose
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
