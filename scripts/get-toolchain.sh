#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# Download the toolchain and source into vendor/ (gitignored). Run once.
#
#   Emscripten SDK 7.0.1 (about 700 MB download): the browser client
#   Xash3D FWGS (GPL v3 or later), pinned commit, with its submodules
#   hlsdk-portable (Valve's Half-Life 1 SDK license), pinned commit, with freevgui (BSD-3-Clause)
#   with --wasi: wasi-sdk 34 (clang for wasm32-wasi; about 600 MB download, 1.5 GB extracted), for
#     the multiplayer server (scripts/build-server.sh), which the module carries
#
# Usage: scripts/get-toolchain.sh [--wasi]    (Windows: run from Git Bash)
set -euo pipefail
WASI=0
[ "${1:-}" = "--wasi" ] && WASI=1

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
VENDOR="$ROOT/vendor"
FWGS_REPO=https://github.com/FWGS/xash3d-fwgs.git
FWGS_COMMIT=5d4065263c82dce890c4779005f71eadda33e8a3     # master, 2026-11-28
HLSDK_REPO=https://github.com/FWGS/hlsdk-portable.git
HLSDK_COMMIT=b562490665c48d273f352d62228577cd003c4d92    # master, 2026-11-22
WASI_SDK_VERSION=34
EMSDK_REPO=https://github.com/emscripten-core/emsdk.git
EMSCRIPTEN_VERSION=7.0.1

case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*) os=windows ;;
  Linux) os=linux ;;
  Darwin) os=macos ;;
  *) echo "Unsupported OS: $(uname -s)" >&2; exit 1 ;;
esac
case "$(uname -m)" in
  x86_64|amd64) arch=x86_64 ;;
  aarch64|arm64) arch=arm64 ;;
  *) echo "Unsupported CPU: $(uname -m)" >&2; exit 1 ;;
esac

mkdir -p "$VENDOR"
name="wasi-sdk-$WASI_SDK_VERSION.0-$arch-$os"
if [ "$WASI" = 0 ]; then
  echo "wasi-sdk: skipped (--wasi fetches it: needed to build the multiplayer server)"
elif [ -d "$VENDOR/$name" ]; then
  echo "wasi-sdk: $VENDOR/$name already present"
else
  url="https://github.com/WebAssembly/wasi-sdk/releases/download/wasi-sdk-$WASI_SDK_VERSION/$name.tar.gz"
  echo "wasi-sdk: downloading $url"
  curl -fL --progress-bar -o "$VENDOR/$name.tar.gz" "$url"
  tar -xzf "$VENDOR/$name.tar.gz" -C "$VENDOR"
  rm -f "$VENDOR/$name.tar.gz"
fi

# A source tree at its pinned commit, with submodules: folder, repository, commit
source_at() {
  local dir="$VENDOR/$1"
  if [ -d "$dir/.git" ]; then
    git -C "$dir" cat-file -e "$3^{commit}" 2>/dev/null || git -C "$dir" fetch -q origin
  else
    echo "$1: cloning $2"
    git clone -q "$2" "$dir"
  fi
  git -C "$dir" -c advice.detachedHead=false checkout -q "$3"
  git -C "$dir" submodule update -q --init --recursive
  echo "$1 at $(git -C "$dir" rev-parse --short HEAD)"
}

source_at xash3d-fwgs-src "$FWGS_REPO" "$FWGS_COMMIT"
source_at hlsdk-portable-src "$HLSDK_REPO" "$HLSDK_COMMIT"

if [ -d "$VENDOR/emsdk/.git" ]; then
  echo "Emscripten SDK: $VENDOR/emsdk already present"
else
  echo "Emscripten SDK: cloning $EMSDK_REPO"
  git clone -q "$EMSDK_REPO" "$VENDOR/emsdk"
fi
(cd "$VENDOR/emsdk" && ./emsdk install "$EMSCRIPTEN_VERSION" > /dev/null && ./emsdk activate "$EMSCRIPTEN_VERSION" > /dev/null)
echo "Emscripten SDK $EMSCRIPTEN_VERSION active in $VENDOR/emsdk"
