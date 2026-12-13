#!/usr/bin/env bash
# Linux x86_64. Requires JDK 17 or 21, curl, unzip and sha256sum.
set -euo pipefail
cd "$(dirname "$0")"
umask 077
cache="$PWD/.cache"
mkdir -p "$cache"

download() {
    local url="$1" digest="$2" file="$cache/${1##*/}"
    if [[ -f "$file" ]] && printf '%s  %s\n' "$digest" "$file" | sha256sum -c -; then
        return
    fi
    curl --fail --location --retry 3 "$url" -o "$file.part"
    printf '%s  %s\n' "$digest" "$file.part" | sha256sum -c -
    mv "$file.part" "$file"
}

if [[ -z "${ANDROID_HOME:-}" ]]; then
    export ANDROID_HOME="$cache/sdk"
    if [[ ! -f "$ANDROID_HOME/platforms/android-35/android.jar" || ! -x "$ANDROID_HOME/build-tools/35.0.0/apksigner" ]]; then
        if [[ "${1:-}" != --install-sdk ]]; then
            echo 'Set ANDROID_HOME to an SDK with Android 35 and Build Tools 35.0.0.' >&2
            echo 'Or run ./android/build.sh --install-sdk after accepting the Android SDK license at https://developer.android.com/studio/terms' >&2
            exit 1
        fi
        base=https://dl.google.com/android/repository
        download "$base/platform-35_r02.zip" 0988cacad01b38a18a47bac14a0695f246bc76c1b06c0eeb8eb0dc825ab0c8e0
        download "$base/build-tools_r35_linux.zip" bd3a4966912eb8b30ed0d00b0cda6b6543b949d5ffe00bea54c04c81e1561d88
        mkdir -p "$ANDROID_HOME"/{platforms,build-tools}
        unzip -qo "$cache/platform-35_r02.zip" -d "$ANDROID_HOME/platforms"
        if [[ ! -x "$ANDROID_HOME/build-tools/35.0.0/apksigner" ]]; then
            unzip -qo "$cache/build-tools_r35_linux.zip" -d "$ANDROID_HOME/build-tools"
            mv -T "$ANDROID_HOME/build-tools/android-15" "$ANDROID_HOME/build-tools/35.0.0"
        fi
    fi
fi

if [[ ! -x "$cache/gradle-8.9/bin/gradle" ]]; then
    download https://downloads.gradle.org/distributions/gradle-8.9-bin.zip d725d707bfabd4dfdc958c624003b3c80accc03f7037b5122c4b1d0ef15cecab
    unzip -qo "$cache/gradle-8.9-bin.zip" -d "$cache"
fi

if [[ ! -f "$cache/debug.keystore" ]]; then
    keytool -genkeypair -keystore "$cache/debug.keystore" -storepass android -keypass android \
        -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=Android Debug,O=Android,C=US"
fi
"$cache/gradle-8.9/bin/gradle" :app:assembleDebug
apk=app/build/outputs/apk/debug/app-debug.apk
tools="$ANDROID_HOME/build-tools/35.0.0"
"$tools/zipalign" -c 4 "$apk"
"$tools/apksigner" verify --verbose --print-certs "$apk"
echo "$PWD/$apk"
