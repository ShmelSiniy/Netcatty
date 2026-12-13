#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
tmp=$(mktemp --suffix=.mjs)
trap 'rm -f "$tmp"' EXIT
"${ESBUILD:-../../node_modules/.bin/esbuild}" check.mjs --bundle --platform=node --format=esm --outfile="$tmp"
node "$tmp"
