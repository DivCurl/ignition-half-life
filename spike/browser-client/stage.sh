#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# M0.1: copy the engine and hlsdk builds (client/build/) and the test page into
# spike/browser-client/build/site/, which a static server serves. The data zip is made separately
# (make-test-data.py).
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
B="$ROOT/client/build"
SITE="$ROOT/spike/browser-client/build/site"
mkdir -p "$SITE"
cp "$B/engine/engine/xash.js" "$B/engine/engine/xash.wasm" "$SITE/"
cp "$B/engine/filesystem/filesystem_stdio.wasm" "$B/engine/3rdparty/mainui/libmenu.wasm" \
   "$B/engine/ref/gl/libref_gles3compat.wasm" "$B/engine/ref/soft/libref_soft.wasm" "$SITE/"
cp "$B/hlsdk/dlls/hl_emscripten_wasm32.wasm" "$B/hlsdk/cl_dll/client_emscripten_wasm32.wasm" "$SITE/"
cp "$ROOT/spike/browser-client/web/index.html" "$ROOT/spike/browser-client/web/loader.js" "$SITE/"
ls -la "$SITE" | awk 'NR>1 {print $5, $9}'
