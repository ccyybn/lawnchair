# Android 17 Bubble / system-app porting notes

This document is written for a future maintainer (human or AI) who has no
access to the original development conversation. It explains why the
`[bubble]` commits exist, which parts are Android 17 compatibility shims, which
parts are the Bubble/system-app experiment, and how to drop or rebase each
layer.

The device used during development was a OnePlus 7 Pro running LineageOS 24.0
(Android 17, SDK 37). The build still compiles against the Android 16 framework
stubs in `prebuilts/libs/framework-16.jar`, so several runtime shims are
required even though the source looks like it targets Android 16.

---

## 1. Why Lawnchair has to be the recents component for Bubbles

On Android 17, SystemUI binds its launcher proxy and the `IBubbles` interface
only to the `TouchInteractionService` of the package configured as the recents
component:

- `android:string/config_recentsComponentName`
- `com.android.server.pm.KnownPackages.PACKAGE_RECENTS`
- `ActivityTaskManagerService` / `RecentTasks` resolve the recents package.

The recents-flagged permissions (`MANAGE_ACTIVITY_TASKS`, `STATUS_BAR_SERVICE`,
`CONTROL_REMOTE_APP_TRANSITION_ANIMATIONS`) are only granted to that package.
`PackageManagerService.ensureSystemPackageName()` requires the package to be
installed on the system image (factory/system app), so a normal data-only
install cannot simply request the Bubble role.

If SystemUI does not bind the launcher proxy to Lawnchair, `IBubbles` is never
delivered; `SystemUiProxy.showAppBubble()` becomes a no-op and the Bubble
shortcut does nothing.

Device-side setup (system app + static RRO) is documented in:

- [`tools/recents-overlay/README.md`](../tools/recents-overlay/README.md)

Summary:

1. Install Lawnchair as `/system/app/Lawnchair/Lawnchair.apk`.
2. Install the static overlay at
   `/system/product/overlay/LawnchairRecentsOverlay.apk`.
3. Reboot.
4. Verify with:
   ```bash
   adb shell cmd overlay list | grep lawnchair
   adb shell cmd overlay lookup android android:string/config_recentsComponentName
   adb shell dumpsys package | grep -A2 "^  Recents:"
   ```

The overlay only changes the configured component name. The APK must still be a
system app for `ensureSystemPackageName()` and the recents permissions.

---

## 2. Commit layers and tags

The work is intentionally split into three commits. Tags are local; push them
explicitly if they should be shared.

| Layer | Commit | Tag | Purpose |
|---|---|---|---|
| A | `c805ca41a4` | `android17-compat` | Android 17 framework/AIDL compatibility. Can be dropped once upstream Lawnchair supports Android 17. |
| B | `a5d3a447d9` | `non-system-app-base` | Independent fixes worth keeping even after returning to a normal app install. |
| C | `bc32cbbbd2` | (none; HEAD before the docs commit) | Bubble/system-app experiment: binder routing, Bubble flags, recents overlay source. Drop this to return to a non-system-app build. |

### Layer A: Android 17 compatibility

Files:

- `quickstep/src/com/android/launcher3/uioverrides/QuickstepLauncher.java`
- `quickstep/src/com/android/launcher3/desktop/DesktopAppLaunchTransitionManager.kt`
- `quickstep/src/com/android/launcher3/taskbar/LauncherTaskbarUIController.java`
- `quickstep/src/com/android/launcher3/taskbar/TaskbarRecentAppsController.kt`
- `quickstep/src/com/android/quickstep/AbsSwipeUpHandler.java`
- `quickstep/src/com/android/quickstep/HomeVisibilityState.kt`
- `quickstep/src/com/android/quickstep/RecentTasksList.java`
- `quickstep/src/com/android/quickstep/SystemUiProxy.kt` (all hunks except
  `showAppBubble`; `showAppBubble` belongs to Layer C)
- `quickstep/src/com/android/quickstep/TaskAnimationManager.java`
- `quickstep/src/com/android/quickstep/fallback/window/RecentsWindowManager.kt`
- `systemUI/shared/src/com/android/systemui/shared/navigationbar/KeyButtonRipple.java`
- `systemUI/shared/src/com/android/systemui/shared/recents/model/ThumbnailData.kt`
- `systemUI/shared/src/com/android/systemui/shared/system/ActivityManagerWrapper.java`
- `systemUI/shared/src/com/android/systemui/shared/system/InputConsumerController.java`
- `wmshell/shared/src/com/android/wm/shell/shared/pip/PipFlags.kt`

What it fixes:

- **Removed desktop flags.** Android 17 removed many
  `android.window.DesktopExperienceFlags` / `DesktopModeFlags` constants. The
  build still compiles against `framework-16.jar`, so direct field references
  compile but throw `NoSuchFieldError` at runtime. Reachable references were
  removed or replaced:
  - `ENABLE_DESKTOP_WINDOWING_PIP` in `PipFlags` and `AbsSwipeUpHandler`
  - `ENABLE_REJECT_HOME_TRANSITION` in `TaskAnimationManager`
  - `ENABLE_DESKTOP_APP_LAUNCH_BUGFIX` and
    `ENABLE_DESKTOP_APP_LAUNCH_TRANSITIONS_BUGFIX` in
    `DesktopAppLaunchTransitionManager`
  - `ENABLE_MULTIPLE_DESKTOPS_BACKEND` in `RecentTasksList`
  - `ENABLE_TASKBAR_RECENT_TASKS_THROTTLE_BUGFIX` in
    `TaskbarRecentAppsController`
  - `ENABLE_DESKTOP_WINDOWING_TASKBAR_RUNNING_APPS` in `SystemUiProxy`
- **Recents animation AIDL.** Android 17 changed
  `IRecentsAnimationRunner.onAnimationStart`:
  `minimizedHomeBounds` was removed and `TransitionInfo` moved to the end. On
  the test device the transaction code is `FIRST_CALL_TRANSACTION + 2` (3).
  The bundled WMShell AIDL is still the Android 16 one, so
  `RecentsAnimationListenerStub.onTransact` parses the new layout manually.
  Without this, the recents animation is never acknowledged and the home
  gesture times out.
- **Home visibility AIDL.** Android 17 added two booleans to
  `IHomeTransitionListener.onHomeVisibilityChanged`:
  `keyguardGoingAwayOrWaking` and `behindDesktop`. `HomeVisibilityState`
  parses them manually, stores `isHomeBehindDesktop`, and exposes the stock
  3-argument listener interface. Its two implementers
  (`RecentsWindowManager`, `LauncherTaskbarUIController`) were updated in the
  same commit.
- **Input consumer AIDL.** `IWindowManager.createInputConsumer` changed from a
  4-argument out-parameter call to a 3-argument call returning an
  `InputChannel`. `InputConsumerController` uses reflection so both variants
  work while compiling against the Android 16 stubs.
- **Task snapshots.** Android 17 moved snapshot access from
  `IActivityTaskManager` to `android.window.TaskSnapshotManager`, and
  `TaskSnapshot.getHardwareBuffer()` is deprecated and returns `null`.
  `ActivityManagerWrapper` calls `TaskSnapshotManager` via reflection;
  `ThumbnailData` calls `TaskSnapshot.wrapToBitmap()` via reflection. Without
  these, Recents cards render black.
- **Key ripple.** `KeyButtonRipple` referenced
  `android.companion.virtualdevice.flags.Flags`, which is not present in the
  test device's `framework.jar` (even though the LineageOS 24.0 source still
  references it). The code uses `VERSION.SDK_INT_FULL >= 3600001` only.
- **Resumed state.** Stock Android 17 removed the desktop-mode early return
  from `QuickstepLauncher.setResumed()`. Keeping the Android 16 early return
  left `hasBeenResumed()` false after returning from a Bubble; `Launcher`
  deferred every `startActivitySafely()` call until the next `EVENT_RESUMED`,
  which never arrived. The method now calls `super.setResumed()`.

### Layer B: independent fixes

Files:

- `quickstep/src/com/android/quickstep/views/TaskView.kt`
- `src/com/android/launcher3/util/SettingsCache.java`
- `quickstep/src/com/android/launcher3/taskbar/TaskbarManagerImpl.java`
- `quickstep/src/com/android/launcher3/taskbar/TaskbarActivityContext.java`
- `quickstep/src/com/android/launcher3/taskbar/TaskbarStashController.java`
- `quickstep/src/com/android/launcher3/taskbar/StashedHandleViewController.java`
- `quickstep/src/com/android/launcher3/taskbar/TaskbarBackgroundRenderer.kt`
- `quickstep/src/com/android/launcher3/QuickstepTransitionManager.java`
- `quickstep/src/com/android/launcher3/taskbar/TaskbarEduTooltip.kt`

What it fixes:

- **Transparent task card.** `TaskView.cancelJobs()` used to clear every
  `TaskContainer` state when the view detached from the window
  (`enableCoroutineThreadingImprovements()` path). The running task view can be
  temporarily detached and re-attached while moving into/out of the live tile;
  clearing the state produced `TaskThumbnailUiState.Uninitialized`, which makes
  the thumbnail view transparent until the ViewModel emits again. The clear was
  removed. Actual recycling still clears the view in
  `TaskView.onRecycle()` / `TaskContainer.destroy()`.
- **LineageOS navigation hint.** The system setting
  `content://lineagesettings/system/navigation_bar_hint` controls the taskbar
  stashed handle. `SettingsCache` did not understand the Lineage provider; it
  now reads it with `ContentResolver.call(..., "GET_system", key, null)` and
  falls back to the default on non-Lineage devices. The setting is registered in
  `TaskbarManagerImpl` and applied in:
  - `TaskbarActivityContext.getDefaultTaskbarWindowSize()`
  - `TaskbarStashController` (`mStashedHeight`)
  - `StashedHandleViewController` (stashed handle height)
  - `TaskbarBackgroundRenderer` (stashed handle height)
- **WRITE_SECURE_SETTINGS guard.** `QuickstepTransitionManager` and
  `TaskbarEduTooltip` write
  `Settings.Secure.LAUNCHER_TASKBAR_EDUCATION_SHOWING`. An updated system app /
  data app may not hold `WRITE_SECURE_SETTINGS`; the write now checks
  `checkSelfPermission()` first. `adb shell pm grant <pkg>
  android.permission.WRITE_SECURE_SETTINGS` restores the stock bookkeeping but
  is not required.

### Layer C: Bubble / system-app experiment

Files:

- `quickstep/src/com/android/quickstep/TouchInteractionService.java`
- `quickstep/src/com/android/quickstep/SystemUiProxy.kt` (`showAppBubble` hunk
  only; the other `SystemUiProxy` hunks are Layer A)
- `wmshell/shared/src/com/android/wm/shell/shared/bubbles/BubbleAnythingFlagHelper.java`
- `tools/recents-overlay/` source, README and build script
- `.gitignore` entries for `lawnWithQuickstepGithub/` and
  `tools/recents-overlay/build/`

What it does:

- `TouchInteractionService` passes the actual `bubbles` binder to
  `SystemUiProxy.setProxy(...)`. It previously passed `null` (with a TODO
  comment), so `IBubbles` was dropped even when SystemUI delivered it.
- `SystemUiProxy.showAppBubble()` adds
  `FLAG_ACTIVITY_NEW_DOCUMENT | FLAG_ACTIVITY_MULTIPLE_TASK` to the intent.
  This matches `BubbleTaskViewHelper`'s `documentLaunchMode=always` behavior.
  Without it, a `singleTask` app with an existing task (notably Play Store)
  reuses that task and the Bubble fails to launch.
- `BubbleAnythingFlagHelper.enableCreateAnyBubble()` returns true on SDK 37.
  Standalone builds do not receive the platform's aconfig values, so the
  framework flag read alone may be false even though Android 17 ships the
  feature.
- `tools/recents-overlay/` contains the static RRO source used to make
  Lawnchair the configured recents component. It is a development helper, not
  part of the Gradle build.

---

## 3. Rebase / drop playbook

Tags are at:

```text
c805ca41a4  android17-compat
a5d3a447d9  non-system-app-base
bc32cbbbd2  [bubble] feat(system-app): bubble routing and recents overlay
```

### Return to a normal (non-system-app) Lawnchair

```bash
git reset --hard non-system-app-base
```

This removes Layer C only. Device side:

- remove `/system/app/Lawnchair/Lawnchair.apk`
- remove `/system/product/overlay/LawnchairRecentsOverlay.apk`
- reboot

See the overlay README for exact commands.

### Upstream supports Android 17, but not Bubbles

Drop Layer A and replay Layers B + C:

```bash
git rebase --onto upstream/main android17-compat 16-dev-tweak
```

Before dropping Layer A, verify that upstream covers:

- `IRecentsAnimationRunner.onAnimationStart` new layout
- `IHomeTransitionListener` 3-boolean payload
- `TaskSnapshotManager` / `TaskSnapshot.wrapToBitmap()`
- removed `DesktopExperienceFlags` constants
- `InputConsumerController` 3-argument `createInputConsumer`
- `KeyButtonRipple` virtual-device flag usage
- `QuickstepLauncher.setResumed()`

If upstream has an equivalent fix, prefer upstream and drop the local shim.

### Upstream supports Android 17 Bubbles for normal apps

Drop Layer C:

```bash
git reset --hard non-system-app-base
```

Then rebase `non-system-app-base` onto upstream, or cherry-pick Layer B:

```bash
git rebase --onto upstream/main be34c096cd non-system-app-base
```

At that point the system app + overlay should no longer be needed.

### Conflict hotspots

Expect conflicts in:

- `quickstep/src/com/android/quickstep/SystemUiProxy.kt`
- `quickstep/src/com/android/quickstep/HomeVisibilityState.kt`
- `quickstep/src/com/android/quickstep/TaskAnimationManager.java`
- `quickstep/src/com/android/quickstep/AbsSwipeUpHandler.java`
- `quickstep/src/com/android/launcher3/uioverrides/QuickstepLauncher.java`
- `quickstep/src/com/android/launcher3/taskbar/TaskbarActivityContext.java`
- `quickstep/src/com/android/launcher3/taskbar/TaskbarStashController.java`
- `src/com/android/launcher3/util/SettingsCache.java`

When upstream already handles Android 17, do not keep duplicate manual AIDL
parsers or reflection shims. Keep only the Layer B behavior fixes and, if
still needed, the Layer C Bubble routing.

`SystemUiProxy.kt` is split across layers: the `showAppBubble` hunk is Layer C,
everything else in that file is Layer A. If resolving a conflict, preserve that
split when deciding what to drop.

---

## 4. Android 17 pitfalls seen on this device

- The build uses `prebuilts/libs/framework-16.jar`, not the device's
  `framework.jar`. Hidden APIs that were removed or changed in Android 17 can
  still compile and then fail at runtime with `NoSuchFieldError`,
  `NoSuchMethodError`, or `BadParcelableException`.
- `android.window.DesktopExperienceFlags` and `DesktopModeFlags` are enums in
  Android 17. Many constants from Android 16 were removed. A compile-time
  reference is not proof that the field exists on the device.
- `IRecentsAnimationRunner.onAnimationStart` transaction code on this device is
  `FIRST_CALL_TRANSACTION + 2` (3), not the Android 16 code.
- `IHomeTransitionListener.onHomeVisibilityChanged` carries three booleans on
  Android 17. Parsing only one leaves `BadParcelableException: unread size`.
- `TaskSnapshot.getHardwareBuffer()` logs a deprecation error and returns
  `null`. Use `wrapToBitmap()`.
- `android.companion.virtualdevice.flags.Flags` is absent from this device's
  `framework.jar` even though the LineageOS 24.0 source tree still references
  it. Verify classes on the actual device before copying stock source.
- `WRITE_SECURE_SETTINGS` is a development permission. An updated system app
  may not hold it even though the factory copy does. Guard writes.
- LineageOS stores `navigation_bar_hint` in
  `content://lineagesettings/system`, not `Settings.System`. A normal
  `SettingsCache.getValue()` returns the wrong result unless the provider is
  handled explicitly.

---

## 5. Verification checklist

After a rebase or when revisiting this work:

```bash
# Recents role / overlay
adb shell cmd overlay list | grep lawnchair
adb shell cmd overlay lookup android android:string/config_recentsComponentName
adb shell dumpsys package | grep -A2 "^  Recents:"

# No launcher crashes
adb logcat -b crash -d

# Navigation hint (LineageOS)
adb shell content call --uri content://lineagesettings/system \
  --method GET_system --arg navigation_bar_hint
# value=1 -> taskbar stashed handle visible
# value=0 -> Taskbar window height should become 0
```

Manual checks:

1. Long-press an app icon and create a Bubble.
2. Open and close the Bubble.
3. Reopen the app, enter Recents; the task card must show a real thumbnail
   (not black, not transparent).
4. From the app, swipe up to Home; Home must respond and app icons must launch
   apps.
5. Play Store Bubble: with an existing Play Store task, the Bubble must launch
   instead of reusing the task.
6. Toggle Settings > Gesture Navigation > Navigation hint off/on; the taskbar
   stashed handle must disappear/appear without a reboot.
7. `logcat -b crash` must stay empty during all of the above.

---

## 6. How to inspect this work without context

```bash
git log --oneline --decorate -6
git show --stat c805ca41a4
git show --stat a5d3a447d9
git show --stat bc32cbbbd2
git diff be34c096cd..HEAD
git grep -n 'LC-Note'
```

Use the tags rather than raw hashes when possible. If the branch was rebased,
the hashes change but the tags should move with the corresponding commits (or
be recreated deliberately).
