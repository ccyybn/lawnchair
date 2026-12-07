# Recents component overlay

> For the full Android 17 / Bubble porting and rebase notes, see
> [`docs/bubble-android17.md`](../../docs/bubble-android17.md).

A tiny static Runtime Resource Overlay (RRO) that overrides
`android:string/config_recentsComponentName` so that Lawnchair is treated as the
platform recents component.

This is a development/testing helper for running Lawnchair as the recents app on
Android 17+; it is not part of the Lawnchair Gradle build.

## Why this is needed

On Android 17, permissions protected with the `recents` flag
(`MANAGE_ACTIVITY_TASKS`, `STATUS_BAR_SERVICE`,
`CONTROL_REMOTE_APP_TRANSITION_ANIMATIONS`) are only granted to the package
reported by `KnownPackages.PACKAGE_RECENTS`. The platform resolves that package
with `ensureSystemPackageName()`, which only accepts an app installed on the
system image.

If SystemUI cannot grant those permissions it will not bind its launcher proxy
(including `IBubbles`) to Lawnchair's `TouchInteractionService`, and the Bubble
action does nothing. The overlay changes the configured recents component; the
Lawnchair APK still has to be installed as a factory/system app (see below).

## Contents

- `AndroidManifest.xml` - declares the static overlay for target package `android`.
- `build.sh` - generates the overridden `config_recentsComponentName` resource
  from `LAWNCHAIR_PACKAGE`, then compiles, links, aligns and signs the overlay
  APK.
- `install.sh` - installs the Lawnchair APK and the overlay as system apps, then
  reboots and verifies the result.

## Build

Requirements:

- Android SDK build-tools `37.0.0` (or set `BUILD_TOOLS_VERSION`)
- SDK platform `android-37.0` (or set `PLATFORM`)
- the debug keystore at `~/.android/debug.keystore` (or set `KEYSTORE` and the
  `KEYSTORE_PASS` / `KEY_ALIAS` / `KEY_PASS` variables)
- `java` on `PATH`, or Android Studio's JBR at `/opt/android-studio/jbr`

The examples below target the GitHub release build (`applicationId
`app.lawnchair`):

```bash
LAWNCHAIR_PACKAGE=app.lawnchair ./build.sh
```

Without `LAWNCHAIR_PACKAGE`, the script defaults to the Play debug build
(`app.lawnchair.play.debug`).

The APK is written to `build/LawnchairRecentsOverlay.apk`.

## Install

The overlay must live on a system partition; a normal `adb install` will not
work because it targets the `android` package. Lawnchair must also be a system
app.

If Lawnchair is currently installed as a data app, uninstall it first
(`adb uninstall app.lawnchair`) or the system copy will be shadowed.

### Automatic install

```bash
LAWNCHAIR_PACKAGE=app.lawnchair ./build.sh
./install.sh /path/to/Lawnchair.apk
```

The script requires `adb root` / `adb remount` and performs the write
operations listed under Manual install.

### Manual install

Run these in order. `Lawnchair.apk` must have the applicationId used for
`LAWNCHAIR_PACKAGE` (`app.lawnchair` for the GitHub release build).

1. Install Lawnchair as a system app:

```bash
adb root
adb remount
adb shell mkdir -p /system/app/Lawnchair
adb push Lawnchair.apk /system/app/Lawnchair/Lawnchair.apk
adb shell chmod 644 /system/app/Lawnchair/Lawnchair.apk
adb shell chown root:root /system/app/Lawnchair/Lawnchair.apk
adb shell chcon u:object_r:system_file:s0 /system/app/Lawnchair /system/app/Lawnchair/Lawnchair.apk
```

2. Reboot so PackageManager scans the new system app:

```bash
adb reboot
```

3. Install the recents overlay:

```bash
adb root
adb remount
adb shell mkdir -p /system/product/overlay
adb push build/LawnchairRecentsOverlay.apk /system/product/overlay/LawnchairRecentsOverlay.apk
adb shell chmod 644 /system/product/overlay/LawnchairRecentsOverlay.apk
adb shell chown root:root /system/product/overlay/LawnchairRecentsOverlay.apk
adb shell chcon u:object_r:system_file:s0 /system/product/overlay /system/product/overlay/LawnchairRecentsOverlay.apk
```

4. Set Lawnchair as the default HOME app (see "Setting the HOME app with
   adb" below).

5. Reboot to activate the overlay:

```bash
adb reboot
```

### Setting the HOME app with adb

From a root adb shell:

```bash
adb root
adb shell cmd role add-role-holder --user 0 \
  android.app.role.HOME app.lawnchair
adb shell pm set-home-activity app.lawnchair
```

The first command updates the HOME role holder; the second sets the preferred
home activity. Replace `app.lawnchair` with the installed applicationId when
using another channel or the debug build.

Do not set a different launcher as HOME while Lawnchair is the recents
component; on Android 17 that launcher will crash.

## Verify

```bash
adb shell cmd overlay list | grep lawnchair
# [x] app.lawnchair.recentsoverlay

adb shell cmd overlay lookup android android:string/config_recentsComponentName
# app.lawnchair/com.android.quickstep.RecentsActivity

adb shell dumpsys package | grep -A2 "^  Recents:"
# Recents:
#   app.lawnchair
```

The component reflects the `LAWNCHAIR_PACKAGE` used for the build.

## Changing the Lawnchair package

Pass the applicationId to `build.sh`; no source edit is needed:

```bash
LAWNCHAIR_PACKAGE=app.lawnchair ./build.sh          # GitHub release
LAWNCHAIR_PACKAGE=app.lawnchair.play ./build.sh     # Play release
LAWNCHAIR_PACKAGE=app.lawnchair.nightly ./build.sh  # Nightly release
```

The component must be the package that contains
`com.android.quickstep.RecentsActivity`. Reinstall the rebuilt overlay and
reboot.

## Remove

```bash
adb root
adb remount
adb shell rm /system/app/Lawnchair/Lawnchair.apk
adb shell rm /system/product/overlay/LawnchairRecentsOverlay.apk
adb reboot
```
