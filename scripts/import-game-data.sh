#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# Copy your Half-Life game data into the standard layout the module reads, for a test gateway
# (scripts/setup-ignition-container.sh) or to copy into a gateway's user-lib/halflife/ by hand.
#
# Usage: scripts/import-game-data.sh <your Half-Life folder> [destination]   (Windows: Git Bash,
#        or scripts\import-game-data.ps1)
#   <your Half-Life folder>  the one holding valve/, e.g. Steam's steamapps/common/Half-Life
#   destination              default assets/halflife-data
#
# Layout written:
#   valve/      the game's data: maps, models, sounds, sprites, WADs, media (music), configs
#   valve_hd/   the High Definition models, when the install has them (a default Steam install
#               does): the Player bar's Models: HD. Without it, players get the original models
#
# File and folder names are lower-cased (Steam's mix of cases; the gateway may run on Linux, where
# names are case-sensitive). Left out: the game's own Windows, Linux and macOS libraries and
# programs (the browser runs its own builds) and overviews/ (multiplayer overview images).
# The 25th anniversary release (valve/steam.inf PatchVersion 1.1.2.2) is the one tested.
set -euo pipefail

[ $# -ge 1 ] || { sed -n '5,21p' "$0"; exit 1; }
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SRC="$1"
DEST="${2:-$ROOT/assets/halflife-data}"

valve=""
for d in "$SRC"/*; do
    [ -d "$d" ] && [ "$(basename "$d" | tr '[:upper:]' '[:lower:]')" = valve ] && valve="$d"
done
[ -n "$valve" ] || { echo "ERROR: no valve folder under $SRC" >&2; exit 1; }
[ -f "$valve/liblist.gam" ] || { echo "ERROR: $valve has no liblist.gam (not Half-Life's game folder?)" >&2; exit 1; }

rm -rf "$DEST/valve" "$DEST/valve_hd"
mkdir -p "$DEST/valve"
n=0
while IFS= read -r -d '' f; do
    rel="${f#"$valve"/}"
    low="$(echo "$rel" | tr '[:upper:]' '[:lower:]')"
    case "$low" in
        overviews/*|*.dll|*.so|*.dylib|*.exe|*.icns) continue ;;
    esac
    mkdir -p "$DEST/valve/$(dirname "$low")"
    cp -f "$f" "$DEST/valve/$low"
    n=$((n + 1))
done < <(find "$valve" -type f -print0)

maps=$(find "$DEST/valve/maps" -maxdepth 1 -name '*.bsp' | wc -l | tr -d ' ')
size=$(du -sm "$DEST/valve" | cut -f1)
ver=$(sed -n 's/^PatchVersion=//p' "$DEST/valve/steam.inf" 2>/dev/null | tr -d '\r' || true)
echo "valve: $n files, $maps maps, $size MB$([ -n "$ver" ] && echo ", version $ver") -> $DEST"
[ -f "$DEST/valve/halflife.wad" ] || echo "WARNING: no halflife.wad (incomplete install?)"

# The High Definition pack (Gearbox's, from Blue Shift), beside valve/, lower-cased the same way
hd=""
for d in "$SRC"/*; do
    [ -d "$d" ] && [ "$(basename "$d" | tr '[:upper:]' '[:lower:]')" = valve_hd ] && hd="$d"
done
if [ -n "$hd" ]; then
    mkdir -p "$DEST/valve_hd"
    h=0
    while IFS= read -r -d '' f; do
        low="$(echo "${f#"$hd"/}" | tr '[:upper:]' '[:lower:]')"
        mkdir -p "$DEST/valve_hd/$(dirname "$low")"
        cp -f "$f" "$DEST/valve_hd/$low"
        h=$((h + 1))
    done < <(find "$hd" -type f -print0)
    echo "valve_hd: $h files, $(du -sm "$DEST/valve_hd" | cut -f1) MB (HD models)"
else
    echo "valve_hd: not in this install (the HD models are optional; players get the original ones)"
fi
