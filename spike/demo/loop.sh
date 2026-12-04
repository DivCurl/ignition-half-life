#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# TIC-101's walk, headless, in a two-player deathmatch on the demo match. The presenter (entity 1)
# holds the Lead Smelter in its band with the 9mm pistol (loop-walk.js); the setpoint steps on its
# own, then twice from the dashboard's stepper; the magazine runs dry (WINDUP lit, PV dips); a fight
# with the second player (brought in front, a magazine as fast as the pistol fires) overshoots into
# the Lead Smelter Overheat alarm; the second player then fires at the presenter (health raised to
# 999), heating the Windup Furnace (Integral Windup); the presenter goes down (Man Down and its
# toast), respawns, and the dashboard restarts the map (no Man Down from the restart). The dashboard
# is captured at 1920x1080 and at 960x1080 at each step, the game with its mirror, and the demo's
# state 4 times a second.
#
#   bash spike/demo/loop.sh [PORT] [OUT]    (default 18124, media/mockups/built/demo/loop; a gateway
#                                           set up with scripts/setup-ignition-container.sh NAME --demo)
#
# Test gateway only: it adds sv_cheats 1 (give, for ammunition) and sv_enttools_enable 1 (ent_fire,
# to bring a player in front) to the container's own copy of the game's server.cfg and restarts the
# gateway. Environment: CONTAINER (default halflife-test-demo); HL_CHROME_GPU=1 (default here).
set -uo pipefail
export MSYS_NO_PATHCONV=1
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
PORT="${1:-18124}"
OUT="${2:-$ROOT/media/mockups/built/demo/loop}"
NAME="${CONTAINER:-halflife-test-demo}"
BASE="http://127.0.0.1:$PORT"
CHROME="C:/Program Files/Google/Chrome/Application/chrome.exe"
CHECK="$(cygpath -w "$ROOT/spike/browser-client/tools/HlCheck.java")"
export HL_CHROME_GPU="${HL_CHROME_GPU:-1}" HL_CALL_TIMEOUT=400
mkdir -p "$OUT"
w() { cygpath -w "$1"; }

CFG=/usr/local/bin/ignition/user-lib/halflife/valve/server.cfg
if ! docker exec "$NAME" grep -q "spike/demo/loop.sh" "$CFG"; then
    docker exec -u 0 "$NAME" sh -c "printf '\n// test gateway only (spike/demo/loop.sh)\nsv_cheats 1\nsv_enttools_enable 1\n' >> $CFG"
    docker restart "$NAME" >/dev/null
    echo "server.cfg: cheats and entity tools added; gateway restarted"
fi
for i in $(seq 1 100); do curl -s -m 3 "$BASE/system/halflife/mp/matches" | grep -q '"host":"Demo"' && break; sleep 3; done
ID=$(curl -s -m 5 "$BASE/system/halflife/mp/matches" | python -I -c "import json,sys
d=json.load(sys.stdin)
print(next(m['id'] for m in d.get('matches', []) if m.get('host') == 'Demo'))")
echo "demo match $ID"
NOTNOW="document.querySelectorAll('#adminBox .d-link').forEach(b=>b.click());window.open=()=>null"
JOIN() { echo "eval:$NOTNOW;document.getElementById('nameAsk').value='$1';document.getElementById('nameOk').click();'joined as $1'"; }
PAGE="$BASE/data/perspective/client/HalfLifeShowcase/overview"
JS="$(tr '\n' ' ' < "$ROOT/spike/demo/loop-walk.js")"
# Waits (up to 300 s) until the state route's answer satisfies the condition (m: the mirror, a: the alarm)
waitfor() { echo "eval:new Promise(r=>{const t0=Date.now();const f=()=>fetch('/system/halflife/demo/state',{cache:'no-store'}).then(x=>x.json()).then(d=>{const m=d.mirror,a=d.alarm;if($1)r('after '+(Date.now()-t0)+' ms: PV '+m.pv+' SP '+m.sp+' OUT '+m.out+' PID '+m.pid+' windup '+m.windup+' IAE '+m.iae+'/'+m.iaePid+' tol '+m.inTol+'/'+m.inTolPid+' wz3 '+m.windupZ3+' line '+m.line+' alarm '+(a.displayPath||'-'));else if(Date.now()-t0>300000)r('timed out');else setTimeout(f,200)}).catch(()=>setTimeout(f,200));f()})"; }
# In the band for 12 s on end (60 answers 200 ms apart)
INBAND="(window.__ib=(m.mode==='MAN: PLAYER'&&Math.abs(m.pv-m.sp)<=1.5&&!m.windup&&m.line==='Running'?(window.__ib||0)+1:0))>=60"
OVER="a.displayPath==='Lead Smelter Overheat'"
HURT="m.windupZ3>76"
# A Perspective button by its text
CLICK="(t=>{const b=[...document.querySelectorAll('button')].find(x=>x.innerText.trim()===t);if(b){b.click();return 'clicked '+t}return 'no button '+t})"
# The dashboard's SP stepper: two clicks 2.6 s apart, toward the middle of 64 to 74 (DemoLink takes one command per 2 s)
STEP="eval:fetch('/system/halflife/demo/state',{cache:'no-store'}).then(x=>x.json()).then(async d=>{const t=d.mirror.sp>=72?'\\u2212':'+';const b=()=>[...document.querySelectorAll('button')].find(x=>x.innerText.trim()===t);if(!b())return 'no '+t+' button';b().click();await new Promise(r=>setTimeout(r,2600));b().click();return 'clicked '+t+' twice from SP '+d.mirror.sp})"
TOAST="eval:(()=>{const t=document.body.innerText;const i=t.indexOf('MAN DOWN');return i<0?'no Man Down toast':t.slice(i,i+80).replace(/\\n/g,' | ')})()"
FRAG="eval:(()=>{const t=document.body.innerText;const i=t.indexOf('FRAG');return i<0?'no frag toast':t.slice(i,i+80).replace(/\\n/g,' | ')})()"

# The presenter (entity 1): holds the band, fights, takes the other player's fire, goes down
HL_WINDOW=960,1080 java "$CHECK" "$CHROME" "$BASE/system/halflife/" "$(w "$OUT/game")" \
    wait:6 "go:$BASE/system/halflife/join?match=$ID" wait:4 "$(JOIN Presenter)" \
    wait:45 "eval:$JS" "eval:L.start()" \
    "$(waitfor "$INBAND")" shot:mirror-inband \
    "$(waitfor "m.windup")" wait:0.4 shot:mirror-windup \
    wait:70 "eval:L.fight(12)" "$(waitfor "$OVER")" wait:1 shot:mirror-overshoot \
    wait:15 "eval:L.stop()" "cmd:ent_fire 1 health 999" \
    "$(waitfor "$HURT")" wait:1 shot:mirror-damaged \
    wait:3 "cmd:kill" "$(waitfor "m.manDown")" wait:1 shot:mirror-mandown \
    wait:5 "cmd:+attack" wait:0.3 "cmd:-attack" "$(waitfor "m.line==='Running'")" \
    "$(waitfor "m.line!=='Running'")" wait:4 "$(waitfor "m.line==='Running'")" wait:2 shot:mirror-restarted "eval:L.log()" \
    > "$OUT/game.log" 2>&1 &
GAME=$!

# The dashboard, wide (it clicks) and compact (it watches)
HL_WINDOW=1920,1080 java "$CHECK" "$CHROME" "$PAGE" "$(w "$OUT/wide")" wait:50 \
    "$(waitfor "$INBAND")" wait:1 shot:hold \
    "$(waitfor "m.sp!==72")" wait:8 shot:autostep \
    "$STEP" wait:12 shot:spwrite \
    "$(waitfor "m.windup")" wait:0.4 shot:windup \
    "$(waitfor "$OVER")" wait:2 shot:overshoot "$FRAG" \
    "$(waitfor "$HURT")" wait:2 shot:damage \
    "$(waitfor "m.manDown")" wait:1.5 shot:man-down "$TOAST" \
    "$(waitfor "m.line==='Running'")" wait:3 "eval:${CLICK}('Restart Map')" wait:3 shot:restart "$TOAST" \
    "$(waitfor "m.line==='Running'")" wait:3 shot:restarted "$TOAST" \
    > "$OUT/wide.log" 2>&1 &
WIDE=$!
HL_WINDOW=960,1080 java "$CHECK" "$CHROME" "$PAGE" "$(w "$OUT/compact")" wait:50 \
    "$(waitfor "$INBAND")" wait:1 shot:hold \
    "$(waitfor "m.sp!==72")" wait:8 shot:autostep wait:15 shot:spwrite \
    "$(waitfor "m.windup")" wait:0.4 shot:windup \
    "$(waitfor "$OVER")" wait:2 shot:overshoot \
    "$(waitfor "$HURT")" wait:2 shot:damage \
    "$(waitfor "m.manDown")" wait:1.5 shot:man-down \
    > "$OUT/compact.log" 2>&1 &
COMPACT=$!

# The second player (entity 2): in the match to be fought; after the overshoot it fires at the presenter
sleep 25
HL_WINDOW=800,600 java "$CHECK" "$CHROME" "$BASE/system/halflife/" "$(w "$OUT/player2")" \
    wait:3 "go:$BASE/system/halflife/join?match=$ID" wait:4 "$(JOIN Visitor)" \
    wait:30 "$(waitfor "$OVER")" wait:18 \
    "eval:(async()=>{const w=ms=>new Promise(r=>setTimeout(r,ms));hl.cmd('give ammo_9mmclip');hl.cmd('weapon_9mmhandgun');await w(800);for(let i=0;i<10;i++){hl.cmd('ent_fire 1 movehere');await w(200);hl.cmd('+attack');await w(2400);hl.cmd('-attack');const d=await fetch('/system/halflife/demo/state',{cache:'no-store'}).then(x=>x.json());if(d.mirror.windupZ3>77)return 'stopped after '+(i+1)+' bursts, wz3 '+d.mirror.windupZ3}return 'fired 10 bursts'})()" \
    wait:5 shot:end \
    > "$OUT/player2.log" 2>&1 &
P2=$!

# The demo's state 4 times a second while the presenter plays
: > "$OUT/state.jsonl"
while kill -0 $GAME 2>/dev/null; do
    printf '{"t":%s,"s":' "$(date +%s.%N | cut -c1-14)" >> "$OUT/state.jsonl"
    curl -s -m 2 "$BASE/system/halflife/demo/state?match=$ID" >> "$OUT/state.jsonl" || printf 'null' >> "$OUT/state.jsonl"
    echo "}" >> "$OUT/state.jsonl"
    sleep 0.25
done
wait $GAME $WIDE $COMPACT $P2 || true
grep -h "eval L\.\|eval new\|eval fetch\|eval (\|error\|Error" "$OUT/game.log" "$OUT/wide.log" "$OUT/compact.log" "$OUT/player2.log" | cut -c1-400 || true
ls "$OUT"/game "$OUT"/wide "$OUT"/compact 2>/dev/null
