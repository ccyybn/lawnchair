#!/usr/bin/env bash
#
# Builds LawnchairSystemUiBadgeOverlay.apk, a static RRO that hides the
# private-space key badge drawn by SystemUI's iconloaderlib.
#
# See README.md for installation instructions.
#
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR"

# Allow overriding the SDK location / build tools / platform via the environment.
ANDROID_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
BUILD_TOOLS_VERSION="${BUILD_TOOLS_VERSION:-37.0.0}"
PLATFORM="${PLATFORM:-android-37.0}"

BUILD_TOOLS="$ANDROID_HOME/build-tools/$BUILD_TOOLS_VERSION"
ANDROID_JAR="$ANDROID_HOME/platforms/$PLATFORM/android.jar"

AAPT2="$BUILD_TOOLS/aapt2"
ZIPALIGN="$BUILD_TOOLS/zipalign"
APKSIGNER="$BUILD_TOOLS/apksigner"

KEYSTORE="${KEYSTORE:-$HOME/.android/debug.keystore}"
KEYSTORE_PASS="${KEYSTORE_PASS:-android}"
KEY_ALIAS="${KEY_ALIAS:-androiddebugkey}"
KEY_PASS="${KEY_PASS:-android}"

for tool in "$AAPT2" "$ZIPALIGN" "$APKSIGNER"; do
    if [ ! -x "$tool" ]; then
        echo "Missing build tool: $tool" >&2
        echo "Install build-tools $BUILD_TOOLS_VERSION or set BUILD_TOOLS_VERSION." >&2
        exit 1
    fi
done

if [ ! -f "$ANDROID_JAR" ]; then
    echo "Missing platform jar: $ANDROID_JAR" >&2
    echo "Install platform $PLATFORM or set PLATFORM." >&2
    exit 1
fi

if [ ! -f "$KEYSTORE" ]; then
    echo "Missing keystore: $KEYSTORE" >&2
    echo "Set KEYSTORE to a keystore containing the debug key." >&2
    exit 1
fi

# apksigner needs java on PATH. Fall back to Android Studio's bundled JBR.
if ! command -v java >/dev/null 2>&1; then
    for candidate in "${JAVA_HOME:-}" "/opt/android-studio/jbr" "$HOME/android-studio/jbr"; do
        if [ -n "$candidate" ] && [ -x "$candidate/bin/java" ]; then
            export JAVA_HOME="$candidate"
            export PATH="$JAVA_HOME/bin:$PATH"
            break
        fi
    done
    if ! command -v java >/dev/null 2>&1; then
        echo "java was not found. Set JAVA_HOME to a JDK." >&2
        exit 1
    fi
fi

OUT_DIR="$SCRIPT_DIR/build"
rm -rf "$OUT_DIR"
mkdir -p "$OUT_DIR"

"$AAPT2" compile --dir "$SCRIPT_DIR/res" -o "$OUT_DIR/res.zip"
"$AAPT2" link \
    -o "$OUT_DIR/overlay-unsigned.apk" \
    -I "$ANDROID_JAR" \
    --manifest "$SCRIPT_DIR/AndroidManifest.xml" \
    "$OUT_DIR/res.zip"
"$ZIPALIGN" -f 4 \
    "$OUT_DIR/overlay-unsigned.apk" \
    "$OUT_DIR/overlay-aligned.apk"
"$APKSIGNER" sign \
    --ks "$KEYSTORE" \
    --ks-pass "pass:$KEYSTORE_PASS" \
    --key-pass "pass:$KEY_PASS" \
    --ks-key-alias "$KEY_ALIAS" \
    --out "$OUT_DIR/LawnchairSystemUiBadgeOverlay.apk" \
    "$OUT_DIR/overlay-aligned.apk"

"$APKSIGNER" verify --verbose "$OUT_DIR/LawnchairSystemUiBadgeOverlay.apk" >/dev/null

echo "Built: $OUT_DIR/LawnchairSystemUiBadgeOverlay.apk"
