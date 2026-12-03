#!/bin/bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# package-halflife-modl.sh
# Packages the Half-Life Perspective Ignition module into a deployable .modl file.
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
# --demo: the demo modules instead, for the chosen target(s). This port has no demo build yet, so
#         it stops with a message.
# --all:  everything this port makes: both targets, release, and demo once there is one (for now,
#         the same as --target all).
#
# Usage: bash ignition-module/package-halflife-modl.sh [--target 8.3|2027|all] [--demo] [--all] [--no-sign]

set -e

# Declared minimum Ignition version for the 2027.x build.
IGN2027_MIN_VERSION="2027.2.0"

# This port has no demo build yet. One that comes sets this to 1 and makes its module in
# build_module (the --demo branch there).
HAS_DEMO=0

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

# Verify all inputs exist before touching anything (a missing JAR must not yield a partial .modl)
# gateway.jar (with the browser client inside); any further jars module.xml lists, which the gateway build
# copies to gateway/target/lib/ as <groupId>.<artifactId>.jar. Every jar module.xml lists must exist.
JARS=$(sed -n 's:.*<jar scope="[A-Z]*">\(.*\)</jar>.*:\1:p' "$SCRIPT_DIR/module.xml")
jar_path() { if [ "$1" = "gateway.jar" ]; then echo "$SCRIPT_DIR/gateway/target/gateway.jar"; else echo "$SCRIPT_DIR/gateway/target/lib/$1"; fi; }
for JAR in $JARS; do
    FROM="$(jar_path "$JAR")"
    [ -f "$FROM" ] || { echo "ERROR: missing $FROM - build the module first (scripts/build-client.sh, then mvn clean package in ignition-module/)" >&2; exit 1; }
done
# The jar's browser client and multiplayer server must be exactly the client and server builds (a
# jar built without "clean" can keep a file a build no longer makes; one built before the server
# has no server)
python -I "$SCRIPT_DIR/../scripts/lib/check-jar-client.py" "$SCRIPT_DIR/gateway/target/gateway.jar" "$SCRIPT_DIR/../client/build/web" \
    "$SCRIPT_DIR/../server/build" "$SCRIPT_DIR/../build/gamecode" || exit 1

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
    if [ "$FLAVOR" = "demo" ]; then
        # A demo build goes here: its own inputs and a "-demo" in the file name.
        echo "ERROR: no demo build in this port yet." >&2; exit 1
    fi

    echo ""
    echo "============================================================"
    echo "  Half-Life Perspective Module Packager  v$VER"
    echo "============================================================"
    echo "  Target:  Ignition $TARGET (requires $MIN_IGN+)"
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
    for JAR in $JARS; do cp "$(jar_path "$JAR")" "$STAGE/$JAR"; done

    # Target line: set the declared minimum Ignition version in the STAGED module.xml only
    sed -i.bak "s:<requiredIgnitionVersion>[^<]*</requiredIgnitionVersion>:<requiredIgnitionVersion>$MIN_IGN</requiredIgnitionVersion>:" "$STAGE/module.xml"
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
