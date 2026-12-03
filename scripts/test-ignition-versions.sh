#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# Install the module on one or more Ignition versions in Docker and smoke-test each one: health,
# the start page's admin state, then a new game started in headless Chrome (the client, the game
# data packs from the gateway, c0a0 drawn), and a multiplayer match on crossfire joined from the
# browser. Prints a summary table for the README's compatibility section.
#
# Usage: scripts/test-ignition-versions.sh <version>... [options]   (Windows: Git Bash)
#
#   e.g.  scripts/test-ignition-versions.sh 8.3.0 8.3.1 2027.2.0-beta2
#
# Options:
#   --port PORT     host port for the test gateways (default 18100)
#   --seconds N     how long to give each game to start (default 30)
#   --keep          keep each gateway running afterwards (default: delete it)
#   --signed        test the newest -signed.modl (-ign2027-signed.modl for 2027.x)
#   --chrome PATH   Google Chrome (default: its usual place on Windows, macOS, or google-chrome)
#   --cdp-port N    Chrome's DevTools port (default: a free one Chrome chooses)
#
# Each version runs in its own container, halflife-test-<version>, one after another; an existing
# container of that name is deleted. Images not yet on this machine are downloaded (about 1.5 GB
# each). The game data comes from assets/halflife-data (scripts/import-game-data.sh). Needs Java 17
# or later on the PATH and Google Chrome (spike/browser-client/tools/HlCheck.java).
set -euo pipefail
. "$(dirname "$0")/lib/gateway.sh"

VERSIONS=()
PORT=18100
WAIT=30
KEEP=false
SIGNED=false
CHROME=""
CDP=""
while [ $# -gt 0 ]; do
    case "$1" in
        --port)    PORT="$2"; shift ;;
        --seconds) WAIT="$2"; shift ;;
        --keep)    KEEP=true ;;
        --signed)  SIGNED=true ;;
        --chrome)  CHROME="$2"; shift ;;
        --cdp-port) CDP="$2"; shift ;;
        -*) die "unknown option $1" ;;
        *)  VERSIONS+=("$1") ;;
    esac
    shift
done
[ ${#VERSIONS[@]} -gt 0 ] || { sed -n '5,25p' "$0"; exit 1; }

require_docker
command -v java >/dev/null 2>&1 || die "java not found on the PATH (needed for the smoke test)"
if [ -z "$CHROME" ]; then
    for c in "/c/Program Files/Google/Chrome/Application/chrome.exe" \
             "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome" google-chrome; do
        if [ -x "$c" ] || command -v "$c" >/dev/null 2>&1; then CHROME="$c"; break; fi
    done
fi
[ -n "$CHROME" ] || die "Google Chrome not found (use --chrome)"

# The module for a version: the 2027.x build for 2027.x gateways (which refuse 8.3-declared modules)
modl_for() {
    local v="$1" pattern f
    case "$v" in
        2027*)
            pattern='halflife-perspective-v*-ign2027.modl'
            $SIGNED && pattern='halflife-perspective-v*-ign2027-signed.modl'
            f=$(ls -t "$ROOT"/ignition-module/build/$pattern 2>/dev/null | head -1 || true)
            [ -n "$f" ] || die "no -ign2027 module for $v (ignition-module/package-halflife-modl.ps1 -Target 2027)"
            echo "$f" ;;
        *) find_modl "" "$SIGNED" ;;
    esac
}

rows=()
failed=0
for v in "${VERSIONS[@]}"; do
    name="halflife-test-${v//[^A-Za-z0-9]/-}"
    modl=$(modl_for "$v")
    echo
    echo "=== Ignition $v ($name, port $PORT, $(basename "$modl")) ==="
    busy=$(docker ps --filter "publish=$PORT" --format '{{.Names}}' | grep -vx "$name" || true)
    [ -z "$busy" ] || die "port $PORT is in use by container '$busy' (docker rm -f $busy, or use --port)"
    t0=$SECONDS
    setup_opts=(--image "$v" --port "$PORT" --modl "$modl" -y)
    $SIGNED && setup_opts+=(--signed)
    if ! "$ROOT/scripts/setup-ignition-container.sh" "$name" "${setup_opts[@]}"; then
        rows+=("| Ignition $v | Fail | Module did not start (docker logs $name) |")
        failed=$((failed + 1))
        $KEEP || docker rm -f "$name" >/dev/null 2>&1 || true
        continue
    fi
    jre=$(docker exec "$name" sh -c "$IGN/lib/runtime/jre-nix/bin/java -version 2>&1" | head -1 | sed -E 's/.*version "([^"]+)".*/\1/' || true)

    runs="$ROOT/spike/browser-client/runs/versions-$v"
    set +e
    chrome="$CHROME"; [ -x "$CHROME" ] && chrome="$(hostpath "$CHROME")"
    out=$(env ${CDP:+HL_CDP_PORT=$CDP} java "$(hostpath "$ROOT/spike/browser-client/tools/HlCheck.java")" "$chrome" \
        "http://127.0.0.1:$PORT/system/halflife/" "$(hostpath "$runs")" \
        "eval:fetch('/system/halflife/health').then(r=>r.text())" \
        "eval:fetch('/system/halflife/admin/state').then(r=>r.text())" \
        "go:/system/halflife/play?map=c0a0&skill=2" "wait:$WAIT" \
        "eval:JSON.stringify({map:hl.map,first:hl.firstFrameMs,fps:Math.round(hl.fps||0),mb:Math.round(hl.dataBytes/1e6)})" \
        shot:c0a0 "go:/system/halflife/" wait:1 \
        'eval:(async()=>{localStorage.setItem("hl.matchName","Tester");for(let i=0;i<60;i++){const r=await fetch("/system/halflife/mp/create",{method:"POST",body:new URLSearchParams({map:"crossfire",timeLimit:"2"})});const j=await r.json();if(j.id){localStorage.setItem("mt",j.id);return "match "+j.id}await new Promise(s=>setTimeout(s,1000))}return "no match"})()' \
        'eval:location.href="/system/halflife/play?match="+localStorage.getItem("mt")+"&named=1","joining"' "wait:$WAIT" \
        'eval:JSON.stringify({joined:hl.map,cs:Module._Host_EmscriptenClientState?Module._Host_EmscriptenClientState():-1,down:match.down,joinMs:Math.round(match.joinMs)})' shot:crossfire 2>&1)
    set -e
    echo "$out" | grep "eval\|TIMEOUT\|Exception" | cut -c1-220 || true
    result=$(echo "$out" | grep 'eval JSON.stringify({map' | tail -1 | sed 's/.* = //' || true)
    val() { echo "$result" | sed -n "s/.*\"$1\":\"\{0,1\}\([^\",}]*\).*/\1/p"; }
    mresult=$(echo "$out" | grep 'eval JSON.stringify({joined' | tail -1 | sed 's/.* = //' || true)
    mval() { echo "$mresult" | sed -n "s/.*\"$1\":\"\{0,1\}\([^\",}]*\).*/\1/p"; }

    errlines=$(docker logs "$name" 2>&1 | grep -E 'HalfLife|Half-Life|H\.(Module|Servlet|Access|Packs)' | grep -E '\| E \[|Exception' || true)
    errors=$(printf '%s' "$errlines" | grep -c . || true)
    echo "  module errors in the gateway log: $errors"
    [ -z "$errlines" ] || printf '%s\n' "$errlines" | head -5 | cut -c1-300 | sed 's/^/    /'

    gw="Ignition $v gateway (Docker, Linux, Java ${jre:-?})"
    if [ "$(val map)" = "c0a0" ] && [ "$(mval joined)" = "crossfire" ] && [ "$(mval cs)" = "2" ] && [ "${mval_down:=$(mval down)}" -gt 0 ] 2>/dev/null && [ "${errors:-0}" -eq 0 ]; then
        rows+=("| $gw | Tested | Smoke test passed: c0a0 drawn in Chrome after $(( $(val first) / 1000 )) s, $(val fps) fps (SwiftShader), $(val mb) MB of game data; a crossfire match on the gateway joined in $(( $(mval joinMs) / 1000 )) s |")
    else
        rows+=("| $gw | Fail | See the output above (single-player: ${result:-none}; match: ${mresult:-none}); $errors module errors logged |")
        failed=$((failed + 1))
    fi
    echo "  took $((SECONDS - t0))s"
    if $KEEP; then
        echo "  kept: http://127.0.0.1:$PORT/system/halflife (docker rm -f $name to remove)"
        PORT=$((PORT + 1))
    else
        docker rm -f "$name" >/dev/null
    fi
done

echo
echo "| Gateway | Status | Notes |"
echo "|---|---|---|"
printf '%s\n' "${rows[@]}"
[ "$failed" -eq 0 ] || { echo; echo "$failed version(s) failed."; exit 1; }
