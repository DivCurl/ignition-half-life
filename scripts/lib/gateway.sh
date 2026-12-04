#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# Shared by setup-ignition-container.sh, deploy-assets.sh and deploy-module.sh (sourced, not run).

export MSYS_NO_PATHCONV=1   # Git Bash: don't rewrite container paths

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
IGN=/usr/local/bin/ignition

die() { echo "ERROR: $*" >&2; exit 1; }

# Host paths for docker cp: Docker on Windows needs C:\... rather than Git Bash's /c/...
hostpath() { if command -v cygpath >/dev/null 2>&1; then cygpath -w "$1"; else echo "$1"; fi; }

require_docker() { docker info >/dev/null 2>&1 || die "Docker is not running."; }

require_container() {
    docker inspect "$1" >/dev/null 2>&1 || die "no container '$1' (run scripts/setup-ignition-container.sh $1 first)"
}

# Host port the container publishes the gateway on (8088 inside), or empty.
container_port() { docker port "$1" 8088/tcp 2>/dev/null | head -1 | sed 's/.*://'; }

# Newest built module, or $1 if given; a -signed.modl when $2 is true; the showcase build's
# (-showcase.modl) when $3 is true, else a release (never an older build's -demo.modl).
find_modl() {
    local modl="$1" signed="$2" demo="${3:-false}" pattern f
    if [ -n "$modl" ]; then
        [ -f "$modl" ] || die "not found: $modl"
        echo "$modl"
        return
    fi
    if [ "$demo" = true ]; then
        pattern='halflife-perspective-v*-showcase.modl'
        [ "$signed" = true ] && pattern='halflife-perspective-v*-showcase-signed.modl'
        f=$(ls -t "$ROOT"/ignition-module/build/$pattern 2>/dev/null | grep -v -- '-ign2027' | head -1 || true)
        [ -n "$f" ] || die "no showcase module in ignition-module/build/ (mvn -Pdemo clean package, then package-halflife-modl --demo; see docs/building.md)"
        echo "$f"
        return
    fi
    pattern='halflife-perspective-v*[0-9].modl'
    [ "$signed" = true ] && pattern='halflife-perspective-v*-signed.modl'
    f=$(ls -t "$ROOT"/ignition-module/build/$pattern 2>/dev/null | grep -v -- '-ign2027' | grep -v -E -- '-(demo|showcase)' | head -1 || true)
    [ -n "$f" ] || die "no built module in ignition-module/build/ (see docs/building.md)"
    echo "$f"
}

# Copies the game data folder (standard layout, see import-game-data) to user-lib/halflife/.
copy_data() {
    local name="$1" data="$2"
    [ -f "$data/valve/liblist.gam" ] || die "no valve/liblist.gam in $data: run scripts/import-game-data.sh <your Half-Life folder> first"
    docker exec -u root "$name" mkdir -p "$IGN/user-lib/halflife"
    docker cp "$(hostpath "$data")/." "$name:$IGN/user-lib/halflife/"
    docker exec -u root "$name" chown -R ignition:ignition "$IGN/user-lib/halflife" 2>/dev/null || true
    echo "Game data: valve, $(find "$data/valve/maps" -maxdepth 1 -name '*.bsp' | wc -l | tr -d ' ') maps, $(du -sm "$data/valve" | cut -f1) MB"
}

# Copies the game code (the libraries the module doesn't carry) to user-lib/halflife/gamecode/, in
# place of what's there: HL_GAMECODE if set, else a gamecode/ folder beside the module (a release
# build's), else this checkout's build/gamecode/ (scripts/lib/game-code.py). It must be the game code
# the module was built with, or the module won't use it.
copy_gamecode() {
    local name="$1" modl="$2" gc="${HL_GAMECODE:-}"
    [ -n "$gc" ] || { [ -f "$(dirname "$modl")/gamecode/hl.so" ] && gc="$(dirname "$modl")/gamecode"; }
    [ -n "$gc" ] || gc="$ROOT/build/gamecode"
    [ -f "$gc/hl.so" ] || die "no game code in $gc (scripts/build-client.sh and scripts/build-server.sh assemble build/gamecode/)"
    docker exec -u root "$name" rm -rf "$IGN/user-lib/halflife/gamecode"
    docker exec -u root "$name" mkdir -p "$IGN/user-lib/halflife"
    docker cp "$(hostpath "$gc")" "$name:$IGN/user-lib/halflife/gamecode"
    docker exec -u root "$name" chown -R ignition:ignition "$IGN/user-lib/halflife/gamecode" 2>/dev/null || true
    echo "Game code: $gc"
}

# Gets a gateway through commissioning after a start with a module it hasn't seen signed by this
# certificate: accepts the module's certificate, then finishes commissioning and starts the gateway.
# Returns once the module answers on http://127.0.0.1:<port> (or after 6 minutes; wait_ready follows).
commission() {
    local base="http://127.0.0.1:$1" accepted=false finished=false empty=0 start=$SECONDS b
    while [ $((SECONDS - start)) -lt 360 ]; do
        # Only the module's own health JSON counts: while commissioning, other paths redirect
        curl -s -m 3 "$base/system/halflife/health" | grep -q '"status":' && return 0
        b=$(curl -s -m 3 "$base/bootstrap" || true)
        if echo "$b" | grep -q '"modules"' && ! $accepted; then
            if curl -s -m 5 "$base/get-step?step=modules" | grep -q 'com.halflife.perspective'; then
                curl -s -o /dev/null -m 10 -X POST -H 'Content-Type: application/json'                     -d '{"id":"modules","step":"modules","data":{"acceptedLicenses":[],"acceptedCertificates":["com.halflife.perspective"]}}'                     "$base/post-step" && accepted=true && echo "Accepted the module's certificate"
            fi
        elif echo "$b" | grep -q '"steps":{}' && ! $finished; then
            empty=$((empty + 1))
            if $accepted || [ $empty -ge 3 ]; then
                curl -s -o /dev/null -m 10 -X POST -H 'Content-Type: application/json'                     -d '{"id":"finished","step":"finished","data":{"startGateway":true}}' "$base/post-step" && finished=true
            fi
        fi
        sleep 4
    done
}

# Waits until the module reports its games ready on http://127.0.0.1:<port>. A first start (or new
# game data) builds the browsers' packs first, a few minutes on a small gateway.
wait_ready() {
    local base="http://127.0.0.1:$1" start=$SECONDS
    until curl -s -m 3 "$base/system/halflife/health" | grep -q '"status":"ready"'; do
        [ $((SECONDS - start)) -gt 900 ] && die "module not ready after 15 minutes (docker logs <container>)"
        sleep 4
    done
    echo "Ready after $((SECONDS - start))s: $base/system/halflife"
}

