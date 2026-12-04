#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# A map restart under TIC-101: the presenter holds the Lead Smelter in its band (loop-walk.js), and
# the dashboard's Restart Map is clicked twice, 40 s apart: the first while the band is held, the
# second after the presenter has stopped firing (PV well below the PID twin's, so a jump to the
# twin's value would show). Neither restart may trip the line (Man Down, its alarm or its toast),
# and the loop stays with the player (MAN: PLAYER, never AUTO) while the map reloads. Needs loop.sh's test-gateway settings (sv_cheats 1, for ammunition) in place.
#
#   bash spike/demo/loop-restart.sh [PORT] [OUT]    (default 18124, media/mockups/built/demo/loop/restart)
set -uo pipefail
export MSYS_NO_PATHCONV=1
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
PORT="${1:-18124}"
OUT="${2:-$ROOT/media/mockups/built/demo/loop/restart}"
BASE="http://127.0.0.1:$PORT"
CHROME="C:/Program Files/Google/Chrome/Application/chrome.exe"
CHECK="$(cygpath -w "$ROOT/spike/browser-client/tools/HlCheck.java")"
export HL_CHROME_GPU="${HL_CHROME_GPU:-1}" HL_CALL_TIMEOUT=400
mkdir -p "$OUT"
w() { cygpath -w "$1"; }
for i in $(seq 1 100); do curl -s -m 3 "$BASE/system/halflife/mp/matches" | grep -q '"host":"Demo"' && break; sleep 3; done
ID=$(curl -s -m 5 "$BASE/system/halflife/mp/matches" | python -I -c "import json,sys
d=json.load(sys.stdin)
print(next(m['id'] for m in d.get('matches', []) if m.get('host') == 'Demo'))")
NOTNOW="document.querySelectorAll('#adminBox .d-link').forEach(b=>b.click());window.open=()=>null"
JS="$(tr '\n' ' ' < "$ROOT/spike/demo/loop-walk.js")"
CLICK="(t=>{const b=[...document.querySelectorAll('button')].find(x=>x.innerText.trim()===t);if(b){b.click();return 'clicked '+t}return 'no button '+t})"
TOAST="eval:(()=>{const t=document.body.innerText;const i=t.indexOf('MAN DOWN');return i<0?'no Man Down toast':t.slice(i,i+80).replace(/\\n/g,' | ')})()"

HL_WINDOW=960,1080 java "$CHECK" "$CHROME" "$BASE/system/halflife/" "$(w "$OUT/game")" \
    wait:6 "go:$BASE/system/halflife/join?match=$ID" wait:4 \
    "eval:$NOTNOW;document.getElementById('nameAsk').value='Presenter';document.getElementById('nameOk').click();'joined'" \
    wait:25 "eval:$JS" "eval:L.start()" wait:60 "eval:L.stop()" wait:90 "eval:L.log()" \
    > "$OUT/game.log" 2>&1 &
GAME=$!
HL_WINDOW=1920,1080 java "$CHECK" "$CHROME" "$BASE/data/perspective/client/HalfLifeShowcase/overview" "$(w "$OUT/wide")" \
    wait:90 shot:before "eval:${CLICK}('Restart Map')" wait:2 "$TOAST" wait:4 shot:restart1 "$TOAST" \
    wait:34 "eval:${CLICK}('Restart Map')" wait:2 "$TOAST" wait:4 shot:restart2 "$TOAST" wait:20 shot:after "$TOAST" \
    > "$OUT/wide.log" 2>&1 &
WIDE=$!
: > "$OUT/state.jsonl"
while kill -0 $GAME 2>/dev/null; do
    printf '{"t":%s,"s":' "$(date +%s.%N | cut -c1-14)" >> "$OUT/state.jsonl"
    curl -s -m 2 "$BASE/system/halflife/demo/state?match=$ID" >> "$OUT/state.jsonl" || printf 'null' >> "$OUT/state.jsonl"
    echo "}" >> "$OUT/state.jsonl"
    sleep 0.25
done
wait $GAME $WIDE || true
grep -h "clicked\|toast\|L.log" "$OUT/game.log" "$OUT/wide.log" | cut -c1-300
python -I "$(w "$ROOT/spike/demo/loop-summary.py")" "$(w "$OUT/state.jsonl")" | grep -v "^ *[0-9.]* MAN\|^ *[0-9.]* AUTO" || true
python -I -c "
import json,sys
rows=[json.loads(l) for l in open(sys.argv[1], encoding='utf-8') if l.strip()]
rows=[r for r in rows if r.get('s')]
t0=rows[0]['t']
for a,b in zip(rows,rows[1:]):
    ma,mb=a['s']['mirror'],b['s']['mirror']
    if ma['mode']!=mb['mode'] or ma['line']!=mb['line'] or ma['manDown']!=mb['manDown']:
        print('%6.1f %-11s %-22s manDown %s pv %.1f' % (b['t']-t0, mb['mode'], mb['line'], mb['manDown'], mb['pv']))
print('Man Down ever on:', any(r['s']['mirror']['manDown'] for r in rows))
print('AUTO after the player was in:', any(r['s']['mirror']['mode'] == 'AUTO' for r in rows[next(i for i, r in enumerate(rows) if r['s']['mirror']['mode'] != 'AUTO'):]))
print('largest PV step between answers: %.1f' % max(abs(b['s']['mirror']['pv']-a['s']['mirror']['pv']) for a,b in zip(rows,rows[1:])))
" "$(w "$OUT/state.jsonl")"
