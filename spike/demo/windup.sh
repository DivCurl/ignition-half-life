#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# Checks the Windup Furnace: damage the featured player takes heats it, and enough of it raises
# "Integral Windup". Three Chromes: the presenter (featured, entity 1, its health raised so it
# survives), a second player who brings the presenter in front and fires the pistol at them, and
# the dashboard at 1920x1080. Needs the test gateway's valve/server.cfg to have
# sv_enttools_enable 1 (as walk.sh does; never on a real gateway).
#
#   bash spike/demo/windup.sh [PORT] [OUT]     (default 18124, media/mockups/built/demo/windup)
set -uo pipefail
export MSYS_NO_PATHCONV=1
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
PORT="${1:-18124}"
OUT="${2:-$ROOT/media/mockups/built/demo/windup}"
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

NOTNOW="document.querySelectorAll('#adminBox .d-link').forEach(b=>b.click());window.open=()=>null"
JOIN() { echo "eval:$NOTNOW;document.getElementById('nameAsk').value='$1';document.getElementById('nameOk').click();'joined as $1'"; }
STATE="eval:JSON.stringify({where:document.getElementById('where').textContent,banner:getComputedStyle(document.querySelector('.demo-banner')).display,text:(document.querySelector('.demo-banner')||{}).innerText})"
# The dashboard's furnace and alarm lines
PLANT="eval:(()=>{const t=document.body.innerText;const g=(k,n)=>{const i=t.indexOf(k);return i<0?'('+k+' not found)':t.slice(i,i+(n||90)).replace(/\\n/g,' | ')};return [g('WINDUP FURNACE',70),g('Integral Windup',120),g('Windup Furnace',40)].join(' // ')})()"
# The second player brings entity 1 (the presenter) in front and fires the pistol at them (in the page, not awaited)
SHOOT="eval:(()=>{const w=ms=>new Promise(r=>setTimeout(r,ms));(async()=>{hl.cmd('weapon_9mmhandgun');for(let i=0;i<8;i++){hl.cmd('ent_fire 1 movehere');await w(200);hl.cmd('+attack');await w(2400);hl.cmd('-attack')}})();return 'shooting'})()"

# The presenter: joins first (entity 1), its health raised to 999 so the shots don't kill it
HL_WINDOW=960,1080 java "$CHECK" "$CHROME" "$BASE/system/halflife/" "$(w "$OUT/presenter")" \
    wait:6 "go:$BASE/system/halflife/join?match=$ID" wait:4 "$(JOIN Presenter)" \
    wait:45 "cmd:ent_fire 1 health 999" wait:2 "$STATE" \
    wait:18 shot:hit "$STATE" wait:8 "$STATE" wait:10 shot:later "$STATE" \
    > "$OUT/presenter.log" 2>&1 &
P1=$!

# The dashboard: before, during and after the shots
HL_WINDOW=1920,1080 java "$CHECK" "$CHROME" "$BASE/data/perspective/client/HalfLifeShowcase/overview" "$(w "$OUT/wide")" \
    wait:60 shot:before "$PLANT" wait:20 shot:windup "$PLANT" wait:20 shot:after "$PLANT" \
    > "$OUT/wide.log" 2>&1 &
WIDE=$!

sleep 20
HL_WINDOW=800,600 java "$CHECK" "$CHROME" "$BASE/system/halflife/" "$(w "$OUT/player2")" \
    wait:3 "go:$BASE/system/halflife/join?match=$ID" wait:4 "$(JOIN Visitor)" \
    wait:40 "$SHOOT" wait:25 shot:end \
    > "$OUT/player2.log" 2>&1 &
P2=$!

wait $P1 $WIDE $P2
grep -h "eval\|rror" "$OUT/presenter.log" "$OUT/wide.log" "$OUT/player2.log" | cut -c1-400
ls "$OUT"
