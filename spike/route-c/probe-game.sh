#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# Route C spike: build hlsdk-portable's Half-Life server (hl) for WASI as a shared module (dylink.0),
# the way the gateway would load it next to the engine.
set -u
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
H="$ROOT/vendor/hlsdk-portable-src"
SDK="$ROOT/vendor/wasi-sdk-34.0-x86_64-windows"
OUT="$ROOT/spike/route-c/game-probe"
CC="$SDK/bin/clang.exe --target=wasm32-wasip1 --sysroot=$SDK/share/wasi-sysroot"
CXX="$SDK/bin/clang++.exe --target=wasm32-wasip1 --sysroot=$SDK/share/wasi-sysroot"
FLAGS="-O2 -fPIC -fvisibility=default -w -include strings.h -Dstricmp=strcasecmp -Dstrnicmp=strncasecmp -D_vsnprintf=vsnprintf -D_snprintf=snprintf -DCLIENT_WEAPONS=1 -DHAVE_STRLCPY=0 -DHAVE_STRLCAT=0
  -I$H/dlls -I$H/common -I$H/engine -I$H/pm_shared -I$H/game_shared -I$H/public"
cd "$H"
files=$(ls dlls/*.cpp dlls/*/*.cpp pm_shared/*.c public/safe_snprintf.c game_shared/voice_gamemgr.cpp \
  external/openbsd/strlcpy.c external/openbsd/strlcat.c "$OUT/vcs.c" 2>/dev/null | grep -v "mpstubb.cpp\|stats.cpp\|Wxdebug.cpp")
mkdir -p "$OUT/obj"; : > "$OUT/errors.txt"; ok=0; bad=0; objs=()
for f in $files; do
  o="$OUT/obj/${f//\//_}.o"
  case "$f" in *.cpp) c="$CXX -fno-exceptions -fno-rtti" ;; *) c="$CC" ;; esac
  if $c $FLAGS -c "$f" -o "$o" 2> "$OUT/err.tmp"; then ok=$((ok+1)); objs+=("$o"); else
    bad=$((bad+1)); echo "== $f" >> "$OUT/errors.txt"; grep -m 3 "error:" "$OUT/err.tmp" >> "$OUT/errors.txt"; fi
done
echo "compiled $ok, failed $bad"
[ $bad = 0 ] || exit 1
$CXX -shared -o "$OUT/hl.so" "${objs[@]}" -lc++ -lc++abi 2> "$OUT/link.txt" && echo "linked $(wc -c < "$OUT/hl.so") bytes" || { echo "link failed"; head -20 "$OUT/link.txt"; }
