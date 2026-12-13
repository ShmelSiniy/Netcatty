#!/usr/bin/env bash
# Run from a checkout with JDK 17+, Node 22+, and repository npm dependencies.
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p ../.cache
work=$(mktemp -d ../.cache/vault-test.XXXXXXXX)
trap 'rm -rf "$work"' EXIT
jar=../.cache/android-json.jar
if [[ ! -f $jar ]]; then
    curl -fsSL https://repo.maven.apache.org/maven2/com/vaadin/external/google/android-json/0.0.20131108.vaadin1/android-json-0.0.20131108.vaadin1.jar -o "$jar"
fi
echo "dfb7bae2f404cfe0b72b4d23944698cb716b7665171812a0a4d0f5926c0fac79  $jar" | sha256sum -c -
javac -encoding UTF-8 -cp "$jar" -d "$work" DesktopVaultCheck.java DriveVaultClientCheck.java \
    ../app/src/main/java/io/github/shmelsiniy/netcatty/android/{DesktopVault,DriveVaultClient}.java
"${ESBUILD:-../../node_modules/.bin/esbuild}" check-crypto.mjs --bundle --platform=node --format=esm --outfile="$work/check.mjs"
export CLASSPATH="$work:$jar"
node "$work/check.mjs"
java io.github.shmelsiniy.netcatty.android.DriveVaultClientCheck
