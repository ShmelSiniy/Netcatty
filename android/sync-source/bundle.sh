#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
"${ESBUILD:-../../node_modules/.bin/esbuild}" merge.mjs --bundle --platform=browser \
    --define:import.meta.env={} --target=chrome60 --minify --outfile=../app/src/main/assets/vault-sync/merge.js
"${ESBUILD:-../../node_modules/.bin/esbuild}" terminal-themes.mjs --bundle --platform=browser \
    --target=chrome98 --minify --outfile=../app/src/main/assets/terminal/desktop-themes.js
