#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# M0.2 comparison only: build the engine the M0.1 way (ASYNCIFY, the engine's own loop: without
# patch 05 and with -sASYNCIFY=1) into client/build-asyncify/, and stage it as
# spike/browser-client/build/site/asyncify/, sharing the libraries and data of the main site
# (loader.js ?base=../). Run after scripts/build-client.sh; restores the vendor files after.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
FWGS="$ROOT/vendor/xash3d-fwgs-src"
OUT="$ROOT/client/build-asyncify"
SITE="$ROOT/spike/browser-client/build/site"
KEEP="$(mktemp -d)"
cp "$FWGS/engine/wscript" "$FWGS/engine/common/host.c" "$KEEP/"
restore() { cp "$KEEP/wscript" "$FWGS/engine/wscript"; cp "$KEEP/host.c" "$FWGS/engine/common/host.c"; rm -rf "$KEEP"; }
trap restore EXIT

git -C "$FWGS" apply --reverse "$ROOT/engine/patches/05-engine-browser-main-loop.patch"
python -I - "$FWGS/engine/wscript" <<'EOF'
import sys
p = sys.argv[1]
s = open(p, encoding="utf-8").read()
marker = "\t\t\t# ignition-half-life: no ASYNCIFY"
i = s.index(marker)
s = s[:i] + "\t\t\tlinkflags += ['-sASYNCIFY=1']\n" + s[i:]
open(p, "w", encoding="utf-8", newline="").write(s)
EOF

# shellcheck disable=SC1091
source "$ROOT/vendor/emsdk/emsdk_env.sh" > /dev/null 2>&1
E="$(cygpath -w "$ROOT/vendor/emsdk/upstream/emscripten")"
export CC="$E\\emcc.exe" CXX="$E\\em++.exe" AR="$E\\emar.exe" STRIP="$E\\emstrip.exe"
export LINKFLAGS="-sASYNCIFY_STACK_SIZE=1048576 -sMAX_WEBGL_VERSION=2 --profiling-funcs"
mkdir -p "$OUT"
(cd "$FWGS" && python waf configure --emscripten -T release \
    --disable-gl --enable-gles3compat --enable-soft --enable-bundled-deps --enable-stbtt \
    --out="$(cygpath -m "$OUT")/engine" > "$OUT/configure.log" 2>&1 \
  && python waf build -j"$(nproc)" > "$OUT/build.log" 2>&1) || { echo "build failed: see $OUT" >&2; exit 1; }

mkdir -p "$SITE/asyncify"
cp "$OUT/engine/engine/xash.js" "$OUT/engine/engine/xash.wasm" "$SITE/asyncify/"
sed 's#src="loader.js"#src="../loader.js"#' "$ROOT/spike/browser-client/web/index.html" > "$SITE/asyncify/index.html"
ls -la "$SITE/asyncify" | awk 'NR>3 {print $5, $9}'
