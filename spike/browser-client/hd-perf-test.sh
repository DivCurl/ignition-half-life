#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# What the HD models cost in a browser: the same busy scene (c1a0 with a crowd of scientists and
# guards in view) with Models: Original and HD, one after the other, in headless Chrome against a
# test gateway, with the frame rate uncapped (Frame Rate: Display rate).
#   bash spike/browser-client/hd-perf-test.sh [BASE] [OUTDIR] [CROWD]
# For each: frames a second over 10 s, then again with the CPU throttled 4x (studio models are
# skinned on the CPU), the engine's memory (WebAssembly heap, and memlist's zone total) and the
# page's JavaScript heap. HL_CHROME_GPU=1 draws with the GPU; HL_CHROME_ARGS picks another one, e.g.
# an integrated GPU: --use-adapter-luid=0,LOW (LOW: the low 32 bits of its AdapterLuid under
# HKLM\SOFTWARE\Microsoft\DirectX, new at each boot). HL_WINDOW sets the size (default 1920,1115).
set -u
B="${1:-http://127.0.0.1:18091/system/halflife}"
OUT="${2:-$(mktemp -d)}"
CROWD="${3:-10}"
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
CHROME="${CHROME:-C:/Program Files/Google/Chrome/Application/chrome.exe}"
export HL_WINDOW="${HL_WINDOW:-1920,1115}"
mkdir -p "$OUT"

# The crowd: CROWD monsters in two rows ahead of the view (from viewpos), facing it, one at a time
# (each one's models go to the client in one message)
CROWDJS=$(cat <<'JS'
(async () => {
  const N = __N__;
  hl.cmd('viewpos');
  await new Promise(r => setTimeout(r, 600));
  const m = /org \( (\S+) (\S+) (\S+) \)[\s\S]*?ang \( (\S+) (\S+) (\S+) \)/.exec(hl.log.slice(-30).join('\n'));
  if (!m) return 'no viewpos';
  const x = +m[1], y = +m[2], z = +m[3], yawDeg = +m[5], yaw = yawDeg * Math.PI / 180;
  const perRow = Math.ceil(N / 2);
  let k = 0;
  for (let row = 0; row < 2 && k < N; row++) {
    for (let col = 0; col < perRow && k < N; col++, k++) {
      const dist = 260 + row * 80, side = (col - (perRow - 1) / 2) * 48;
      const px = x + dist * Math.cos(yaw) + side * Math.sin(yaw), py = y + dist * Math.sin(yaw) - side * Math.cos(yaw);
      hl.cmd(`ent_create ${k % 2 ? 'monster_barney' : 'monster_scientist'} origin "${px.toFixed(0)} ${py.toFixed(0)} ${(z - 64).toFixed(0)}" angles "0 ${((yawDeg + 180) % 360).toFixed(0)} 0"`);
      await new Promise(r => setTimeout(r, 1200));
    }
  }
  return 'spawned ' + k + ' at ' + x + ' ' + y + ' ' + z + ' yaw ' + yawDeg;
})()
JS
)
CROWDJS="${CROWDJS//__N__/$CROWD}"
FPS="new Promise(r=>{const f0=hl.frames,t0=performance.now();setTimeout(()=>r(JSON.stringify({fps:+((hl.frames-f0)/((performance.now()-t0)/1000)).toFixed(1),heapMB:Math.round(wasmMemory.buffer.byteLength/1048576),jsMB:Math.round(performance.memory.usedJSHeapSize/1048576),gpu:report.gpu.slice(0,60),models:report.models})),10000)})"
for M in ${HL_ORDER:-original hd}; do
  steps=("wait:2" "eval:localStorage.setItem('hl.fps','display'),'uncapped'"
    "go:/system/halflife/play?map=c1a0&skill=2&models=$M&dev=1" "wait:15"
    "cmd:sv_cheats 1; sv_enttools_enable 1; developer 0; con_notifytime 0; god; notarget" "wait:1" "eval:$CROWDJS")
  steps+=("wait:4" "eval:$FPS" "cpu:4" "wait:3" "eval:$FPS" "cpu:1" "cmd:memlist" "wait:1" "log:6" "shot:crowd")
  java "$ROOT/spike/browser-client/tools/HlCheck.java" "$CHROME" "$B/" "$OUT/$M" "${steps[@]}" > "$OUT/$M.log" 2>&1
  echo "--- $M"
  grep -E "eval new Promise|eval [(]async" "$OUT/$M.log" | sed -E 's/^(\[[^]]*\]) eval .* = / /'
  grep -iE "total|pools" "$OUT/$M.log" | tail -2
done
echo "out: $OUT"
