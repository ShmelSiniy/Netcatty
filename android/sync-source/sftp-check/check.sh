#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "$0")/../../.." && pwd)"
source_dir="$root/android/app/src/main/java/io/github/shmelsiniy/netcatty/android"
checks="$root/android/sync-source/sftp-check"
build_dir="$(mktemp -d)"
trap 'rm -rf "$build_dir"' EXIT
javac -encoding UTF-8 -d "$build_dir" \
    "$source_dir"/{Tr,SftpEntry,SftpPaths,ShellSyntax,BackgroundTrace}.java \
    "$checks"/*Check.java
for check in SftpPathsCheck ShellSyntaxCheck BackgroundTraceCheck; do
    java -cp "$build_dir" "io.github.shmelsiniy.netcatty.android.$check"
done
