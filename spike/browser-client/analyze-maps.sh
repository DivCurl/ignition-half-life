#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# M0.4: let the engine say what each map needs. For every map in the test data, a fresh page
# starts it (+map), waits for the client to connect and settle, and saves the game files the
# engine opened (the page records reads: loader.js hl.opened). Several Chrome instances at once.
#
# Usage: spike/browser-client/analyze-maps.sh [parallel] [map ...]   (default 4, all maps in the data)
# Needs: serve.py running on 127.0.0.1:8091 with the test site staged (stage.sh).
# Output: spike/browser-client/runs/maps/MAP/opened.json (+ console.txt)
set -uo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
CHROME="C:/Program Files/Google/Chrome/Application/chrome.exe"
PAR="${1:-4}"; shift || true
MAPS=("$@")
if [ ${#MAPS[@]} -eq 0 ]; then
  mapfile -t MAPS < <(python -I -c "
import zipfile,sys
z=zipfile.ZipFile(sys.argv[1])
print('\n'.join(sorted({n[len('valve/maps/'):-4] for n in z.namelist() if n.startswith('valve/maps/') and n.endswith('.bsp') and n.count('/')==2})))" "$HERE/build/site/valve-m01.zip" | tr -d '\r')
fi
echo "${#MAPS[@]} maps, $PAR at a time"

run_map() {
  local map="$1" slot="$2" out="$HERE/runs/maps/$1"
  rm -rf "$out"
  HL_CHROME_GPU=1 HL_WINDOW=1046,866 HL_CALL_TIMEOUT=60 HL_CDP_PORT=$((9300 + slot)) timeout 180 \
    java "$HERE/tools/HlCheck.java" "$CHROME" \
    "http://127.0.0.1:8091/index.html?player=analysis-$(printf %04d "$slot")&args=-dev%201%20%2Bmap%20$map" "$out" \
    "until:client connected|ABORT|EXCEPTION RuntimeError:90" wait:4 "evalsave:opened.json:hl.openedList()" > "$out.log" 2>&1
  if [ -s "$out/opened.json" ]; then echo "$map: $(python -I -c "import json,sys;print(len(json.load(open(sys.argv[1]))))" "$out/opened.json") files"
  else echo "$map: FAILED (see $out.log)"; fi
}

mkdir -p "$HERE/runs/maps"
i=0
for map in "${MAPS[@]}"; do
  run_map "$map" $((i % PAR)) &
  i=$((i + 1))
  if [ $((i % PAR)) -eq 0 ]; then wait; fi
done
wait
