#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# The match server's warm-up, measured: restart the test gateway (a fresh JVM: nothing compiled
# yet), run the load test (browsers join one match and play), then list the match's stalls from the
# gateway's log (more than 100 ms between two server frames: the frame's own work, the JVM's
# pauses, garbage collection).
#
#   spike/route-c/warmup-measure.sh [CONTAINER] [PORT] [PLAYERS] [SECONDS] [TAG]
#   e.g. spike/route-c/warmup-measure.sh halflife-test 18091 3 90 base1
# NO_RESTART=1: on the running gateway (warm: its code already compiled). Output:
# spike/route-c/runs/warmup-TAG.txt
set -u
CT="${1:-halflife-test}"; PORT="${2:-18091}"; N="${3:-3}"; SECS="${4:-90}"; TAG="${5:-run}"
HERE="$(cd "$(dirname "$0")" && pwd)"
OUT="$HERE/runs/warmup-$TAG.txt"
mkdir -p "$HERE/runs"
GW="http://127.0.0.1:$PORT"
if [ -z "${NO_RESTART:-}" ]; then
  docker restart "$CT" > /dev/null
  for i in $(seq 1 120); do
    curl -s -o /dev/null -w '%{http_code}' "$GW/system/halflife/health" | grep -q 200 && break
    sleep 2
  done
fi
SINCE="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
# WAIT_WARM=1: the server compiled and warmed up before the players come (a match request starts
# the compile; no match is made while it runs)
if [ -n "${WAIT_WARM:-}" ]; then
  J="$(mktemp)"
  curl -s -c "$J" -b "$J" -o /dev/null "$GW/system/halflife/"
  curl -s -c "$J" -b "$J" -H "Origin: $GW" -d "map=crossfire&maxPlayers=4" -o /dev/null "$GW/system/halflife/mp/create"
  for i in $(seq 1 120); do
    docker logs --since "$SINCE" "$CT" 2>&1 | grep -q "game server warm-up" && break
    sleep 1
  done
  rm -f "$J"
fi
{
  echo "== $TAG: $N players, $SECS s, $( [ -z "${NO_RESTART:-}" ] && echo fresh JVM || echo running JVM ), $(date)"
  bash "$HERE/../browser-client/load-test.sh" "$GW" "$N" "$SECS" crossfire 2>&1 | grep -v "^\[" | grep "match \|s: players"
  echo "-- the gateway's log:"
  docker logs --since "$SINCE" "$CT" 2>&1 | grep -o "\[[0-9:.]*\]: Half-Life: \(game server\|warm-up\|\[match [0-9a-f]*\] \(stall\|started\|ended\)\).*" | cut -c1-220
  echo "-- stalls: $(docker logs --since "$SINCE" "$CT" 2>&1 | grep -c '] stall: ')"
} | tee "$OUT"
