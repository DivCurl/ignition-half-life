# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# The engine/patches/ every build applies to the vendor trees (scripts/get-toolchain.sh fetches
# them): the browser client's (build-client.sh) and the gateway's server's (build-server.sh) share
# the trees, so both apply the same set. Each patch is applied once: one that applies in reverse
# is in already. Source this with ROOT, FWGS and HLSDK set.
apply_patch() {
  local dir="$1" patch="$2"
  if git -C "$dir" apply --reverse --check "$patch" 2>/dev/null; then
    echo "patch $(basename "$patch"): already applied"
  else
    git -C "$dir" apply "$patch"
    echo "patch $(basename "$patch"): applied"
  fi
}
apply_engine_patches() {
  apply_patch "$FWGS" "$ROOT/engine/patches/01-fwgs-emscripten-build.patch"
  apply_patch "$FWGS" "$ROOT/engine/patches/02-library-suffix-emscripten.patch"
  apply_patch "$FWGS" "$ROOT/engine/patches/03-mainui-emscripten.patch"
  apply_patch "$FWGS" "$ROOT/engine/patches/05-engine-browser-main-loop.patch"
  apply_patch "$FWGS" "$ROOT/engine/patches/06-gles3-context-option.patch"
  apply_patch "$FWGS" "$ROOT/engine/patches/07-engine-data-gate.patch"
  apply_patch "$FWGS" "$ROOT/engine/patches/08-gles3compat-webgl-polygon-offset.patch"
  apply_patch "$FWGS" "$ROOT/engine/patches/09-engine-browser-network.patch"
  apply_patch "$FWGS" "$ROOT/engine/patches/10-engine-server-warmup.patch"
  apply_patch "$FWGS" "$ROOT/engine/patches/11-engine-net-stats.patch"
  apply_patch "$FWGS" "$ROOT/engine/patches/12-engine-server-limits.patch"
  apply_patch "$FWGS" "$ROOT/engine/patches/13-engine-client-precache-hold.patch"
  apply_patch "$FWGS" "$ROOT/engine/patches/14-engine-log-safe-names.patch"
  apply_patch "$HLSDK" "$ROOT/engine/patches/04-hlsdk-emscripten-tools.patch"
  apply_patch "$HLSDK" "$ROOT/engine/patches/15-hlsdk-player-panel.patch"
}
