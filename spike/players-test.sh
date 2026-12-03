#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# Players anonymous or signed in, and the audit's gateway fixes, against a test gateway over HTTP.
#   bash spike/players-test.sh [BASE]   (default http://127.0.0.1:18091/system/halflife)
# Creates test players named t<random>; the container keeps them (user-lib/halflife/players/).
# Uses this address's sign-in attempts: run it at most once in 5 minutes.
set -u
B="${1:-http://127.0.0.1:18091/system/halflife}"
T="$(mktemp -d)"
pass=0; fail=0
check() {   # name, expected, actual
  if [ "$2" = "$3" ]; then pass=$((pass+1)); echo "ok   $1"; else fail=$((fail+1)); echo "FAIL $1: expected [$2] got [$3]"; fi
}
code() { curl -s -o "$T/body" -w '%{http_code}' "$@"; }
hex() { head -c16 /dev/urandom | od -An -tx1 | tr -d ' \n'; }
A="$T/a" C="$T/c"   # two browsers
curl -s -c "$A" -b "$A" "$B/" -o "$T/start-a.html"
curl -s -c "$C" -b "$C" "$B/" -o /dev/null
grep -q 'class="who">Anonymous' "$T/start-a.html"; check "start page: anonymous" 0 $?
grep -q 'id="savesSignIn"' "$T/start-a.html"; check "saves card: sign-in link" 0 $?

# Anonymous games: started by the page's first request (new=1), one per browser, another browser
# can't use it, ended by a new game
G1=$(hex); G2=$(hex); G0=$(hex)
check "unstarted game refused" 410 "$(code -b "$A" -X PUT --data-binary 'x' "$B/store/save/s0.sav?game=$G0")"
check "anon start" 200 "$(code -b "$A" "$B/store/?game=$G1&new=1")"
check "cross-site start refused" 410 "$(code -b "$A" -H 'Sec-Fetch-Site: cross-site' "$B/store/?game=$G0&new=1")"
check "running game kept after a cross-site start" 200 "$(code -b "$A" "$B/store/?game=$G1")"
check "anon put" 204 "$(code -b "$A" -X PUT --data-binary 'save one' "$B/store/save/s1.sav?game=$G1")"
check "anon list" 200 "$(code -b "$A" "$B/store/?game=$G1")"
grep -q '"save/s1.sav"' "$T/body"; check "anon list has the save" 0 $?
grep -q '"time":' "$T/body"; check "list has file times" 0 $?
check "form-typed put keeps its body" 204 "$(code -b "$A" -X PUT -H 'Content-Type: application/x-www-form-urlencoded' --data-binary 'abc=1' "$B/store/save/s9.sav?game=$G1")"
code -b "$A" "$B/store/save/s9.sav?game=$G1" > /dev/null
check "form-typed put stored 5 bytes" 5 "$(wc -c < "$T/body" | tr -d ' ')"
check "other browser refused" 403 "$(code -b "$C" "$B/store/?game=$G1")"
check "start page store refused (anon)" 403 "$(code -b "$A" "$B/store/")"
curl -s -c "$A" -b "$A" "$B/" -o "$T/start-a2.html"
grep -q "data-game=\"$G1\"" "$T/start-a2.html"; check "continue: running anon game" 0 $?
check "new game" 200 "$(code -b "$A" "$B/store/?game=$G2&new=1")"
check "old game ended" 410 "$(code -b "$A" "$B/store/?game=$G1")"
check "old game heartbeat ended" 410 "$(code -b "$A" -X POST -d '{}' "$B/heartbeat?game=$G1")"
check "new game heartbeat" 200 "$(code -b "$A" -X POST -d '{"map":"c1a0"}' "$B/heartbeat?game=$G2")"
check "game/end" 200 "$(code -b "$A" -X POST --data "game=$G2" "$B/game/end")"
check "ended game refused" 410 "$(code -b "$A" "$B/store/?game=$G2")"

# Sign-in: a new pair asks first; create; the start page shows the name
N="t$(hex | head -c8)"
check "bad password" 400 "$(code -b "$A" -X POST --data "name=$N&password=123" "$B/player/signin")"
check "new pair asks" 200 "$(code -b "$A" -X POST --data "name=$N&password=secret123" "$B/player/signin")"
grep -q '"new":true' "$T/body"; check "new: true" 0 $?
# keep: an anonymous game running with a save becomes the new player's
G3=$(hex)
code -b "$A" "$B/store/?game=$G3&new=1" > /dev/null
code -b "$A" -X PUT --data-binary 'kept save' "$B/store/save/k1.sav?game=$G3" >/dev/null
code -b "$A" -X POST --data "name=$N&password=secret123" "$B/player/signin" >/dev/null
grep -q '"anonSaves":1' "$T/body"; check "offers the anon game's save" 0 $?
check "create" 200 "$(code -c "$A" -b "$A" -X POST --data "name=$N&password=secret123&create=1&keep=1" "$B/player/signin")"
grep -q '"created":true' "$T/body"; check "created: true" 0 $?
# The kept game's page asking before the sign-in's cookie reached it: try again, not signed out
AID=$(awk '$6 == "hlplayer" { print $7 }' "$A")
check "kept game, page without the new cookie: try again" 503 "$(code -H "Cookie: hlplayer=$AID" -X PUT --data-binary 'x' "$B/store/save/k2.sav?game=$G3")"
curl -s -c "$A" -b "$A" "$B/" -o "$T/start-a3.html"
grep -q "class=\"who signed\">$N" "$T/start-a3.html"; check "start page: signed in" 0 $?
grep -q 'data-save="k1"' "$T/start-a3.html"; check "kept save listed" 0 $?
check "kept game goes on as the player" 200 "$(code -b "$A" "$B/store/?game=$G3")"
grep -q '"save/k1.sav"' "$T/body"; check "kept game's store is the player's" 0 $?
check "start page store (signed)" 200 "$(code -b "$A" "$B/store/")"
check "thumb needs sign-in" 403 "$(code -b "$C" "$B/thumb/k1")"
# A picture declaring a huge size is refused before it is decoded (a 54-byte BMP of 25000 x 25000)
python -I -c "import struct,sys; sys.stdout.buffer.write(b'BM'+struct.pack('<IHHI',54,0,0,54)+struct.pack('<IiiHHIIiiII',40,25000,25000,1,24,0,0,0,0,0,0))" > "$T/huge.bmp"
G4=$(hex)
check "signed game start (p=1)" 200 "$(code -b "$A" "$B/store/?game=$G4&p=1&new=1")"
check "huge picture stored" 204 "$(code -b "$A" -X PUT --data-binary @"$T/huge.bmp" "$B/store/save/huge.bmp?game=$G4&p=1")"
check "huge picture: no thumbnail" 415 "$(code -b "$A" "$B/thumb/huge")"
code -b "$A" -X DELETE "$B/store/save/huge.bmp?game=$G4&p=1" > /dev/null

# A signed-in game is bound: after sign-out it's refused (409), also once the binding is gone (p=1)
check "signed put" 204 "$(code -b "$A" -X PUT --data-binary 'two' "$B/store/save/s2.sav?game=$G4&p=1")"
check "sign out" 200 "$(code -c "$A" -b "$A" -X POST "$B/player/signout")"
check "signed game after sign-out" 409 "$(code -b "$A" -X PUT --data-binary 'x' "$B/store/save/s3.sav?game=$G4&p=1")"
check "signed heartbeat after sign-out" 409 "$(code -b "$A" -X POST -d '{}' "$B/heartbeat?game=$G4&p=1")"
G5=$(hex)
check "unbound signed game, signed out" 409 "$(code -b "$A" -X PUT --data-binary 'x' "$B/store/save/s3.sav?game=$G5&p=1")"
# Sign in again from the other browser: same player, both saves
check "sign in elsewhere" 200 "$(code -c "$C" -b "$C" -X POST --data "name=${N^^}&password=secret123" "$B/player/signin")"
grep -q '"saves":2' "$T/body"; check "same player (name case ignored), 2 saves" 0 $?

# Guessing: wrong passwords count, with or without create=1, until the address is locked out
# (counted so far from here: the new pair asked twice, and the create: 3 of 5)
code -b "$C" -X POST --data "name=$N&password=wrong4567" "$B/player/signin" > /dev/null   # 4: a new pair
grep -q '"new":true' "$T/body"; check "wrong password asks to create" 0 $?
check "wrong guess with create=1 (5th)" 200 "$(code -b "$C" -X POST --data "name=$N&password=wrong5678&create=1" "$B/player/signin")"
check "6th guess locked out" 429 "$(code -b "$C" -X POST --data "name=$N&password=wrong6789&create=1" "$B/player/signin")"
check "right password locked out too" 429 "$(code -b "$C" -X POST --data "name=$N&password=secret123" "$B/player/signin")"

# At most 300 files in a store (empty ones cost no bytes): the 301st is refused, an existing one
# can still be written
G4=$(hex)
code -b "$C" "$B/store/?game=$G4&new=1" > /dev/null
for i in $(seq 1 300); do code -b "$C" -X PUT --data-binary '' "$B/store/save/f$i.map?game=$G4" > /dev/null; done
check "file 301 refused" 507 "$(code -b "$C" -X PUT --data-binary '' "$B/store/save/f301.map?game=$G4")"
check "an existing file still written" 204 "$(code -b "$C" -X PUT --data-binary 'c1a0' "$B/store/save/f1.map?game=$G4")"
code -b "$C" -X POST --data "game=$G4" "$B/game/end" > /dev/null

echo "passed $pass, failed $fail"
rm -rf "$T"
[ "$fail" = 0 ]
