# SystemUI private-space badge overlay

A tiny static Runtime Resource Overlay (RRO) that hides the private-space key
badge drawn by SystemUI on bubble icons and other app icons.

## Why this is a separate overlay

The bubble badge is not produced by the framework-res user badge drawables.
SystemUI includes `iconloaderlib`, which badges private-profile apps through
`BadgeType.PRIVATE`:

- `com.android.systemui:drawable/ic_private_profile_app_badge`
- `com.android.systemui:color/badge_tint_private`

The recents overlay in `../recents-overlay` targets the `android` package, so it
cannot affect these resources. This overlay targets `com.android.systemui`
instead.

`UserBadgeDrawable` draws a white circle behind the glyph and uses the wrapped
drawable's alpha for that circle, so the drawable is replaced with a fully
transparent `<color>` resource. That hides both the key and the circle.

This overlay only affects the iconloaderlib badge inside SystemUI (bubbles and
other SystemUI surfaces). The framework-res private-profile badge drawables and
the status bar private-space icon are separate resources and are not changed.

## Build

```bash
./build.sh
```

The APK is written to `build/LawnchairSystemUiBadgeOverlay.apk`. It uses the
same SDK/build-tools/keystore environment variables as
`../recents-overlay/build.sh`.

## Install

The overlay must live on a system partition. Build and install it with the
standalone script:

```bash
./build.sh
./install.sh
```

`install.sh` requires `adb root` / `adb remount`, prints every `adb` command it
executes, and reboots to activate the overlay. Pass `--no-reboot` to skip the
reboot.

Or install it manually:

```bash
adb root
adb remount
adb push build/LawnchairSystemUiBadgeOverlay.apk /system/product/overlay/LawnchairSystemUiBadgeOverlay.apk
adb shell chmod 644 /system/product/overlay/LawnchairSystemUiBadgeOverlay.apk
adb shell chown root:root /system/product/overlay/LawnchairSystemUiBadgeOverlay.apk
adb shell chcon u:object_r:system_file:s0 /system/product/overlay /system/product/overlay/LawnchairSystemUiBadgeOverlay.apk
adb reboot
```

Verify after the reboot:

```bash
adb shell cmd overlay list | grep systemuibadge
# [x] app.lawnchair.systemuibadgeoverlay

adb shell cmd overlay lookup --verbose com.android.systemui \
  com.android.systemui:drawable/ic_private_profile_app_badge
# Best matching is from ... app.lawnchair.systemuibadgeoverlay
```

## Remove

```bash
adb root
adb remount
adb shell rm /system/product/overlay/LawnchairSystemUiBadgeOverlay.apk
adb reboot
```
