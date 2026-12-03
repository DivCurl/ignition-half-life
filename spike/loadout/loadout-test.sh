#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# Start with Full Health, Armor and Weapons, in headless Chrome on the GPU against a test gateway:
#   bash spike/loadout/loadout-test.sh [BASE] [OUTDIR] [TESTS...]
# TESTS (default all): page off onchapter nodev office hazard anomalous newgame
#   page       the start page: off by default, for every start, kept as hl.loadout, sent as loadout=1
#   off        a chapter with the option off: nothing given; then a save made there, loaded with
#              the option on in the address: nothing given either
#   onchapter  a chapter with it on: health, armor and ammo at their maximum; a death with no save
#              (the level starts over: given again); a save after it and a death (not given); a
#              save made before it was given, loaded (given again; its time set back, as an autosave
#              that fires as the level begins would be)
#   nodev      a chapter without -dev, so sv_cheats starts off and the page has to turn it on
#   office     Office Complex: the chapter's own elevator start and the loadout together
#   hazard     the Hazard Course: given at once
#   anomalous  Anomalous Materials: nothing until c1a0a; the suit picked up from its locker, Barney's
#              airlock, then the loadout; then a death there
#   newgame    New Game: nothing on the tram; a level change to c1a0, then as anomalous
# Each test prints the page's loadout log (each arrival in a level, why, and whether it was given),
# and saves screenshots; hud.png in each test's folder is the HUD strips stacked.
set -u
B="${1:-http://127.0.0.1:18091/system/halflife}"
OUT="${2:-$(mktemp -d)}"
shift 2 2>/dev/null || true
TESTS="${*:-page off onchapter nodev office hazard anomalous newgame}"
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
CHROME="${CHROME:-C:/Program Files/Google/Chrome/Application/chrome.exe}"
export HL_CHROME_GPU=1 HL_WINDOW=1280,800
mkdir -p "$OUT"
LOG='eval:JSON.stringify(hl.loadout.log)'
newgame() { head -c16 /dev/urandom | od -An -tx1 | tr -d ' \n'; }
# run NAME URL STEP...: the steps' eval results, and the HUD strips of its shots
run() {
  local name="$1" url="$2"; shift 2
  java "$ROOT/spike/browser-client/tools/HlCheck.java" "$CHROME" "$url" "$OUT/$name" "$@" > "$OUT/$name.log" 2>&1
  echo "== $name"
  grep -E "\] eval " "$OUT/$name.log" | sed -E 's/^(\[[^]]*\]) eval .* = /\1 /' | cut -c1-400
  grep -hE '"sv_cheats" (changed|is)' "$OUT/$name/console.txt" 2>/dev/null | sed 's/^/   console: /'
  python -I - "$OUT/$name" <<'PY'
import os, sys
from PIL import Image
d = sys.argv[1]
shots = sorted(f for f in os.listdir(d) if f.endswith('.png') and f != 'hud.png')
if shots:
    ims = [Image.open(os.path.join(d, f)) for f in shots]
    w, h = ims[0].size
    out = Image.new('RGB', (w, 80 * len(ims)))
    for i, im in enumerate(ims):
        out.paste(im.crop((0, h - 80, w, h)), (0, 80 * i))
    out.save(os.path.join(d, 'hud.png'))
PY
}
# Dies, then presses fire to go on (the game reloads its newest save, or starts the level over)
DIE=('cmd:kill' wait:4 'cmd:+attack' wait:1 'cmd:-attack' wait:15)
# Picks up the HEV suit in c1a0d's locker and goes through Barney's airlock into c1a0a (the
# engine's entity tools move the player; from the c1a0 start, the first move is the level change)
SUIT=('cmd:sv_enttools_enable 1'
  'cmd:ent_fire 1 set origin "-3590 960 -250"' wait:2 'cmd:ent_fire step use' wait:4 key:w:1500 wait:4 shot:03-suit
  'cmd:ent_fire 1 set origin "-2860 -580 -250"' wait:1 'cmd:ent_fire 1 set origin "-2860 -612 -250"' wait:2
  'cmd:ent_fire 1 set origin "-2860 -650 -250"' wait:22
  'cmd:ent_fire 1 set origin "-2575 -752 -252"' wait:1 key:right:857 wait:1
  key:w:6000 wait:12 'cmd:sv_enttools_enable 0')

for t in $TESTS; do case "$t" in
page)
  run page "$B/" wait:2 \
    "eval:JSON.stringify({stored:localStorage.getItem('hl.loadout'),checked:document.getElementById('hlLoadout').checked,title:document.getElementById('hlLoadout').parentElement.title})" \
    "eval:(()=>{const s=document.getElementById('hlStart'),r=[];for(const o of s.options){s.value=o.value;s.dispatchEvent(new Event('change'));if(getComputedStyle(document.getElementById('hlLoadout').parentElement).visibility!=='visible')r.push(o.value)}s.value='c0a0';return 'hidden for: '+(r.join(' ')||'none')})()" \
    "eval:document.getElementById('hlLoadout').click(),'checked: '+localStorage.getItem('hl.loadout')" \
    "eval:location.reload(),'reload'" wait:3 \
    "eval:'after reload: '+document.getElementById('hlLoadout').checked" shot:01-card \
    "eval:window.open=(u)=>{window.opened=u;return {focus(){},location:{}}},'game tab recorded'" \
    "eval:(()=>{const s=document.getElementById('hlStart');s.value='c1a0';document.getElementById('hlPlay').click();return window.opened})()" \
    "eval:(()=>{const s=document.getElementById('hlStart');s.value='t0a0';document.getElementById('hlPlay').click();return window.opened})()" \
    "eval:(()=>{document.getElementById('hlLoadout').click();document.getElementById('hlPlay').click();return localStorage.getItem('hl.loadout')+' '+window.opened})()"
  ;;
off)
  G=$(newgame)
  run off "$B/play?map=c1a0c&skill=2&game=$G&res=native&models=original&dev=1" wait:20 \
    "$LOG" "eval:'on: '+hl.loadout.on" shot:01-start 'cmd:save nokit' wait:8 "eval:'newest save: '+hl.newestSave" \
    "go:/system/halflife/play?load=nokit&loadout=1&game=$G&res=native&models=original&dev=1" wait:25 \
    "eval:JSON.stringify({on:hl.loadout.on,log:hl.loadout.log,map:hl.map})" shot:02-loaded
  ;;
onchapter)
  G=$(newgame)
  run onchapter "$B/play?map=c1a3&skill=2&loadout=1&game=$G&res=native&models=original&dev=1" wait:30 \
    "$LOG" shot:01-start 'cmd:weapon_9mmAR' wait:2 shot:02-mp5 'cmd:weapon_shotgun' wait:2 shot:03-shotgun \
    'cmd:weapon_357' wait:2 shot:04-357 'cmd:weapon_crossbow' wait:2 shot:05-crossbow 'cmd:weapon_rpg' wait:2 shot:06-rpg \
    'cmd:weapon_gauss' wait:2 shot:07-gauss 'cmd:weapon_handgrenade' wait:2 shot:08-grenade 'cmd:weapon_satchel' wait:2 shot:09-satchel \
    'cmd:weapon_tripmine' wait:2 shot:10-tripmine 'cmd:weapon_snark' wait:2 shot:11-snark \
    'cmd:weapon_9mmAR' wait:2 'cmd:+attack' wait:3 'cmd:-attack' wait:4 shot:12-mp5-fired \
    "${DIE[@]}" "$LOG" shot:13-after-death-restart 'cmd:weapon_9mmAR' wait:2 shot:14-mp5-restart \
    'cmd:+attack' wait:3 'cmd:-attack' wait:4 'cmd:save after' wait:6 shot:15-mp5-saved \
    "${DIE[@]}" "$LOG" 'cmd:weapon_9mmAR' wait:2 shot:16-mp5-after-death-save \
    "eval:(()=>{const f='/rwdir/valve/save/after.sav',t=hl.loadout.given-1000;FS.utime(f,t,t);return 'after.sav set back to before the loadout'})()" \
    'cmd:load after' wait:15 "$LOG" 'cmd:weapon_9mmAR' wait:2 shot:17-mp5-save-from-before \
    'eval:JSON.stringify(hl.loadout.steps)'
  ;;
nodev)
  run nodev "$B/play?map=c2a5&skill=3&loadout=1&game=$(newgame)&res=native&models=original" wait:30 \
    "$LOG" shot:01-start 'cmd:weapon_9mmAR' wait:2 shot:02-mp5 'cmd:weapon_shotgun' wait:2 shot:03-shotgun \
    'cmd:weapon_gauss' wait:2 shot:04-gauss
  ;;
office)
  run office "$B/play?map=c1a2&skill=2&loadout=1&game=$(newgame)&res=native&models=original&dev=1" wait:30 \
    "$LOG" shot:01-start 'cmd:weapon_shotgun' wait:2 shot:02-shotgun
  grep -E "fire|elestart" "$OUT/office/console.txt" | head -3 | sed 's/^/   console: /'
  ;;
hazard)
  run hazard "$B/play?map=t0a0&skill=2&loadout=1&game=$(newgame)&res=native&models=original&dev=1" wait:30 \
    "$LOG" shot:01-start 'cmd:weapon_9mmAR' wait:2 shot:02-mp5
  ;;
anomalous)
  run anomalous "$B/play?map=c1a0&skill=2&loadout=1&game=$(newgame)&res=native&models=original&dev=1" wait:30 \
    "$LOG" shot:01-start 'cmd:sv_enttools_enable 1' 'cmd:ent_fire 1 set origin "-1467 318 -250"' wait:12 \
    "$LOG" shot:02-c1a0d "${SUIT[@]}" "$LOG" "eval:'map '+hl.map" shot:04-c1a0a 'cmd:weapon_9mmAR' wait:2 shot:05-mp5 \
    "${DIE[@]}" "$LOG" "eval:'map '+hl.map+', newest save '+hl.newestSave" shot:06-after-death
  ;;
newgame)
  run newgame "$B/play?map=c0a0&skill=2&loadout=1&game=$(newgame)&res=native&models=original&dev=1" wait:30 \
    "$LOG" shot:01-tram 'cmd:changelevel c1a0' wait:15 'cmd:sv_enttools_enable 1' 'cmd:ent_fire 1 set origin "-1467 318 -250"' wait:12 \
    "$LOG" shot:02-c1a0d "${SUIT[@]}" "$LOG" "eval:'map '+hl.map" shot:04-c1a0a 'cmd:weapon_shotgun' wait:2 shot:05-shotgun
  ;;
esac; done
echo "out: $OUT"
