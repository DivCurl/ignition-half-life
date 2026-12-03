#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# Real games through nginx, in headless Chrome on the GPU (Chrome picks its own DevTools port): for
# each nginx variant, with the proxy in Trusted Proxies, the start and play pages' game flows
# (game-flows-test.sh: a match's link, a single-player game and its End Game, the match joined,
# left and rejoined) and a two-player deathmatch (hd-match-test.sh). Setup as proxytest.py's.
#   bash spike/proxy/browser-runs.sh OUTDIR [VARIANT...]   (default: all six; TRUST=not to leave it out)
set -u
OUT="$1"; shift
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
B="http://127.0.0.1:18123/system/halflife"
VARIANTS="${*:-default xfh host http_host host_xfh recommended}"
export HL_CHROME_GPU=1
mkdir -p "$OUT"
for v in $VARIANTS; do
  echo "=== $v (${TRUST:-trusted})"
  python -I "$ROOT/spike/proxy/proxytest.py" --set "$v" "${TRUST:-trusted}"
  bash "$ROOT/spike/browser-client/game-flows-test.sh" "$B" "$OUT/$v-flows" 2>&1 | tail -n 25
  HL_WAIT=30 bash "$ROOT/spike/browser-client/hd-match-test.sh" "$B" "$OUT/$v-match" 2>&1 | tail -n 12
done
