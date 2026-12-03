#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# Stats and game event tags from a real deathmatch, end to end: two signed-in players (Alice
# hosts crossfire with a frag limit of 3, Bob joins) in two headless Chromes, while the script
# polls the [GameHalfLife] tags and their alarms every 2 s through the tag check helper
# (build/halflife-tagcheck.modl installed beside the module, see package.sh). Headless players
# don't find each other on a map, so the test gateway's valve/server.cfg turns on the engine's
# entity tools (sv_enttools_enable 1, never on a real gateway): each player in turn brings the
# other in front of them (ent_fire N movehere) and fires. Afterwards: each player's stats file on
# the gateway, the start page's stats line and the leaderboard (Alice opted in, Bob not).
#
# Usage: spike/game-tags/stats-match.sh [CONTAINER] [PORT] [OUT] [MASTER_PASSWORD]
#   defaults halflife-test-stats, 18126, spike/game-tags/runs/match, stats-test-master-1. Sets the
#   module's master password with the setup code from the gateway log on a fresh gateway (else logs
#   in with it), turns publishing on and applies docs/game-tags-example.json to the tags.
# Environment: as HlCheck (HL_CHROME_GPU=1, the default here, draws with the machine's GPU).
set -uo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
NAME="${1:-halflife-test-stats}"
PORT="${2:-18126}"
OUT="${3:-$ROOT/spike/game-tags/runs/match}"
PW="${4:-stats-test-master-1}"
BASE="http://127.0.0.1:$PORT/system/halflife"
TC="http://127.0.0.1:$PORT/system/halflife-tagcheck"
CHROME="${CHROME:-C:/Program Files/Google/Chrome/Application/chrome.exe}"
CHECK="$ROOT/spike/browser-client/tools/HlCheck.java"
export HL_CHROME_GPU="${HL_CHROME_GPU:-1}" HL_WINDOW="${HL_WINDOW:-1280,800}"
rm -rf "$OUT"; mkdir -p "$OUT"
JAR="$OUT/admin.cookies"
json() { python -I -c "import json,sys; print(json.load(sys.stdin)$1)"; }

# 1. Admin Settings: publishing on (with the example's alarms and script on the tags)
if [ "$(curl -s "$BASE/admin/state" | json "['setupRequired']")" = "True" ]; then
    code=$(docker logs "$NAME" 2>&1 | grep -a "setup code" | tail -1 | grep -oE '[A-Z0-9]{4}-[A-Z0-9]{4}-[A-Z0-9]{4}')
    curl -s -c "$JAR" -b "$JAR" --data-urlencode "code=$code" --data-urlencode "password=$PW" "$BASE/admin/setup"; echo
else
    curl -s -c "$JAR" -b "$JAR" --data-urlencode "password=$PW" "$BASE/admin/login"; echo
fi
st=$(curl -s -c "$JAR" -b "$JAR" "$BASE/admin/state")
curl -s -c "$JAR" -b "$JAR" --data "playRequired=false&playPassword=&tagsEnabled=true&tagNames=false" \
    --data "storeMb=$(echo "$st" | json "['storeMb']")&totalMb=$(echo "$st" | json "['totalMb']")&savesKeptDays=$(echo "$st" | json "['savesKeptDays']")" \
    "$BASE/admin/settings"; echo
sleep 3
curl -s -X POST -H "Content-Type: application/json" --data-binary "@$ROOT/docs/game-tags-example.json" "$TC/apply?provider=GameHalfLife"; echo
curl -s "$TC/providers"; echo
# Matches left running from earlier runs end (as the admin): Bob joins the one Alice hosts
curl -s -c "$JAR" -b "$JAR" "$BASE/" -o /dev/null
for old in $(curl -s "$BASE/mp/matches" | python -I -c "import json,sys; print(' '.join(m['id'] for m in json.load(sys.stdin).get('matches',[])))"); do
    curl -s -c "$JAR" -b "$JAR" -X POST --data "id=$old" "$BASE/mp/end"; echo " (ended $old)"
done
sleep 2

# Signs in (making the player if new) from the start page, then reloads it
signin() {
    echo "eval:fetch('player/signin',{method:'POST',body:new URLSearchParams({name:'$1',password:'$2',create:'1'})}).then(r=>r.text()).then(t=>{setTimeout(()=>location.reload(),300);return t})"
}
# What WebGL draws with (the GPU, not SwiftShader)
GPU="eval:(()=>{const g=document.createElement('canvas').getContext('webgl');const e=g.getExtension('WEBGL_debug_renderer_info');return g.getParameter(e.UNMASKED_RENDERER_WEBGL)})()"
# Brings player entity $1 in front and fires the pistol at it, $2 times (in the page, not awaited)
shoot() {
    echo "eval:(()=>{const w=ms=>new Promise(r=>setTimeout(r,ms));window.__shoot=(async()=>{hl.cmd('weapon_9mmhandgun');for(let i=0;i<$2;i++){hl.cmd('ent_fire $1 movehere');await w(200);hl.cmd('+attack');await w(2600);hl.cmd('-attack');hl.cmd('+left');await w(120);hl.cmd('-left')}})();return 'shooting at $1'})()"
}
WHO="eval:document.querySelector('#acct .who').textContent"
STATE="eval:JSON.stringify({phase:load.phase,map:hl.map,fps:Math.round(hl.fps||0)})"
LEAVE="eval:document.getElementById('btnEnd').click();'left'"
CREATE="eval:(async()=>{for(let i=0;i<40;i++){const r=await fetch('/system/halflife/mp/create',{method:'POST',body:new URLSearchParams({map:'crossfire',fragLimit:'3',timeLimit:'15',maxPlayers:'4'})});const j=await r.json();if(j.id){localStorage.setItem('mt',j.id);return j.id}await new Promise(s=>setTimeout(s,1000))}return 'no match'})()"

java "$CHECK" "$CHROME" "$BASE/" "$OUT/alice" wait:3 "$GPU" "$(signin Alice alice-pw-123)" wait:4 "$WHO" "$CREATE" \
    "eval:location.href='/system/halflife/play?match='+localStorage.getItem('mt'), 'opening the match'" \
    wait:45 "$STATE" shot:joined wait:40 "$(shoot 2 24)" wait:30 shot:fighting wait:110 "$STATE" "$LEAVE" wait:6 \
    "eval:fetch('stats/leaderboard',{method:'POST',body:new URLSearchParams({on:'true'})}).then(r=>r.text())" \
    "go:$BASE/" wait:4 shot:start-stats "eval:document.getElementById('hlStats').innerText" \
    "eval:document.getElementById('lbOpen').click();'board'" wait:2 shot:leaderboard \
    "eval:document.getElementById('lbRows').innerText" \
    > "$OUT/alice.log" 2>&1 &
ALICE=$!

id=""
for i in $(seq 1 90); do
    id=$(curl -s "$BASE/mp/matches" | python -I -c "import json,sys; m=sorted([x for x in json.load(sys.stdin).get('matches',[]) if not x.get('ended')], key=lambda x: x['seconds']); print(m[0]['id'] if m else '')" 2>/dev/null)
    [ -n "$id" ] && break
    sleep 1
done
echo "match: ${id:-none}"
[ -n "$id" ] || { wait $ALICE; exit 1; }

sleep 10
java "$CHECK" "$CHROME" "$BASE/" "$OUT/bob" wait:3 "$GPU" "$(signin Bob bob-pw-1234)" wait:4 "$WHO" \
    "go:$BASE/play?match=$id" wait:45 "$STATE" shot:joined wait:150 "$(shoot 1 10)" wait:40 "cmd:kill" wait:8 "$STATE" "$LEAVE" wait:6 \
    "go:$BASE/" wait:4 shot:start-stats "eval:document.getElementById('hlStats').innerText" \
    > "$OUT/bob.log" 2>&1 &
BOB=$!

# The tags and alarms, every 2 s, while the match runs (and a while after)
T="[GameHalfLife]Totals/"
end=$((SECONDS + 330))
while [ $SECONDS -lt $end ]; do
    t=$(curl -s -G "$TC/read" --data-urlencode "path=${T}Kills" --data-urlencode "path=${T}Deaths" --data-urlencode "path=${T}Suicides" \
        --data-urlencode "path=${T}KillsLast10s" --data-urlencode "path=${T}FragLimitReached" --data-urlencode "path=${T}PlayersOnline" \
        --data-urlencode "path=${T}MatchesRunning" --data-urlencode "path=${T}LastEvent")
    a=$(curl -s "$TC/alarms")
    python -I -c "
import json, sys, time
t = json.loads(sys.argv[1]); a = json.loads(sys.argv[2])
v = lambda k: t.get('[GameHalfLife]Totals/' + k, {}).get('value')
al = '; '.join('%s: %s' % (x['name'], x['state']) for x in a if 'GameHalfLife' in x['source']) or 'no alarms'
print('%s Kills=%s Deaths=%s Suicides=%s Last10s=%s FragLimit=%s Players=%s Matches=%s | %s | %s' % (time.strftime('%H:%M:%S'), v('Kills'),
      v('Deaths'), v('Suicides'), v('KillsLast10s'), v('FragLimitReached'), v('PlayersOnline'), v('MatchesRunning'), v('LastEvent'), al))" "$t" "$a" >> "$OUT/timeline.txt" 2>&1
    sleep 2
done &
POLL=$!

sleep 120
curl -s "$TC/browse?path=%5BGameHalfLife%5D" > "$OUT/browse-root.json"
curl -s "$TC/browse?path=%5BGameHalfLife%5DMatches/$id" > "$OUT/browse-match.json"
wait $BOB
wait $ALICE
curl -s "$TC/browse?path=%5BGameHalfLife%5DTotals" > "$OUT/browse-totals.json"
curl -s "$TC/browse?path=%5BGameHalfLife%5DMatches/$id" > "$OUT/browse-match-after.json"
curl -s -c "$JAR" -b "$JAR" -X POST --data "id=$id" "$BASE/mp/end" > /dev/null   # the match ends (a browser's address may host two)
wait $POLL
MSYS_NO_PATHCONV=1 docker exec "$NAME" sh -c 'for f in /usr/local/bin/ignition/user-lib/halflife/players/*/stats.properties; do echo "== $f"; cat "$f"; done' > "$OUT/stats-files.txt"
docker logs --since 15m "$NAME" 2>&1 | grep -a "\[match $id\]" | grep -a "killed\|suicide\|connected, address\|entered the game\|disconnected\|Started map" > "$OUT/match-log.txt"
docker logs --since 15m "$NAME" 2>&1 | grep -a 'GameHalfLife\|HalfLife.Stats\|HalfLife.GameTags\|HalfLife.MatchEvents' > "$OUT/gateway-tags.log"
echo "timeline: $(wc -l < "$OUT/timeline.txt") polls"; tail -3 "$OUT/timeline.txt"
grep -h "= " "$OUT/alice.log" "$OUT/bob.log" | grep -i "eval\|ANGLE" | cut -c1-300 | tail -12
