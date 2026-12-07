#!/usr/bin/env bash
#
# Installs Lawnchair as a system app and enables the recents overlay.
#
# Usage:
#   ./install.sh [--overlay-only] [--skip-home-check] [--no-reboot] /path/to/Lawnchair.apk
#
# The APK must be a withQuickstep build whose applicationId matches the one
# used to build the overlay (see build.sh / LAWNCHAIR_PACKAGE).
#
# The full install is system-only and performs two reboots:
#   1. push Lawnchair to /system/app
#   2. reboot so PackageManager scans the new system app
#   3. push the recents overlay
#   4. set Lawnchair as the default HOME app
#   5. reboot to activate the overlay
#
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
OVERLAY_APK="$SCRIPT_DIR/build/LawnchairRecentsOverlay.apk"

LAWNCHAIR_APK=""
OVERLAY_ONLY=0
DO_REBOOT=1
SKIP_HOME_CHECK=0
HOME_CHECK_INTERVAL_SECONDS="${HOME_CHECK_INTERVAL_SECONDS:-3}"
HOME_CHECK_TIMEOUT_SECONDS="${HOME_CHECK_TIMEOUT_SECONDS:-600}"

usage() {
    cat >&2 <<EOF
Usage: $0 [--overlay-only] [--skip-home-check] [--no-reboot] [Lawnchair.apk]

  Lawnchair.apk       withQuickstep Lawnchair APK to install as a system app
  --overlay-only      only install the recents overlay
  --skip-home-check   do not wait for Lawnchair to become the HOME app
  --no-reboot         only with --overlay-only: skip the final reboot
  -h, --help          show this help

The full install is system-only:
  1. push Lawnchair to /system/app
  2. reboot so PackageManager scans it
  3. push the recents overlay
  4. set Lawnchair as the default HOME app
  5. reboot to activate the overlay

If Lawnchair is installed as a data app (/data/app), uninstall it first.

Build the overlay first (the package must match the Lawnchair APK):
  LAWNCHAIR_PACKAGE=app.lawnchair ./build.sh
EOF
}

while [ $# -gt 0 ]; do
    case "$1" in
        --overlay-only)
            OVERLAY_ONLY=1
            shift
            ;;
        --skip-home-check|--no-set-home)
            SKIP_HOME_CHECK=1
            shift
            ;;
        --no-reboot)
            DO_REBOOT=0
            shift
            ;;
        -h|--help)
            usage
            exit 0
            ;;
        -*)
            echo "Unknown option: $1" >&2
            usage
            exit 2
            ;;
        *)
            if [ -n "$LAWNCHAIR_APK" ]; then
                echo "Only one Lawnchair APK may be specified." >&2
                usage
                exit 2
            fi
            LAWNCHAIR_APK="$1"
            shift
            ;;
    esac
done

if [ ! -f "$OVERLAY_APK" ]; then
    echo "Missing overlay APK: $OVERLAY_APK" >&2
    echo "Build it first: LAWNCHAIR_PACKAGE=<applicationId> ./build.sh" >&2
    exit 1
fi

if [ "$OVERLAY_ONLY" -eq 0 ]; then
    if [ -z "$LAWNCHAIR_APK" ]; then
        usage
        exit 2
    fi
    if [ ! -f "$LAWNCHAIR_APK" ]; then
        echo "Missing Lawnchair APK: $LAWNCHAIR_APK" >&2
        exit 1
    fi
fi

find_aapt2() {
    if [ -n "${AAPT2:-}" ] && [ -x "$AAPT2" ]; then
        echo "$AAPT2"
        return 0
    fi
    local sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
    local candidate
    for candidate in "$sdk"/build-tools/*/aapt2; do
        if [ -x "$candidate" ]; then
            echo "$candidate"
            return 0
        fi
    done
    return 1
}

AAPT2_BIN="$(find_aapt2 || true)"
OVERLAY_COMPONENT=""
if [ -n "$AAPT2_BIN" ]; then
    OVERLAY_COMPONENT="$("$AAPT2_BIN" dump resources "$OVERLAY_APK" 2>/dev/null \
        | grep -A2 'config_recentsComponentName' \
        | grep -o '"[^"]*"' \
        | head -n1 \
        | tr -d '"')"
fi

if [ "$OVERLAY_ONLY" -eq 0 ] && [ -n "$AAPT2_BIN" ]; then
    LAWNCHAIR_PACKAGE="$("$AAPT2_BIN" dump badging "$LAWNCHAIR_APK" 2>/dev/null \
        | sed -n "s/^package: name='\([^']*\)'.*/\1/p" \
        | head -n1)"
    OVERLAY_PACKAGE="${OVERLAY_COMPONENT%%/*}"

    if [ -z "$LAWNCHAIR_PACKAGE" ] || [ -z "$OVERLAY_PACKAGE" ]; then
        echo "Warning: could not read package names; skipping the match check." >&2
    elif [ "$LAWNCHAIR_PACKAGE" != "$OVERLAY_PACKAGE" ]; then
        echo "ERROR: overlay targets '$OVERLAY_PACKAGE' but the Lawnchair APK is '$LAWNCHAIR_PACKAGE'." >&2
        echo "Rebuild the overlay for this APK:" >&2
        echo "  LAWNCHAIR_PACKAGE=$LAWNCHAIR_PACKAGE ./build.sh" >&2
        exit 1
    fi
fi

TARGET_PACKAGE=""
if [ -n "$OVERLAY_COMPONENT" ]; then
    TARGET_PACKAGE="${OVERLAY_COMPONENT%%/*}"
elif [ "$OVERLAY_ONLY" -eq 0 ] && [ -n "${LAWNCHAIR_PACKAGE:-}" ]; then
    TARGET_PACKAGE="$LAWNCHAIR_PACKAGE"
fi

if [ -n "$OVERLAY_COMPONENT" ]; then
    echo "Overlay recents component: $OVERLAY_COMPONENT"
fi
if [ "$OVERLAY_ONLY" -eq 0 ]; then
    echo "Installing Lawnchair: $LAWNCHAIR_APK"
fi

if ! command -v adb >/dev/null 2>&1; then
    echo "adb was not found on PATH." >&2
    exit 1
fi

# Print every device command before running it.
adb() {
    printf '+ adb' >&2
    printf ' %q' "$@" >&2
    printf '\n' >&2
    command adb "$@"
}

if ! adb get-state >/dev/null; then
    echo "No adb device connected." >&2
    exit 1
fi

# The system-only flow cannot work if a /data/app copy shadows /system/app.
if [ -n "$TARGET_PACKAGE" ]; then
    INSTALLED_PATHS="$(adb shell pm path "$TARGET_PACKAGE" || true)"
    if printf '%s\n' "$INSTALLED_PATHS" | grep -q '^package:/data/app/'; then
        echo "ERROR: $TARGET_PACKAGE is installed as a data app:" >&2
        printf '%s\n' "$INSTALLED_PATHS" >&2
        echo "This script performs a system-only install. Uninstall the data app first:" >&2
        echo "  adb uninstall $TARGET_PACKAGE" >&2
        echo "  # or: Settings > Apps > Lawnchair > Uninstall updates" >&2
        exit 1
    fi
else
    echo "Warning: could not determine the Lawnchair package; skipping the data-app check." >&2
fi

if [ "$DO_REBOOT" -eq 0 ] && [ "$OVERLAY_ONLY" -eq 0 ]; then
    echo "ERROR: a full install needs reboots to scan the system app and activate the overlay." >&2
    echo "Run without --no-reboot." >&2
    exit 2
fi

ensure_root_and_remount() {
    adb root >/dev/null || true
    adb wait-for-device

    if [ "$(adb shell id -u | tr -d '\r')" != "0" ]; then
        echo "adb root is not available; a rooted/userdebug build is required." >&2
        return 1
    fi
    if ! adb remount >/dev/null; then
        echo "adb remount failed; make sure the system partition is remountable." >&2
        return 1
    fi
}

install_system_apk() {
    local src="$1"
    local dst_dir="$2"
    local dst_name="$3"

    adb shell mkdir -p "$dst_dir"
    adb push "$src" "$dst_dir/$dst_name" >/dev/null
    adb shell chmod 644 "$dst_dir/$dst_name"
    adb shell chown root:root "$dst_dir/$dst_name"
    adb shell chcon u:object_r:system_file:s0 "$dst_dir" "$dst_dir/$dst_name"
}

get_home_role_holder() {
    adb shell cmd role get-role-holders android.app.role.HOME \
        | tr -d '\r' | head -n1
}

wait_for_home() {
    local target="$1"
    local current waited=0

    current="$(get_home_role_holder)"
    if [ "$current" = "$target" ]; then
        echo "HOME app is already: $target"
        return 0
    fi

    cat >&2 <<EOF

Please set the Lawnchair app as the default HOME app:
  Settings > Apps > Default apps > Home app > $target
(Unlock the device first if needed.)

Current HOME app: ${current:-unknown}
Waiting for $target to become the HOME app. The script will reboot after it does.
EOF

    while [ "$waited" -lt "$HOME_CHECK_TIMEOUT_SECONDS" ]; do
        sleep "$HOME_CHECK_INTERVAL_SECONDS"
        waited=$((waited + HOME_CHECK_INTERVAL_SECONDS))
        current="$(get_home_role_holder)"
        if [ "$current" = "$target" ]; then
            echo "HOME app is now: $target"
            return 0
        fi
        if [ $((waited % 15)) -eq 0 ]; then
            echo "Still waiting for $target (current: ${current:-unknown}, $((HOME_CHECK_TIMEOUT_SECONDS - waited))s left)..." >&2
        fi
    done

    echo "ERROR: timed out waiting for $target to become the HOME app." >&2
    echo "Set it manually and re-run, or pass --skip-home-check if you accept the crash risk." >&2
    return 1
}

wait_for_boot() {
    local tries=0
    printf "Waiting for boot"
    while [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" != "1" ]; do
        tries=$((tries + 1))
        if [ "$tries" -gt 180 ]; then
            echo "" >&2
            echo "Timed out waiting for boot; check the device manually." >&2
            return 1
        fi
        printf "."
        sleep 2
    done
    echo ""
}

if [ "$OVERLAY_ONLY" -eq 0 ]; then
    ensure_root_and_remount || exit 1

    echo "Installing Lawnchair system app: $LAWNCHAIR_APK"
    install_system_apk "$LAWNCHAIR_APK" /system/app/Lawnchair Lawnchair.apk

    echo "Rebooting so PackageManager scans the new system app..."
    adb reboot
    adb wait-for-device
    wait_for_boot || exit 1

    if [ -n "$TARGET_PACKAGE" ] \
            && [ -z "$(adb shell pm path "$TARGET_PACKAGE" || true)" ]; then
        echo "ERROR: $TARGET_PACKAGE was not found after the system app scan." >&2
        exit 1
    fi

    ensure_root_and_remount || exit 1
else
    ensure_root_and_remount || exit 1
fi

echo "Installing recents overlay: $OVERLAY_APK"
install_system_apk "$OVERLAY_APK" /system/product/overlay LawnchairRecentsOverlay.apk

if [ -n "$TARGET_PACKAGE" ]; then
    if [ "$SKIP_HOME_CHECK" -eq 1 ]; then
        echo "WARNING: skipping the HOME app check." >&2
        echo "If $TARGET_PACKAGE is not the current HOME app, the current launcher may crash after reboot." >&2
    else
        wait_for_home "$TARGET_PACKAGE" || exit 1
    fi
else
    echo "Warning: could not determine the recents package; skipping the HOME check." >&2
fi

if [ "$DO_REBOOT" -eq 0 ]; then
    echo "Installed. Reboot to activate the static overlay, then verify with:"
    echo "  adb shell cmd overlay lookup android android:string/config_recentsComponentName"
    echo "  adb shell dumpsys package | grep -A2 '^  Recents:'"
    echo "  adb shell cmd role get-role-holders android.app.role.HOME"
    echo "  adb shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME"
    exit 0
fi

echo "Rebooting to activate the overlay..."
adb reboot
adb wait-for-device
wait_for_boot || exit 1

echo "Recents component:"
adb shell cmd overlay lookup android android:string/config_recentsComponentName || true
echo "Recents package:"
adb shell dumpsys package | grep -A2 '^  Recents:' || true
echo "HOME role holder:"
get_home_role_holder || true
echo "Home component:"
adb shell cmd package resolve-activity --brief \
    -a android.intent.action.MAIN -c android.intent.category.HOME | tail -n1 || true

if [ -n "$TARGET_PACKAGE" ] && [ "$SKIP_HOME_CHECK" -eq 0 ]; then
    CURRENT_HOME="$(get_home_role_holder)"
    if [ "$CURRENT_HOME" != "$TARGET_PACKAGE" ]; then
        echo "WARNING: HOME role holder is ${CURRENT_HOME:-unknown}, expected $TARGET_PACKAGE." >&2
    fi
fi
