#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# Screenshots of the stats and tags pages: a signed-in player's start page with the stats line and
# the leaderboard, and Admin Settings' Game Events as Tags section (logged in with the module's
# master password), at 1920x1080 and 1280x800.
# Usage: spike/game-tags/shots.sh MASTER_PASSWORD PLAYER PASSWORD [PORT] [OUT]
set -uo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
PW="$1"; PLAYER="$2"; PPW="$3"
PORT="${4:-18126}"
OUT="${5:-$ROOT/media/mockups/built/stats}"
BASE="http://127.0.0.1:$PORT/system/halflife/"
CHROME="${CHROME:-C:/Program Files/Google/Chrome/Application/chrome.exe}"
CHECK="$ROOT/spike/browser-client/tools/HlCheck.java"
export HL_CHROME_GPU="${HL_CHROME_GPU:-1}"
mkdir -p "$OUT"
for size in 1920,1080 1280,800; do
    w="${size%,*}"
    HL_WINDOW="$size" java "$CHECK" "$CHROME" "$BASE" "$OUT/run-$w" wait:2 \
        "eval:fetch('player/signin',{method:'POST',body:new URLSearchParams({name:'$PLAYER',password:'$PPW',create:'0'})}).then(r=>r.text()).then(t=>{setTimeout(()=>location.reload(),300);return t})" \
        wait:4 shot:start-stats "eval:document.getElementById('hlStats').innerText" \
        "eval:document.getElementById('lbOpen').click();'board'" wait:2 shot:leaderboard \
        "eval:document.getElementById('lbDialog').classList.remove('visible');fetch('admin/login',{method:'POST',body:new URLSearchParams({password:'$PW'})}).then(r=>r.text())" \
        wait:2 "eval:window.openAdminSettings();'admin'" wait:3 \
        "eval:document.getElementById('sTags').scrollIntoView({block:'center'});'scrolled'" wait:1 shot:admin-tags \
        > "$OUT/run-$w.log" 2>&1
    for f in start-stats leaderboard admin-tags; do cp "$OUT/run-$w/$f.png" "$OUT/$f-$w.png" 2>/dev/null; done
done
ls "$OUT"
