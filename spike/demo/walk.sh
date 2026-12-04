#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# The demo's walk-through, headless, in a two-player deathmatch: four Chromes at once. The left one
# is the presenter's Perspective window (HalfLifeShowcase/overview at half a 1920x1080 screen), the right one
# the presenter's game (the start page, then the demo match); a third is a second player in the
# match, for the presenter to fight; a fourth takes the dashboard at 1920x1080. At each step of the
# demo script (docs/deployment.md, "The demo") the two windows are captured and SideBySide.java puts
# each pair on one 1920x1080 picture.
#
# Headless players don't find each other on a map, so the test gateway's valve/server.cfg turns on
# the engine's entity tools (sv_enttools_enable 1, never on a real gateway) and the presenter brings
# the other player in front of them (ent_fire 2 movehere) before firing.
#
#   bash spike/demo/walk.sh [PORT] [OUT]     (default 18124, media/mockups/built/demo; a gateway set
#                                            up with scripts/setup-ignition-container.sh NAME --demo)
# Environment: HL_CHROME_GPU=1 (default here) draws with the GPU.
set -uo pipefail
export MSYS_NO_PATHCONV=1
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
PORT="${1:-18124}"
OUT="${2:-$ROOT/media/mockups/built/demo}"
BASE="http://127.0.0.1:$PORT"
CHROME="C:/Program Files/Google/Chrome/Application/chrome.exe"
CHECK="$(cygpath -w "$ROOT/spike/browser-client/tools/HlCheck.java")"
export HL_CHROME_GPU="${HL_CHROME_GPU:-1}"
mkdir -p "$OUT"
w() { cygpath -w "$1"; }

ID=$(curl -s -m 5 "$BASE/system/halflife/mp/matches" | python -I -c "import json,sys
d=json.load(sys.stdin)
print(next(m['id'] for m in d.get('matches', []) if m.get('host') == 'Demo'))")
echo "demo match $ID"

# A Perspective button by its text; every plant alarm row checked, then the table's Acknowledge
CLICK="(t=>{const b=[...document.querySelectorAll('button')].find(x=>x.innerText.trim().startsWith(t));if(b){b.click();return 'clicked '+t}return 'no button '+t})"
ACK="(()=>{const c=[...document.querySelectorAll('.ia_table__body__row label.ia_checkbox')];c.forEach(x=>x.click());setTimeout(()=>{const b=document.querySelector('button.ackAlarmsButton');if(b)b.click()},700);return 'checked '+c.length+', acknowledging'})()"
NOTNOW="document.querySelectorAll('#adminBox .d-link').forEach(b=>b.click());window.open=()=>null"
JOIN() { echo "eval:$NOTNOW;document.getElementById('nameAsk').value='$1';document.getElementById('nameOk').click();'joined as $1'"; }
STATE="eval:JSON.stringify({map:hl.map,where:document.getElementById('where').textContent,mirror:(document.querySelector('.demo-mirror')||{}).innerText,banner:getComputedStyle(document.querySelector('.demo-banner')).display,pulse:document.querySelector('.demo-pulse').className})"
PLANT="eval:(()=>{const t=document.body.innerText;const g=k=>{const i=t.indexOf(k);return i<0?'':t.slice(i,i+60).replace(/\\n/g,' | ')};return [g('Line:'),g('Stride Pump'),g('Footwork Flow'),g('Blood Bank'),g('Lead Throughput'),g('Frags Shipped'),g('Man Downs'),g('plant alarm')].join(' // ')})()"
# Brings player entity 2 in front and fires the pistol at it, a magazine's worth (in the page, not awaited)
SHOOT="eval:(()=>{const w=ms=>new Promise(r=>setTimeout(r,ms));(async()=>{hl.cmd('weapon_9mmhandgun');for(let i=0;i<5;i++){hl.cmd('ent_fire 2 movehere');await w(200);hl.cmd('+attack');await w(2400);hl.cmd('-attack')}})();return 'shooting'})()"

# Left: the Perspective session at half the screen (its compact layout)
HL_WINDOW=960,1080 java "$CHECK" "$CHROME" "$BASE/data/perspective/client/HalfLifeShowcase/overview" "$(w "$OUT/left")" \
    wait:12 shot:s01 "$PLANT" \
    wait:56 shot:s02 "$PLANT" \
    wait:37 shot:s03 "$PLANT" \
    wait:4 "eval:${CLICK}('Send')" wait:4 shot:s04 \
    wait:9 shot:s05 "$PLANT" \
    wait:9 "eval:$ACK" wait:12 shot:s06 "$PLANT" \
    "eval:${CLICK}('Trip')" wait:24 shot:s07 "$PLANT" \
    "eval:${CLICK}('Clear')" wait:3 "eval:${CLICK}('Restart Map')" wait:6 shot:s08 "$PLANT" \
    wait:40 shot:s09 "$PLANT" \
    > "$OUT/left.log" 2>&1 &
LEFT=$!

# Right: the start page, then the demo match as the presenter (player 1)
HL_WINDOW=960,1080 java "$CHECK" "$CHROME" "$BASE/system/halflife/" "$(w "$OUT/right")" \
    wait:12 shot:s01 \
    "go:$BASE/system/halflife/join?match=$ID" wait:4 "$(JOIN Presenter)" \
    wait:48 "cmd:+forward" wait:2.6 "cmd:+right" wait:0.5 "cmd:-right" shot:s02 wait:1 "cmd:-forward" "$STATE" \
    wait:22 "$SHOOT" wait:14 shot:s03 "$STATE" \
    wait:8 shot:s04 \
    wait:6 "cmd:kill" wait:3 shot:s05 "$STATE" \
    wait:9 "cmd:+attack" wait:0.3 "cmd:-attack" wait:11.7 "cmd:+forward" wait:1 "cmd:-forward" shot:s06 "$STATE" \
    wait:23 shot:s07 "$STATE" \
    wait:9 shot:s08 "$STATE" \
    wait:30 "cmd:+forward" wait:1 "cmd:-forward" wait:9 shot:s09 "$STATE" \
    > "$OUT/right.log" 2>&1 &
RIGHT=$!

# The dashboard at 1920x1080: running, firing (the High alarm), man down, the manual trip
HL_WINDOW=1920,1080 java "$CHECK" "$CHROME" "$BASE/data/perspective/client/HalfLifeShowcase/overview" "$(w "$OUT/wide")" \
    wait:68 shot:running wait:37 shot:firing wait:17 shot:man-down wait:45 shot:trip \
    > "$OUT/wide.log" 2>&1 &
WIDE=$!

# The second player, joining after the presenter so they're entity 2
sleep 25
HL_WINDOW=800,600 java "$CHECK" "$CHROME" "$BASE/system/halflife/" "$(w "$OUT/player2")" \
    wait:3 "go:$BASE/system/halflife/join?match=$ID" wait:4 "$(JOIN Visitor)" \
    wait:60 shot:in-match wait:150 shot:end \
    > "$OUT/player2.log" 2>&1 &
P2=$!

wait $LEFT $RIGHT $P2 $WIDE
for n in 01 02 03 04 05 06 07 08 09; do
    [ -f "$OUT/left/s$n.png" ] && [ -f "$OUT/right/s$n.png" ] && java "$(w "$ROOT/spike/demo/SideBySide.java")" \
        "$(w "$OUT/left/s$n.png")" "$(w "$OUT/right/s$n.png")" "$(w "$OUT/step-$n.png")"
done
grep -h "eval\|rror" "$OUT/left.log" "$OUT/right.log" "$OUT/player2.log" | cut -c1-400
ls "$OUT"
