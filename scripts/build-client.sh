#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# Build the browser client with Emscripten: Xash3D FWGS (engine, menu, filesystem, renderers) and
# hlsdk-portable (the game's server and client libraries), each a separate WebAssembly module, into
# client/build/engine and client/build/hlsdk. Applies engine/patches/ to the vendor trees first
# (scripts/get-toolchain.sh fetches them).
#
# Usage: scripts/build-client.sh            (Windows: run from Git Bash)
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
VENDOR="$ROOT/vendor"
FWGS="$VENDOR/xash3d-fwgs-src"
HLSDK="$VENDOR/hlsdk-portable-src"
OUT="$ROOT/client/build"

# shellcheck disable=SC1091
. "$ROOT/scripts/lib/engine-patches.sh"
apply_engine_patches

# shellcheck disable=SC1091
source "$VENDOR/emsdk/emsdk_env.sh" > /dev/null 2>&1
case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*)
    # Waf on Windows can't run the extensionless tool names: give it the .exe paths
    E="$(cygpath -w "$VENDOR/emsdk/upstream/emscripten")"
    export CC="$E\\emcc.exe" CXX="$E\\em++.exe" AR="$E\\emar.exe" STRIP="$E\\emstrip.exe"
    OUTW="$(cygpath -m "$OUT")" ;;
  *) OUTW="$OUT" ;;
esac

# MAX_WEBGL_VERSION=2 allows WebGL 2 (the renderer asks for it with -gles3); FULL_ES3 emulates
# client-side vertex and index arrays, which WebGL lacks (some of the renderer's drawElements pass
# indices in memory; without it those draws fail with GL_INVALID_OPERATION and geometry is missing);
# --profiling-funcs keeps function names in stack traces (error reports and the stall diagnostics)
export LINKFLAGS="-sMAX_WEBGL_VERSION=2 -sFULL_ES3=1 --profiling-funcs"

mkdir -p "$OUT"
# configure and build in one Waf run each: Waf compares the source path's spelling with the one
# recorded at configure time, and Git Bash and Windows spell drive letters differently
build_engine() {
  (cd "$FWGS" && python waf configure --emscripten -T release \
      --disable-gl --enable-gles3compat --enable-soft --enable-bundled-deps --enable-stbtt \
      --out="$OUTW/engine" > "$OUT/engine-configure.log" 2>&1 \
    && python waf build -j"$(nproc)" > "$OUT/engine-build.log" 2>&1) \
    || { echo "engine build failed: see $OUT/engine-configure.log and engine-build.log" >&2; exit 1; }
}
# Pass 1: the engine exports everything (MAIN_MODULE=1)
unset XASH_EM_MAIN_LINKFLAGS
build_engine
echo "engine:$(ls -1 "$OUT"/engine/engine/xash.wasm "$OUT"/engine/ref/*/*.wasm "$OUT"/engine/3rdparty/mainui/*.wasm "$OUT"/engine/filesystem/*.wasm | wc -l) modules"

(cd "$HLSDK" && python waf configure --emscripten -T release --out="$OUTW/hlsdk" > "$OUT/hlsdk-configure.log" 2>&1 \
  && python waf build -j"$(nproc)" > "$OUT/hlsdk-build.log" 2>&1) \
  || { echo "hlsdk build failed: see $OUT/hlsdk-configure.log and hlsdk-build.log" >&2; exit 1; }
echo "hlsdk: $(ls -1 "$OUT"/hlsdk/dlls/*.wasm "$OUT"/hlsdk/cl_dll/*.wasm | wc -l) modules"

# Pass 2: relink the engine exporting only what the side modules import (MAIN_MODULE=2), plus main
# Cbuf_AddText (the page runs console commands: host_writeconfig for settings sync) and
# Host_EmscriptenMapName, Host_EmscriptenInGame and Host_EmscriptenWantsMouse (patch 05: the map
# being played, whether the player is in it and whether the game wants the mouse, for the page) and
# Host_EmscriptenNetStat (patch 11: prediction corrections and interpolation clamps). exit and
# __assert_fail are JavaScript library functions the side modules import, kept explicitly. Undefined
# exports only warn: configure's small test programs are linked with the same flags.
SIDE="$OUT/engine/ref/gl/libref_gles3compat.wasm $OUT/engine/ref/soft/libref_soft.wasm
  $OUT/engine/3rdparty/mainui/libmenu.wasm $OUT/engine/filesystem/filesystem_stdio.wasm
  $OUT/hlsdk/dlls/hl_emscripten_wasm32.wasm $OUT/hlsdk/cl_dll/client_emscripten_wasm32.wasm"
# shellcheck disable=SC2086
{ echo _main; echo _Cbuf_AddText; echo _Host_EmscriptenMapName; echo _Host_EmscriptenInGame; echo _Host_EmscriptenWantsMouse; echo _Host_EmscriptenNetStat; echo _Host_EmscriptenClientState; python -I "$ROOT/scripts/lib/wasm-imports.py" --exports "$OUT/engine/engine/xash.wasm" $SIDE; } > "$OUT/engine-exports.txt"
EXPORTS="$(cd "$OUT" && pwd -W 2>/dev/null || pwd)/engine-exports.txt"
# hldiag.js (stalls and diagnostics) and hlpace.js (the frame rate cap) go inside the engine's
# script: they need the main loop's hooks and timing (emscripten_set_main_loop_timing, kept explicitly)
WEBSRC="$(cd "$ROOT/client/web" && pwd -W 2>/dev/null || pwd)"
PREJS="--pre-js $WEBSRC/hldiag.js --pre-js $WEBSRC/hlpace.js"
export XASH_EM_MAIN_LINKFLAGS="$PREJS -Wno-error=undefined -sMAIN_MODULE=2 -sEXPORTED_FUNCTIONS=@$EXPORTS -sDEFAULT_LIBRARY_FUNCS_TO_INCLUDE=[__assert_fail,exit,emscripten_set_main_loop_timing] -sEXPORTED_RUNTIME_METHODS=[FS,ENV,stringToNewUTF8,UTF8ToString]"
build_engine
echo "engine relinked with $(wc -l < "$OUT/engine-exports.txt") exports for the side modules"

# The web client the module serves (client/build/web/, packaged into gateway.jar): the play page
# and its script, the engine and its modules, and build.json (the files' sizes: the page's
# progress total, and a build id). The game code (hlsdk-portable's server and client modules) goes
# to client/build/gamecode/ instead: the module doesn't carry it (scripts/lib/game-code.py).
# build.json still lists its sizes, for the page's progress total
WEB="$OUT/web"
rm -rf "$WEB"
mkdir -p "$WEB"
cp "$ROOT/client/web/play.html" "$ROOT/client/web/play.js" "$WEB/"
cp "$OUT/engine/engine/xash.js" "$OUT/engine/engine/xash.wasm" "$WEB/"
cp "$OUT/engine/filesystem/filesystem_stdio.wasm" "$OUT/engine/3rdparty/mainui/libmenu.wasm" \
   "$OUT/engine/ref/gl/libref_gles3compat.wasm" "$WEB/"   # libref_soft: built, not served (fails in the browser)
rm -rf "$OUT/gamecode"
mkdir -p "$OUT/gamecode"
cp "$OUT/hlsdk/dlls/hl_emscripten_wasm32.wasm" "$OUT/hlsdk/cl_dll/client_emscripten_wasm32.wasm" "$OUT/gamecode/"
python -I - "$WEB" "$OUT/gamecode" <<'PY'
import json, os, sys, time
web, game = sys.argv[1], sys.argv[2]
files = {f: os.path.getsize(os.path.join(d, f)) for d in (web, game) for f in sorted(os.listdir(d)) if f.endswith(".wasm")}
json.dump({"build": time.strftime("%Y%m%d%H%M%S"), "files": files}, open(os.path.join(web, "build.json"), "w"))
print(f"web client: {len(files)} modules, {sum(files.values()) / 1e6:.1f} MB")
PY

# The game code (build/gamecode/) and the module's list of it, once the server is built too
python -I "$ROOT/scripts/lib/game-code.py"
