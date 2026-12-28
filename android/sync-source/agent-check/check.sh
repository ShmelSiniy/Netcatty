#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "$0")/../../.." && pwd)"
source_dir="$root/android/app/src/main/java/io/github/shmelsiniy/netcatty/android"
checks="$root/android/sync-source/agent-check"
json_jar="${ANDROID_JSON_JAR:-$root/android/.cache/android-json.jar}"
if [[ ! -f "$json_jar" ]]; then
    printf 'Set ANDROID_JSON_JAR to an org.json runtime jar.\n' >&2
    exit 1
fi
build_dir="$(mktemp -d)"
trap 'rm -rf "$build_dir"' EXIT
javac -cp "$json_jar" -d "$build_dir" \
    "$source_dir"/{Tr,ShellActivity,ServerStats,AiClient,AgentPolicy,AgentLoop,PtyReadiness,PtyPromptHeuristic,PtyCommandCapture,PtyDisplayFilter,OutputRing,TerminalReplies}.java \
    "$checks"/*Check.java
for check in AgentPolicyCheck AgentProtocolCheck PtyReadinessCheck PtyPromptHeuristicCheck PtyCommandCaptureCheck PtyDisplayFilterCheck ShellActivityCheck ServerStatsCheck AgentLimitsCheck TerminalBufferCheck; do
    java -cp "$build_dir:$json_jar" "io.github.shmelsiniy.netcatty.android.$check"
done
