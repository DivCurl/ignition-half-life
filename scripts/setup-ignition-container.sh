#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# Create a throwaway Ignition gateway in Docker with the Half-Life module and your game data,
# commission it, and wait until its games are ready. Deletes an existing container of that name.
#
# Usage: scripts/setup-ignition-container.sh <container-name> [options]   (Windows: Git Bash,
#        or scripts\setup-ignition-container.ps1)
#
# Options:
#   --port PORT     host port for the gateway (default 18091)
#   --image TAG     Ignition image tag (default 8.3.1)
#   --data DIR      game data in the standard layout (default assets/halflife-data; create it with
#                   scripts/import-game-data.sh)
#   --modl FILE     module to install (default: newest ignition-module/build/halflife-perspective-v*.modl;
#                   a -signed.modl when --signed is given)
#   --signed        install the signed build; the gateway keeps refusing unsigned modules
#   --heap MB       gateway Java heap (default 3072; a stock Ignition install has 1024)
#   -y              don't ask before deleting an existing container
#
# The gateway admin login is admin / $HALFLIFE_TEST_ADMIN_PASSWORD (default halflife-test-pw).
# Afterwards: scripts/deploy-module.sh <name> for a new build, scripts/deploy-assets.sh <name>
# for new game data, docker rm -f <name> to remove it.
set -euo pipefail
. "$(dirname "$0")/lib/gateway.sh"

[ $# -ge 1 ] && [ "${1#-}" = "$1" ] || { sed -n '5,24p' "$0"; exit 1; }
NAME="$1"; shift
PORT=18091
TAG=8.3.1
DATA="$ROOT/assets/halflife-data"
MODL=""
SIGNED=false
HEAP=3072
YES=false
ADMIN_PW="${HALFLIFE_TEST_ADMIN_PASSWORD:-halflife-test-pw}"
while [ $# -gt 0 ]; do
    case "$1" in
        --port)   PORT="$2"; shift ;;
        --image)  TAG="$2"; shift ;;
        --data)   DATA="$2"; shift ;;
        --modl)   MODL="$2"; shift ;;
        --signed) SIGNED=true ;;
        --heap)   HEAP="$2"; shift ;;
        -y)       YES=true ;;
        *) die "unknown option $1" ;;
    esac
    shift
done
BASE="http://127.0.0.1:$PORT"

require_docker
modl=$(find_modl "$MODL" "$SIGNED")
if docker inspect "$NAME" >/dev/null 2>&1 && ! $YES; then
    echo "Container '$NAME' exists. It will be DELETED and recreated, with all its gateway data."
    read -rp "Type the container name to continue: " confirm
    [ "$confirm" = "$NAME" ] || die "aborted (use -y to skip this prompt)"
fi
docker rm -f "$NAME" >/dev/null 2>&1 || true
jvm=(-- "wrapper.java.maxmemory=$HEAP")
$SIGNED || jvm+=(-Dignition.allowunsignedmodules=true)
docker create --name "$NAME" -p "$PORT:8088" \
    -e ACCEPT_IGNITION_EULA=Y -e GATEWAY_ADMIN_USERNAME=admin -e GATEWAY_ADMIN_PASSWORD="$ADMIN_PW" \
    -e IGNITION_EDITION=standard "inductiveautomation/ignition:$TAG" "${jvm[@]}" >/dev/null
# Modules must be in place before the first start, or the gateway ignores them.
docker cp "$(hostpath "$modl")" "$NAME:$IGN/user-lib/modules/halflife-perspective.modl"
docker start "$NAME" >/dev/null
copy_data "$NAME" "$DATA"
copy_gamecode "$NAME" "$modl"
echo "Module: $(basename "$modl"); commissioning..."

commission "$PORT"
wait_ready "$PORT"
echo "Gateway login: admin / $ADMIN_PW"
