#!/bin/bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# package-halflife-modl.sh
# Packages the Half-Life Perspective Ignition module into deployable .modl files.
#
# Run from the repo root or the ignition-module directory:
#   bash ignition-module/package-halflife-modl.sh
#
# Requires: zip, xmllint (or falls back to grep/sed for version parsing)
# Staging is done in /tmp to avoid file-lock conflicts with open editors.
# Output: ignition-module/build/halflife-perspective-vX.Y.Z.modl
#         ignition-module/build/halflife-perspective-vX.Y.Z-signed.modl  (if a signing keystore exists)
#
# Signing: if signing/halflife-signing.p12 (or $HALFLIFE_SIGNING_KEYSTORE) exists, the module is also
# signed via signing/sign-modl.sh. Create a keystore once with signing/new-signing-cert.sh.
# Pass --no-sign to skip signing. When one run makes several modules, the password is asked for
# once (or read from $HALFLIFE_SIGNING_PASSWORD, or the keystore's .password file) and signs
# them all.
#
# Target Ignition line (--target):
#   8.3   (default) requires Ignition 8.3.0+, as declared in module.xml
#   2027  declares Ignition 2027.2.0+ (2027.x gateways refuse 8.3-declared modules). Same compiled
#         code as the 8.3 build (compiled against the 8.3 SDK); passes the smoke test on
#         2027.2.0-beta2 (scripts/test-ignition-versions). Not compiled against the 2027 SDK.
#         Output: halflife-perspective-vX.Y.Z-ign2027.modl (and -ign2027-signed.modl)
#   all   both of the above
#
# --demo: the showcase modules instead, for the chosen target(s):
#         halflife-perspective-vX.Y.Z-showcase.modl (-ign2027-showcase.modl for 2027), named
#         "Ignition Half-Life Showcase" with the release's module id (installing one replaces the
#         other). Kept locally; showcase modules are not released.
# --all:  everything this port makes: both targets, release and demo.
#
# Release modules come from gateway/target/gateway.jar (mvn clean package), demo modules from
# gateway/target-demo/gateway.jar (mvn -Pdemo clean package). Each jar is checked first: its browser
# client and match server must be exactly the client and server builds, and a release jar must hold
# none of the demo's code (scripts/lib/check-jar-demo.py), a demo jar all of it.
#
# Usage: bash ignition-module/package-halflife-modl.sh [--target 8.3|2027|all] [--demo] [--all] [--no-sign]

set -e

# Declared minimum Ignition version for the 2027.x build.
IGN2027_MIN_VERSION="2027.2.0"

# The demo build (gateway/src/demo, Maven profile "demo"): see docs/building.md
HAS_DEMO=1

NO_SIGN=0
TARGET="8.3"
TARGET_SET=0
DEMO=0
ALL=0
while [ $# -gt 0 ]; do
    case "$1" in
        --no-sign) NO_SIGN=1 ;;
        --target)  TARGET="${2:-}"; TARGET_SET=1; shift ;;
        --demo)    DEMO=1 ;;
        --all)     ALL=1 ;;
        *) echo "ERROR: unknown option $1 (use --target 8.3|2027|all, --demo, --all, --no-sign)" >&2; exit 1 ;;
    esac
    shift
done
case "$TARGET" in 8.3|2027|all) ;; *) echo "ERROR: --target must be 8.3, 2027 or all" >&2; exit 1 ;; esac
if [ $ALL -eq 1 ] && { [ $TARGET_SET -eq 1 ] || [ $DEMO -eq 1 ]; }; then
    echo "ERROR: --all already means every target, release and demo; leave out --target and --demo." >&2; exit 1
fi
if [ $DEMO -eq 1 ] && [ $HAS_DEMO -eq 0 ]; then
    echo "ERROR: no demo build in this port yet (--demo). Leave it out to build the release modules." >&2; exit 1
fi

# What to build: "TARGET FLAVOR" pairs (FLAVOR is release or demo)
if [ $ALL -eq 1 ] || [ "$TARGET" = "all" ]; then TARGETS="8.3 2027"; else TARGETS="$TARGET"; fi
BUILDS=()
for T in $TARGETS; do
    if [ $ALL -eq 1 ]; then
        BUILDS+=("$T release")
        [ $HAS_DEMO -eq 0 ] || BUILDS+=("$T demo")
    elif [ $DEMO -eq 1 ]; then
        BUILDS+=("$T demo")
    else
        BUILDS+=("$T release")
    fi
done
[ $ALL -eq 0 ] || [ $HAS_DEMO -eq 1 ] || echo "--all: no demo build in this port yet, so the release modules for both targets."

command -v zip >/dev/null || { echo "ERROR: 'zip' not found - install it (e.g. apt install zip)." >&2; exit 1; }

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"   # <repo>/ignition-module/
SRC="$(dirname "$SCRIPT_DIR")"                                # <repo>/
OUT="$SCRIPT_DIR/build"                                       # <repo>/ignition-module/build/
STAGE="/tmp/halflife-modl-stage"                                  # staging area

# Read version from module.xml
if command -v xmllint &>/dev/null; then
    VER=$(xmllint --xpath 'string(/modules/module/version)' "$SCRIPT_DIR/module.xml")
else
    VER=$(sed -n 's:.*<version>\(.*\)</version>.*:\1:p' "$SCRIPT_DIR/module.xml" | head -1)
fi

# A build's inputs: gateway.jar (with the browser client inside) and any further jars module.xml
# lists, which the gateway build copies to its lib/ as <groupId>.<artifactId>.jar. The release's
# come from gateway/target/, the demo's (FLAVOR demo) from gateway/target-demo/.
JARS=$(sed -n 's:.*<jar scope="[A-Z]*">\(.*\)</jar>.*:\1:p' "$SCRIPT_DIR/module.xml")
jar_dir() { if [ "$1" = "demo" ]; then echo "$SCRIPT_DIR/gateway/target-demo"; else echo "$SCRIPT_DIR/gateway/target"; fi; }
jar_path() { if [ "$2" = "gateway.jar" ]; then echo "$(jar_dir "$1")/gateway.jar"; else echo "$(jar_dir "$1")/lib/$2"; fi; }

# Verify every input before touching anything (a missing or wrong jar must not leave half the set built)
for FLAVOR in $(printf '%s\n' "${BUILDS[@]}" | cut -d' ' -f2 | sort -u); do
    HOW="mvn clean package"; [ "$FLAVOR" = "demo" ] && HOW="mvn -Pdemo clean package"
    for JAR in $JARS; do
        FROM="$(jar_path "$FLAVOR" "$JAR")"
        [ -f "$FROM" ] || { echo "ERROR: missing $FROM - build the module first (scripts/build-client.sh, then $HOW in ignition-module/)" >&2; exit 1; }
    done
    # The jar's browser client and multiplayer server must be exactly the client and server builds (a
    # jar built without "clean" can keep a file a build no longer makes; one built before the server
    # has no server)
    python -I "$SCRIPT_DIR/../scripts/lib/check-jar-client.py" "$(jar_path "$FLAVOR" gateway.jar)" "$SCRIPT_DIR/../client/build/web" \
        "$SCRIPT_DIR/../server/build" "$SCRIPT_DIR/../build/gamecode" || exit 1
    # A release jar holds none of the demo build's code, a demo jar all of it
    python -I "$SCRIPT_DIR/../scripts/lib/check-jar-demo.py" "$(jar_path "$FLAVOR" gateway.jar)" "$FLAVOR" || exit 1
done

# Signing: decided once for the whole run
KEYSTORE="${HALFLIFE_SIGNING_KEYSTORE:-$SCRIPT_DIR/signing/halflife-signing.p12}"
SIGN=0
[ $NO_SIGN -eq 1 ] || [ ! -f "$KEYSTORE" ] || SIGN=1

BUILT=()

# Packages one module (TARGET FLAVOR) and adds the files it wrote to BUILT
build_module() {
    local TARGET="$1" FLAVOR="$2" MIN_IGN SUFFIX ZIP MODL
    if [ "$TARGET" = "2027" ]; then
        MIN_IGN="$IGN2027_MIN_VERSION"; SUFFIX="-ign2027"
    else
        MIN_IGN=$(sed -n 's:.*<requiredIgnitionVersion>\(.*\)</requiredIgnitionVersion>.*:\1:p' "$SCRIPT_DIR/module.xml" | head -1)
        SUFFIX=""
    fi
    [ "$FLAVOR" = "demo" ] && SUFFIX="$SUFFIX-showcase"

    echo ""
    echo "============================================================"
    echo "  Half-Life Perspective Module Packager  v$VER"
    echo "============================================================"
    echo "  Target:  Ignition $TARGET (requires $MIN_IGN+)$([ "$FLAVOR" = "demo" ] && echo ', demo build')"
    echo "  Source:  $SRC"
    echo "  Stage:   $STAGE"
    echo "  Output:  $OUT"
    echo "============================================================"
    if [ "$TARGET" = "2027" ]; then
        echo "  2027.x build: the 8.3 build's code with the declared version changed;"
        echo "  smoke-tested on 2027.2.0-beta2, not compiled against the 2027 SDK."
    fi
    echo ""

    # Clean and create staging dir
    rm -rf "$STAGE"
    mkdir -p "$STAGE"

    # Ensure output dir exists
    mkdir -p "$OUT"

    # Copy module files into staging dir
    cp "$SCRIPT_DIR/module.xml" "$STAGE/module.xml"
    for JAR in $JARS; do cp "$(jar_path "$FLAVOR" "$JAR")" "$STAGE/$JAR"; done

    # Target line (and the demo's name): set in the STAGED module.xml only
    sed -i.bak "s:<requiredIgnitionVersion>[^<]*</requiredIgnitionVersion>:<requiredIgnitionVersion>$MIN_IGN</requiredIgnitionVersion>:" "$STAGE/module.xml"
    [ "$FLAVOR" = "demo" ] && sed -i.bak "s:<name>[^<]*</name>:<name>Ignition Half-Life Showcase</name>:" "$STAGE/module.xml"
    rm -f "$STAGE/module.xml.bak"

    echo "Staged files:"
    ls -lh "$STAGE"

    # Zip staged files and copy as .modl
    ZIP="/tmp/halflife-perspective-v$VER$SUFFIX.zip"
    MODL="$OUT/halflife-perspective-v$VER$SUFFIX.modl"

    rm -f "$ZIP" "$MODL" "${MODL%.modl}-signed.modl"   # never leave a stale signed build behind
    (cd "$STAGE" && zip -q "$ZIP" *)
    cp "$ZIP" "$MODL"

    echo ""
    echo "Done! Modl file:"
    ls -lh "$MODL"
    BUILT+=("$MODL")

    # Sign (optional)
    if [ $NO_SIGN -eq 1 ]; then
        echo "Skipping signing (--no-sign)."
    elif [ $SIGN -eq 1 ]; then
        bash "$SCRIPT_DIR/signing/sign-modl.sh" "$MODL" \
            || { echo "Signing failed; the unsigned module above is still available." >&2; exit 1; }
        BUILT+=("${MODL%.modl}-signed.modl")
    else
        echo "Module is UNSIGNED (no keystore at $KEYSTORE)."
        echo "To produce a signed module, run once:  bash ignition-module/signing/new-signing-cert.sh"
    fi
}

# Several modules: ask for the password once, for every module's signing (sign-modl.sh reads it
# from this run's environment), unless sign-modl.sh finds it in the keystore's .password file
if [ $SIGN -eq 1 ] && [ ${#BUILDS[@]} -gt 1 ] && [ -z "${HALFLIFE_SIGNING_PASSWORD:-}" ] \
    && [ ! -f "${KEYSTORE%.*}.password" ]; then
    read -rsp "Password for $(basename "$KEYSTORE"): " HALFLIFE_SIGNING_PASSWORD; echo
    export HALFLIFE_SIGNING_PASSWORD
fi

for B in "${BUILDS[@]}"; do build_module $B; done

echo ""
echo "============================================================"
echo "  Built ${#BUILDS[@]} module(s) in $OUT"
echo "============================================================"
for F in "${BUILT[@]}"; do printf '  %-58s %12s bytes\n' "$(basename "$F")" "$(wc -c < "$F" | tr -d ' ')"; done
