#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# Build the game server the gateway runs (multiplayer): Xash3D FWGS's dedicated server and its
# filesystem library, and hlsdk-portable's game code, for WASI (wasi-sdk), each a separate
# position-independent WebAssembly module (wasm-ld -shared). The gateway links them at run time
# (server/java: one memory and function table for all), as an operating system would. The game
# code stays its own module: hlsdk's license isn't compatible with the GPL.
#
# server/wasi/ is the platform layer: the network, the console, library loading and the main loop
# go through the gateway (host imports).
#
# Output: server/build/: xash.so, filesystem_stdio.so, hl.so and the runtime libraries they import
# from (wasi-libc, libc++)
# Usage: scripts/build-server.sh            (Windows: run from Git Bash)
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
VENDOR="$ROOT/vendor"
F="$VENDOR/xash3d-fwgs-src"
H="$VENDOR/hlsdk-portable-src"
SDK="$VENDOR/wasi-sdk-34.0-x86_64-windows"
OUT="$ROOT/server/build"
OBJ="$OUT/obj"
W="$ROOT/server/wasi"
mkdir -p "$OBJ"
FWGS="$F"; HLSDK="$H"
# shellcheck disable=SC1091
. "$ROOT/scripts/lib/engine-patches.sh"
apply_engine_patches

SYSROOT="$SDK/share/wasi-sysroot"
CC="$SDK/bin/clang.exe --target=wasm32-wasip1 --sysroot=$SYSROOT"
CXX="$SDK/bin/clang++.exe --target=wasm32-wasip1 --sysroot=$SYSROOT"
# -fvisibility=default: clang hides WebAssembly symbols by default, and the modules find each
# other's by name. The emulated POSIX bits wasi-libc offers (signals, mman, process clocks, getpid).
COMMON="-O2 -fno-inline-functions -g0 -fPIC -fvisibility=default -fno-exceptions
  -D_WASI_EMULATED_SIGNAL -D_WASI_EMULATED_MMAN -D_WASI_EMULATED_PROCESS_CLOCKS -D_WASI_EMULATED_GETPID
  -Wno-implicit-function-declaration -DALLOCA_H=<alloca.h> -DXASH_MINIZ=1 -DMINIZ_NO_ARCHIVE_APIS
  -D_GNU_SOURCE -DHAVE_STRCASECMP=1 -DHAVE_STRNCASECMP=1 -DHAVE_STRCASESTR=1 -DHAVE_STRCHRNUL=1
  -DHAVE_STRNLEN=1 -DHAVE_STRLCPY=1 -DHAVE_STRLCAT=1 -DHAVE_DUP=1 -DHAVE_TGMATH_H=1 -DHAVE_DIRENT_D_TYPE=1"
ENGINE_DEFS="-DXASH_DEDICATED=1 -DENGINE_DLL=1 -DXASH_HOSTED_LOOP=1
  -DXASH_BUILD_COMMIT=\"$(git -C "$F" rev-parse --short HEAD)\" -DXASH_BUILD_BRANCH=\"ignition\"
  -DXASH_BUILD_COMMIT_DATE=\"$(git -C "$F" log -1 --format=%cs)\" -DXASH_LOW_MEMORY=0"
ENGINE_INC="-I$W/include -I$F/engine -I$F/engine/common -I$F/engine/server -I$F/engine/client
  -I$F/engine/client/vgui -I$F/engine/common/soundlib -I$F/engine/common/imagelib -I$F/engine/platform
  -I$F/common -I$F/public -I$F/pm_shared -I$F/filesystem -I$F/3rdparty/library_suffix/include
  -I$F/3rdparty/miniz"

# Engine sources as engine/wscript lists them for a dedicated server on a POSIX system, without
# the POSIX system layer, terminal console, crash handlers and executable lookup (server/wasi has
# the gateway's versions)
cd "$F"
ENGINE_SRC="$(ls engine/common/*.c engine/common/imagelib/*.c engine/common/soundlib/*.c engine/server/*.c \
  engine/common/http/*.c public/*.c 3rdparty/miniz/miniz.c \
  engine/platform/posix/id_posix.c engine/platform/posix/lib_posix.c 3rdparty/library_suffix/src/library_suffix.c   | grep -v whereami.c)"
# The network sources' socket calls go to server/wasi/net_wasi.c
NET_SRC="engine/common/net_ws.c engine/common/http/net_http_tls.c engine/common/http/net_http_xash.c engine/common/xrcon.c"
FS_SRC="$(ls filesystem/*.c filesystem/*.cpp | grep -v android.c) public/crtlib.c public/xash3d_mathlib.c public/build.c 3rdparty/miniz/miniz.c
  3rdparty/library_suffix/src/library_suffix.c"

# Objects are rebuilt when their source changes, or all of them when these flags do
STAMP="$(echo "$COMMON $ENGINE_DEFS $ENGINE_INC" | md5sum | cut -c1-12)"
[ "$(cat "$OBJ/flags" 2>/dev/null)" = "$STAMP" ] || { rm -f "$OBJ"/*.o "$OBJ"/*.err; echo "$STAMP" > "$OBJ/flags"; }

fail=0
compile() {   # compile OBJNAME SOURCE FLAGS...
  local o="$OBJ/$1" src="$2"; shift 2
  if [ ! -f "$o" ] || [ "$src" -nt "$o" ]; then
    case "$src" in *.cpp) $CXX "$@" -c "$src" -o "$o" 2> "$o.err" ;; *) $CC "$@" -c "$src" -o "$o" 2> "$o.err" ;; esac \
      || { fail=$((fail+1)); echo "FAILED $src"; grep -m 4 "error" "$o.err" | sed 's/^/    /'; rm -f "$o"; }
  fi
}

objs=()
for s in $ENGINE_SRC; do
  n="engine_${s//\//_}.o"
  case " $NET_SRC " in *" $s "*) extra="-include $W/net_redirect.h" ;; *) extra="" ;; esac
  compile "$n" "$s" $COMMON -std=gnu11 $ENGINE_DEFS $ENGINE_INC $extra; objs+=("$OBJ/$n")
done
for s in "$W"/*.c; do n="wasi_$(basename "$s").o"; compile "$n" "$s" $COMMON -std=gnu11 $ENGINE_DEFS $ENGINE_INC; objs+=("$OBJ/$n"); done
fsobjs=()
for s in $FS_SRC; do n="fs_${s//\//_}.o"; compile "$n" "$s" $COMMON $ENGINE_INC -DXASH_DEDICATED=1; fsobjs+=("$OBJ/$n"); done

# The game code (hlsdk-portable's hl): its own flags; Windows names mapped to libc's
cd "$H"
printf 'const char *g_VCSInfo_Commit = "%s";\nconst char *g_VCSInfo_Branch = "ignition";\n' \
  "$(git -C "$H" rev-parse --short HEAD)" > "$OUT/vcs.c"
GAME_FLAGS="-O2 -fno-inline-functions -g0 -fPIC -fvisibility=default -w -include strings.h -Dstricmp=strcasecmp -Dstrnicmp=strncasecmp
  -D_vsnprintf=vsnprintf -D_snprintf=snprintf -DCLIENT_WEAPONS=1 -DHAVE_STRLCPY=0 -DHAVE_STRLCAT=0
  -I$H/dlls -I$H/common -I$H/engine -I$H/pm_shared -I$H/game_shared -I$H/public"
# -fvisibility-inlines-hidden: an inline function the compiler didn't inline (-fno-inline-functions)
# is a weak definition, and with default visibility wasm-ld makes the module import it from
# itself. Every call to one (ENT, VARS, GET_PRIVATE, GetClassPtr, constructors) then went out
# through the gateway's linker and back in: 1065 of the game code's 1111 function imports. Hidden,
# they're plain direct calls.
GAME_CXXFLAGS="-fno-exceptions -fno-rtti -fvisibility-inlines-hidden"
GAME_SRC="$(ls dlls/*.cpp pm_shared/*.c public/safe_snprintf.c game_shared/voice_gamemgr.cpp \
  external/openbsd/strlcpy.c external/openbsd/strlcat.c | grep -v "mpstubb.cpp\|stats.cpp\|Wxdebug.cpp") $OUT/vcs.c"
# The game's objects are rebuilt when its own flags change (the engine's stay)
GSTAMP="$(echo "$GAME_FLAGS $GAME_CXXFLAGS" | md5sum | cut -c1-12)"
[ "$(cat "$OBJ/game-flags" 2>/dev/null)" = "$GSTAMP" ] || { rm -f "$OBJ"/game_*.o "$OBJ"/game_*.err; echo "$GSTAMP" > "$OBJ/game-flags"; }
gameobjs=()
for s in $GAME_SRC; do
  n="game_$(echo "${s#$OUT/}" | tr '/' '_').o"
  case "$s" in *.cpp) compile "$n" "$s" $GAME_FLAGS $GAME_CXXFLAGS ;; *) compile "$n" "$s" $GAME_FLAGS ;; esac
  gameobjs+=("$OBJ/$n")
done
[ $fail -eq 0 ] || { echo "$fail files failed"; exit 1; }

# Shared modules; what they don't define (libc, each other, the gateway's imports) is imported
LIB="$SYSROOT/lib/wasm32-wasip1"
LIBS="-L$LIB -lc -lwasi-emulated-signal -lwasi-emulated-mman -lwasi-emulated-process-clocks -lwasi-emulated-getpid"
CXXLIBS="-L$LIB/noeh -lc++ -lc++abi"   # without exceptions (the game code is built so too)
$CC -shared -Wl,--allow-undefined -o "$OUT/xash.so" "${objs[@]}" $LIBS
$CC -shared -Wl,--allow-undefined -o "$OUT/filesystem_stdio.so" "${fsobjs[@]}" $LIBS $CXXLIBS
# The game code goes to its own folder: the module doesn't carry it (scripts/lib/game-code.py)
mkdir -p "$OUT/gamecode"
$CXX -shared -Wl,--allow-undefined -o "$OUT/gamecode/hl.so" "${gameobjs[@]}" $LIBS $CXXLIBS

# The runtime libraries the modules import from, beside them: the gateway loads the folder
RUNTIME="libc.so libwasi-emulated-signal.so libwasi-emulated-mman.so libwasi-emulated-process-clocks.so libwasi-emulated-getpid.so"
for l in $RUNTIME; do cp "$LIB/$l" "$OUT/"; done
cp "$LIB/noeh/libc++.so" "$LIB/noeh/libc++abi.so" "$OUT/"
rm -f "$OUT/hl.so"   # an older build's game code, beside the engine's modules
for m in xash.so filesystem_stdio.so gamecode/hl.so; do echo "$m: $(stat -c %s "$OUT/$m") bytes"; done
(cd "$OUT" && python -I "$ROOT/scripts/lib/wasm-link-check.py" xash.so filesystem_stdio.so gamecode/hl.so $RUNTIME libc++.so libc++abi.so)

# The game code (build/gamecode/) and the module's list of it, once the client is built too
python -I "$ROOT/scripts/lib/game-code.py"
