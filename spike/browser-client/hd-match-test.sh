#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# A mixed match in headless Chrome against a test gateway: two fresh browsers join one deathmatch,
# one with the HD models and one with the original ones.
#   bash spike/browser-client/hd-match-test.sh [BASE] [OUTDIR] [MAP]
# Each browser reports its models, whether it got into the level (client state 2), the files the
# match's server named that its packs so far lacked and fetched on their own before its client
# went on (patch 13), and how many files the server sent it (in valve_downloads/). HL_NET=MBIT
# throttles both links, so the packs can't all be in by the join (HL_WAIT: seconds to give the
# join, default 35). Run it with the gateway's -Dhalflife.matchDownloads=false too: both still join.
# The match it starts is ended at the end. HL_CHROME_GPU=1 draws with the GPU.
set -u
B="${1:-http://127.0.0.1:18091/system/halflife}"
OUT="${2:-$(mktemp -d)}"
MAP="${3:-crossfire}"
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
CHROME="${CHROME:-C:/Program Files/Google/Chrome/Application/chrome.exe}"
mkdir -p "$OUT"

# The match, created by a browser of its own (a cookie from the start page; the first match waits
# for the server's compile)
JAR="$OUT/cookies.txt"
curl -s -c "$JAR" -o /dev/null "$B/"
ID=""
for _ in $(seq 1 40); do
  ID=$(curl -s -b "$JAR" -H "Origin: ${B%/system/halflife}" --data "map=$MAP&timeLimit=3&name=Host" "$B/mp/create" | sed -n 's/.*"id":"\([0-9a-f]*\)".*/\1/p')
  [ -n "$ID" ] && break
  sleep 1
done
[ -n "$ID" ] || { echo "no match"; exit 1; }
echo "match $ID on $MAP"

STATE="JSON.stringify({models:report.models,hd:hl.mounted.has('hd'),phase:load.phase,map:hl.map,cs:Module._Host_EmscriptenClientState?Module._Host_EmscriptenClientState():-1,joinMs:Math.round(match.joinMs),files:match.resources||null,waits:hl.waits,downloaded:(function walk(d){let n=0;try{for(const f of FS.readdir(d)){if(f==='.'||f==='..')continue;const p=d+'/'+f;n+=FS.isDir(FS.stat(p).mode)?walk(p):1}}catch(e){}return n})('/rwdir/valve_downloads'),errors:report.errors})"
PLAYERS="fetch('/system/halflife/mp/matches').then(r=>r.json()).then(j=>JSON.stringify(((j.matches||[]).find(m=>m.id==='$ID')||{}).players||[]).slice(0,400))"

join() {   # join NAME MODELS [SECONDS to stay at the end]
  java "$ROOT/spike/browser-client/tools/HlCheck.java" "$CHROME" "$B/" "$OUT/$1" \
    "wait:2" "eval:localStorage.setItem('hl.matchName','$1'),'named $1'" ${HL_NET:+"net:$HL_NET"} \
    "go:/system/halflife/play?match=$ID&named=1&models=$2&dev=1" "wait:${HL_WAIT:-35}" \
    "cmd:developer 0; con_notifytime 0; impulse 101" "wait:3" "cmd:weapon_9mmAR" "wait:3" \
    "eval:$STATE" "eval:$PLAYERS" "shot:in-match" "key:w:1500" "wait:2" "shot:moved" "eval:$STATE" "wait:${3:-1}" \
    > "$OUT/$1.log" 2>&1
}
join HDPlayer hd 8 &
sleep 4
join OrigPlayer original &
wait
for p in HDPlayer OrigPlayer; do
  echo "--- $p"
  grep -E "eval JSON|eval fetch" "$OUT/$p.log" | sed -E 's/^(\[[^]]*\]) eval .{0,12}.* = / /' | cut -c1-700
  grep -h "match files:" "$OUT/$p/console.txt" | head -3
done
echo "match ended: $(curl -s -o /dev/null -w '%{http_code}' -b "$JAR" -H "Origin: ${B%/system/halflife}" --data "id=$ID" "$B/mp/end")"
echo "out: $OUT"
