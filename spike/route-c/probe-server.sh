#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# Route C spike: compile the Xash3D FWGS dedicated server's sources for WASI (wasi-sdk), one by
# one, and list what fails. No linking yet.
set -u
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
F="$ROOT/vendor/xash3d-fwgs-src"
SDK="$ROOT/vendor/wasi-sdk-34.0-x86_64-windows"
OUT="$ROOT/spike/route-c/server-probe"
CC="$SDK/bin/clang.exe --target=wasm32-wasip1 --sysroot=$SDK/share/wasi-sysroot"
CFLAGS="-O2 -fPIC -fvisibility=default -w -std=gnu11
  -DXASH_DEDICATED=1 -DENGINE_DLL=1 -DXASH_MINIZ=1 -DMINIZ_NO_ARCHIVE_APIS -DXASH_NO_NETWORK=1 -DXASH_BUILD_COMMIT_DATE=\"2026-11-28\" -DXASH_BUILD_COMMIT=\"spike\" -DXASH_BUILD_BRANCH=\"spike\" -DXASH_LOW_MEMORY=0
  -D_WASI_EMULATED_SIGNAL -D_WASI_EMULATED_MMAN -D_WASI_EMULATED_PROCESS_CLOCKS -D_WASI_EMULATED_GETPID
  -mllvm -wasm-enable-sjlj -mllvm -wasm-use-legacy-eh=false
  -I$F/engine -I$F/engine/common -I$F/engine/server -I$F/engine/client -I$F/engine/client/vgui
  -I$F/engine/common/soundlib -I$F/engine/common/imagelib -I$F/engine/platform -I$F/common -I$F/public
  -I$F/pm_shared -I$F/filesystem -I$F/3rdparty/library_suffix/include -I$F/3rdparty/miniz"
cd "$F"
files=$(ls engine/common/*.c engine/common/imagelib/*.c engine/common/soundlib/*.c engine/server/*.c \
  engine/common/http/*.c engine/platform/posix/*.c public/*.c filesystem/*.c 3rdparty/miniz/miniz.c 2>/dev/null)
ok=0; bad=0
: > "$OUT/errors.txt"
for f in $files; do
  o="$OUT/obj/${f//\//_}.o"
  mkdir -p "$OUT/obj"
  if $CC $CFLAGS -c "$f" -o "$o" 2> "$OUT/err.tmp"; then ok=$((ok+1)); else
    bad=$((bad+1)); echo "== $f" >> "$OUT/errors.txt"; grep -m 3 "error:" "$OUT/err.tmp" >> "$OUT/errors.txt"; fi
done
echo "compiled $ok, failed $bad"
