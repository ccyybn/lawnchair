#!/usr/bin/env bash
#
# Installs LawnchairSystemUiBadgeOverlay.apk as a static RRO targeting
# SystemUI. The overlay APK must be built first:
#
#   ./build.sh
#
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
OVERLAY_APK="$SCRIPT_DIR/build/LawnchairSystemUiBadgeOverlay.apk"
DO_REBOOT=1

usage() {
    cat >&2 <<EOF
Usage: $0 [--no-reboot]

  --no-reboot   push the overlay but do not reboot
  -h, --help    show this help

Build the overlay first:
  ./build.sh
EOF
}

while [ $# -gt 0 ]; do
    case "$1" in
        --no-reboot)
            DO_REBOOT=0
            shift
            ;;
        -h|--help)
            usage
            exit 0
            ;;
        *)
            echo "Unknown option: $1" >&2
            usage
            exit 2
            ;;
    esac
done

if [ ! -f "$OVERLAY_APK" ]; then
    echo "Missing overlay APK: $OVERLAY_APK" >&2
    echo "Build it first: ./build.sh" >&2
    exit 1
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

ensure_root_and_remount || exit 1

echo "Installing SystemUI badge overlay: $OVERLAY_APK"
install_system_apk "$OVERLAY_APK" /system/product/overlay \
    LawnchairSystemUiBadgeOverlay.apk

if [ "$DO_REBOOT" -eq 0 ]; then
    echo "Installed. Reboot to activate the static overlay, then verify with:"
    echo "  adb shell cmd overlay list | grep systemuibadge"
    echo "  adb shell cmd overlay dump app.lawnchair.systemuibadgeoverlay"
    exit 0
fi

echo "Rebooting to activate the overlay..."
adb reboot
adb wait-for-device
wait_for_boot || exit 1

echo "Overlay state:"
adb shell cmd overlay list | grep systemuibadge || true
echo "Overlay mapping:"
adb shell cmd overlay dump app.lawnchair.systemuibadgeoverlay \
    | grep -A4 'Mapping:' || true
