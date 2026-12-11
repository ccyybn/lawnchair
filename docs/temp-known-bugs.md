# Lawnchair Android 17 临时调试笔记（当前状态）

> 临时文件，所有问题确认修好后删除。最后更新：2026-12-11 18:05。
> 设备：OnePlus PLZ110，Android 17（SDK 37，userdebug）。
> 安装方式：`tools/recents-overlay/install.sh` 以 **system app + recents overlay** 安装，
> `app.lawnchair` 接管 recents/手势/bubble；普通 data-app 安装不会走这些路径。
> 手机端调查默认只读（`logcat -d` / `dumpsys` / 截图）；安装由用户执行。

## TL;DR

- 当前构建 **18:12**（待安装）；手机运行 18:01。18:12 仅去掉了吵闹的 pause 调用栈。
- **Bug 1**：已修复（空 bitmap → BackgroundOnly），真机日志已确认。
- **Bug 2**：点击兜底 + home-task 治本保护均真机确认；not-resumed 来源未根治，
  18:01/18:12 加诊断（18:12 去掉调用栈），暂不自动 resume。
- **Bug 3**：提前结束兜底已验证（不卡死，但曾闪回桌面）；治本 guard 已加，
  待“点图标后 0.3s 内上划”竞态验证。
- **Bug 4**：AOSP taskIds bug 已定位；remap 兼容有效但会闪，已按用户要求移除；
  当前 BackgroundOnly，接受。
- 下一步：装 18:01 → Bug 2 诊断 / Bug 3 guard / Bug 1 压测 / 正常回归。

---

## 0. 构建与设备状态

- 分支：`16-dev-tweak`。
- **最新构建：2026-12-11 18:12（待安装）**
  - APK：`build/outputs/apk/lawnWithQuickstepGithub/release/Lawnchair.16.Dev.(6ae50b7).github.release.apk`
  - 18,030,640 bytes；SHA-256
    `39a85e35c07e6e035ad076d83a7288f23666f507a415e8e6a869ba3ff514ce13`
  - V2，Android Debug 证书（与已安装系统包一致）。
  - 构建：`JAVA_HOME=/opt/android-studio/jbr ./gradlew assembleLawnWithQuickstepGithubRelease`
  - 安装：
    ```bash
    tools/recents-overlay/install.sh \
      "build/outputs/apk/lawnWithQuickstepGithub/release/Lawnchair.16.Dev.(6ae50b7).github.release.apk"
    ```
- 手机当前运行：**18:01**（18:08 日志已确认）；18:12 仅去掉 `setPaused while focused`
  调用栈，待安装。
- 18:01 内容（18:12 只去掉了 `setPaused while focused` 调用栈）：
  - Bug 1 的 AOSP 对齐修复；
  - Bug 2 的点击兜底 + home-task 治本保护 + 新增 cancel 路径诊断；
  - Bug 3 的提前结束恢复 + QuickstepAtomicAnimationFactory 治本保护；
  - Bug 4 的 remap/repository 兼容**已按用户要求移除**，只保留诊断；
  - 所有 `LauncherFreeze` 临时日志保留。
- 日志 tag 为 `LauncherFreeze`（`Log.w`）。release 不会删这些日志（工程没有
  `-assumenosideeffects class android.util.Log`）。
- 15:30 / 15:48 从未安装；15:08 / 16:07 / 16:21 / 16:43 / 17:07 / 17:25 / 17:45 / 18:01
  均已被 18:12 取代。

---

## 1. 当前工作树（未提交）

改动文件（14 个源码 + 本笔记）：

- Bug 1：`TaskUiStateMapper.kt`
- Bug 2：`Launcher.java`、`BaseActivity.java`、`InputConsumerUtils.kt`、
  `LauncherActivityInterface.java`、`ItemClickHandler.java`、`Workspace.java`
- Bug 3：`AbsSwipeUpHandler.java`、`RecentsView.java`、
  `QuickstepAtomicAnimationFactory.java`、`TaskAnimationManager.java`、
  `TouchInteractionService.java`、`OtherActivityInputConsumer.java`
- Bug 4：`RecentsViewModelHelper.kt`（只剩诊断日志）
- 已回退（Bug 4 兼容移除）：`GestureState.java`、`TasksRepository.kt`、
  `RecentTasksRepository.kt`、`RecentsViewModel.kt`

---

## 2. Bug 1：上划后当前任务卡片透明（已修复）

**根因**：系统没有 task snapshot 时，`ActivityManagerWrapper.getTaskThumbnail()` 返回
`new ThumbnailData()`（对象非 null、`thumbnail` 为 null）。原 `TaskUiStateMapper` 的
`isBackgroundOnly` 只判断 `thumbnailData == null`，空 bitmap 落入 `else -> Uninitialized`，
`TaskThumbnailView.resetViews()` 导致整张卡透明。

**修复**（对齐 AOSP android-17）：

```kotlin
private fun isBackgroundOnly(taskData: TaskData.Data) =
    taskData.isLocked || taskData.thumbnailData?.thumbnail == null
```

**验证**：真机日志已出现 `FREEZE thumb BackgroundOnly empty-bitmap: taskId=...`（16:15 的
task 754/758/762），说明空 bitmap 走了背景色而不是透明。之后未再报告透明卡。
**状态：修复生效，继续压力测试**（冷启动 app 后快速上划、改字体/壁纸后立刻上划）。

**相关日志**：
- `FREEZE thumb BackgroundOnly empty-bitmap: taskId=...` = 预期兜底；
- `FREEZE thumb UNINIT: ...` / `TaskThumbnailView ... to: Uninitialized` = 仍透明，需继续查；
- `FREEZE thumb UNINIT else: ...` = 兜底日志，正常不应出现。

---

## 3. Bug 2：桌面假死（图标点击无反应）

### 已验证的链路

WM Shell 在 home task 上再次发起 recents transition 时 `restoreTransientOrder` 失败：

```
am_wtf ... restoreTransientOrder ... non-organized container ...
Task{... type=home I=app.lawnchair/.LawnchairLauncher}
```

失败后 launcher 没有新的 resume，点击走 `Launcher.startActivitySafely()`：

```
FREEZE click: resumed=false finishedSwitching=true state=Normal inTransition=false
FREEZE startActivitySafely DEFER: !hasBeenResumed
```

点击被无限期排队到 `EVENT_RESUMED`，但 resume 一直不来 → 假死。Widget 的
`PendingIntent` 绕过点击处理，所以时钟能打开。

### 修复（两层）

1. **兜底**：`BaseActivity.setResumedFromVisibleState()` + `Launcher.startActivitySafely()`：
   `!hasBeenResumed()` 且 `isStarted() && (hasWindowFocus() || isTopResumedActivity())` 时，
   恢复 resumed 并执行 `EVENT_RESUMED` 回调，不再 defer。
   - 真机确认：17:02:04 点击 YouTube 时 `resumed=false` → `FREEZE startActivitySafely RECOVER`
     → `setResumedFromVisibleState`，应用正常启动。
2. **治本**：`InputConsumerUtils.homeTaskWithStartedLauncher`：
   home task 顶层 + launcher 已 started（即使 not-resumed）时走
   `OverviewInputConsumer`，不发起 home-task recents transition。
   - 真机确认：17:50:00.082
     `FREEZE input: home task is top but launcher is not resumed; keeping gesture in launcher`，
     之后没有 `startExistingRecents` / `restoreTransientOrder` WTF。
   - `LauncherActivityInterface.getVisibleLauncher()` 也把 `hasWindowFocus()` 视为可见，
     覆盖 recents 按钮/命令路径。

### 仍未根治的部分

PiP cancel 后 launcher 仍可能进入 not-resumed 状态：

```
17:49:58.041  FREEZE setPaused
17:50:00.082  FREEZE input: home task is top but launcher is not resumed
17:50:00.661  FREEZE setResumed   （下一次手势后自行恢复）
```

- 点击兜底只是最后保险；not-resumed 的来源还没钉死。
- 把握：点击假死机制约 95%；not-resumed 来源约 60–70%。
- **暂不加入自动 `setResumedFromVisibleState()`**：可能提前执行 EVENT_RESUMED 回调
  （排队启动被提前放出）、与状态动画/系统 pause-resume 冲突，回归风险中等。

### 18:01 诊断（18:12 去掉栈）

- `BaseActivity.setPaused()`：`FREEZE setPaused: started=... focus=... resumed=...`
- `setResumed()`：`FREEZE setResumed: started=... focus=...`
- `AbsSwipeUpHandler.resetStateForAnimationCancel()`：
  `FREEZE ASH resetStateForAnimationCancel: wasVisible=... containerResumed=... containerStarted=...`
- 18:12 移除了 `setPaused while focused` 的调用栈：18:08 发现正常启动 app 的 `onPause`
  也会触发它（`BaseActivity.onPause` → `Launcher.onPause`），不是崩溃/报错，但太吵。

**下一步**：复现 PiP cancel / 假死状态，对比 `setPaused` / `setResumed` 一行日志与
`resetStateForAnimationCancel`，确认 pause 来源，再决定是否加严格条件的自动恢复。

---

## 4. Bug 3：短促上划后卡在模糊壁纸（recents animation 提前结束）

### 根因

手指未抬起时 recents animation 就被 finish：

```
17:01:51.848  从刚启动的 app 上划（距图标点击启动 0.26s）
17:01:51.871  TAM onRecentsAnimationStart
17:01:51.893  QuickstepAtomicAnimationFactory.prepareForAtomicAnimation(OVERVIEW→NORMAL)
              → switchToScreenshot → RecentsView.finishRecentsAnimation(true, null)
17:01:51.893  ASH onRecentsAnimationFinished gestureCompleted=false
```

`onRecentsAnimationFinished` 清空 `mRecentsAnimationTargets`；随后 `onGestureEnded` 把结束动画
排到 `runOnRecentsAnimationAndLauncherBound()`，该函数要求 targets 非 null，因此永远不会执行
→ 没有 `finishCurrentTransitionToHome`/`reset`，launcher 停在 Background 状态，workspace 不可见、
wallpaper blur 卡住。

另一个更早的 entry 是 `RecentsView.finishRecentsAnimation` 在手势中被调用；诊断日志：
`FREEZE RecentsView.finishRecentsAnimation DURING GESTURE`（带调用栈）。

### 修复

1. 兜底：`AbsSwipeUpHandler.onRecentsAnimationFinished()` 若
   `!gestureCompleted && !invalidated` → 调 `onRecentsAnimationCanceled()` 走 cancel 恢复。
   - 已验证：16:15:57 / 17:01:51 出现 `FREEZE ASH onRecentsAnimationFinished EARLY -> cancel`，
     不再卡死；代价是“闪一下回桌面”。
2. 治本：`QuickstepAtomicAnimationFactory.prepareForAtomicAnimation()` 在
   `overview.isGestureActive()` 时跳过 `switchToScreenshot/finishRecentsAnimation`，
   让手势自己结束；日志：
   `FREEZE QuickstepAtomicAnimationFactory skip finish: gesture active, from=... to=...`
3. `onGestureEnded()` / `onGestureCancelled()` 在 handler 已 invalidated 时直接返回。

**状态**：兜底已验证；治本 guard（17:07 加入）**还没在“点图标后 0.3s 内上划”的竞态下明确验证**。
下次复现预期：只看到 `skip finish: gesture active`，没有 `DURING GESTURE` / `EARLY -> cancel`，
回桌面有正常动画。

---

## 5. Bug 4：拖动关闭 PiP 后当前卡片缩略图消失（已知 AOSP bug，兼容已移除）

### 现象

在最近任务界面拖动关闭 YouTube PiP 后，当前卡片（如 Settings）从 LiveTile 变成
`BackgroundOnly` 纯背景色，看起来像缩略图消失；点击/切换任务后恢复。

### 系统侧根因（AOSP 17 bug）

```
17:49:58.028  ShellRecents: RecentsController.cancel:
              toHome=true withScreenshots=true reason=transit_remove_pip
17:49:58.028  ShellRecents: RecentsController.sendCancel: Snapshotting task=836
17:49:58.033  ShellRecents: RecentsController.cancel: calling onAnimationCanceled with snapshots
```

但 Launcher 收到的是 **task=0**：

```
FREEZE TAM cancel thumb task=0 data=true bitmap=true
FREEZE ASH cancel snapshot task=0 data=true bitmap=true
```

AOSP `RecentsTransitionHandler.RecentsController.getSnapshotsForPausingTasks()`
（android-17.0.0_r1）分配了 `taskIds` 却没有写入：

```java
taskIds = new int[mPausingTasks.size()];
for (int i = 0; i < mPausingTasks.size(); ++i) {
    TaskState state = mPausingTasks.get(0);
    snapshots[i] = ...takeTaskSnapshot(state.mTaskInfo.taskId, true);
    // taskIds[i] 从未赋值 → 全是 0
}
```

于是 snapshot 被 map 到 task 0；`RecentsViewModel.waitForThumbnailsToUpdate` 只处理可见
task，0 被过滤，当前 task 永远拿不到快照 → `BackgroundOnly`。

### 曾经做过的兼容（已验证有效，但已移除）

- 17:25：把 cancel 快照写回 repository；效果有限，因为 key 是 0。
- 17:45：在 `GestureState.onRecentsAnimationCanceled()` 把单个 key 0 的快照重映射到
  `getTopRunningTaskId()`。17:49:58 真机确认：
  ```
  FREEZE GestureState remap cancel snapshot task 0 -> 836
  FREEZE ASH cancel snapshot task=836 bitmap=true
  FREEZE RVHelper switchToScreenshot map=[836] valid=[836]
  FREEZE RVHelper thumbnails updated
  ```
  卡片保住了缩略图，没有 `LiveTile -> BackgroundOnly`。
- **但用户观感是卡片会闪一下，比纯背景色更差**，所以 18:01 移除了 remap + repository 写回。

### 当前行为（18:01 起）与后续

- PiP 关闭后卡片回到稳定的 `BackgroundOnly`（无缩略图内容，但不再闪）；
- 日志仍会看到 `TAM cancel thumb task=0 bitmap=true`、`RVHelper map=[0]`、
  `thumbnails updated`、`BackgroundOnly empty-bitmap: taskId=...`，这些是**已知预期**，
  不代表新 bug；
- 诊断保留：`TAM cancel thumb` / `ASH cancel snapshot` / `RVHelper`；
- 以后若做平滑版本，方向是“快照就绪后同帧替换/淡入，不经过 BackgroundOnly”，而不是简单 remap；
- 分屏多个 pausing task 时系统会把 taskIds 全丢（且 `get(0)` 循环取错），Launcher 无法恢复，
  只能等 AOSP 修复。

---

## 6. 待办 / 验证清单

1. **安装 18:12**，确认日志和视觉：
   - 缩略图：PiP 关闭后纯背景色、不闪；日志符合 Bug 4 的“已知预期”。
   - Bug 2：PiP cancel 后对比 `setPaused` / `setResumed` 一行日志与
     `resetStateForAnimationCancel`；若出现 `input: home task is top...`，记录前后 resume 状态。
2. **Bugs 3 治本验证**：点 workspace 图标启动 app，0.3s 内立刻上划，重复 10 次。
   预期只出现 `QuickstepAtomicAnimationFactory skip finish: gesture active`，
   没有 `DURING GESTURE` / `EARLY -> cancel`。
3. **Bug 1 压力测试**：冷启动 app 后快速上划、改字体/换壁纸后立刻上划；看是否还有
   `to: Uninitialized` / `FREEZE thumb UNINIT`。
4. **正常路径回归**：overview 按 home、quick switch、分屏、旋转、锁屏/解锁、PiP 拖动。
5. 所有问题确认后再统一删除临时日志，做最终构建 + smoke test。

---

## 7. 关键日志与抓取命令

### 实时观察（异常 + Bug 4 触发点）

```bash
adb logcat -b main,events,system -v threadtime -s LauncherFreeze TaskThumbnailView ShellRecents am_wtf am_anr \
  | tee /tmp/lawnchair_watch.log \
  | grep --line-buffered -E 'FREEZE (TAM onRecentsAnimationCanceled|TAM cancel thumb|ASH cancel snapshot|ASH onRecentsAnimationCanceled|RVHelper (switchToScreenshot map=\[[0-9]|map task=)|thumb (UNINIT|BackgroundOnly empty-bitmap)|click: resumed=false|click DROP|startActivitySafely DEFER)|bitmap=false|FREEZE ASH onRecentsAnimationFinished EARLY|FREEZE RecentsView\.finishRecentsAnimation DURING GESTURE|FREEZE QuickstepAtomicAnimationFactory skip finish|FREEZE startActivitySafely RECOVER|FREEZE input: home task is top|FREEZE TAM start TIMEOUT|from: LiveTile to: BackgroundOnly|to: Uninitialized|RecentsController\.(cancel|sendCancel)|Snapshotting task|am_wtf|am_anr|FATAL EXCEPTION|ANR in'
```

完整日志在 `/tmp/lawnchair_watch.log`。

### 一次性抓取

```bash
adb logcat -d -v threadtime -s LauncherFreeze > /tmp/launcher.log
adb logcat -d -v threadtime -s TaskThumbnailView TasksRepository RecentsView > /tmp/thumb.log
adb logcat -b events -d -v threadtime > /tmp/events.log
```

### 关键签名

- Bug 1：`FREEZE thumb BackgroundOnly empty-bitmap` / `to: Uninitialized`
- Bug 2：`FREEZE click: resumed=false`、`FREEZE startActivitySafely DEFER`、
  `FREEZE startActivitySafely RECOVER`、`FREEZE input: home task is top`、
  `am_wtf ... restoreTransientOrder ... non-organized container ... type=home`
- Bug 3：`FREEZE ASH onRecentsAnimationFinished EARLY -> cancel`、
  `FREEZE RecentsView.finishRecentsAnimation DURING GESTURE`、
  `FREEZE QuickstepAtomicAnimationFactory skip finish: gesture active`
- Bug 4：`RecentsController.cancel ... reason=transit_remove_pip`、
  `RecentsController.sendCancel: Snapshotting task=...`、
  `FREEZE TAM cancel thumb task=0 bitmap=true`、
  `FREEZE RVHelper switchToScreenshot map=[0]`、
  `FREEZE thumb BackgroundOnly empty-bitmap: taskId=...`

---

## 8. 关键文件

- Bug 1：
  - `quickstep/src/com/android/quickstep/recents/ui/mapper/TaskUiStateMapper.kt`
  - `quickstep/src/com/android/quickstep/recents/ui/viewmodel/TaskViewModel.kt`
  - `quickstep/src/com/android/quickstep/TaskThumbnailCache.kt`
  - `systemUI/shared/src/com/android/systemui/shared/system/ActivityManagerWrapper.java`
  - `quickstep/src/com/android/quickstep/task/thumbnail/TaskThumbnailView.kt`
- Bug 2：
  - `src/com/android/launcher3/Launcher.java`
  - `src/com/android/launcher3/BaseActivity.java`
  - `quickstep/src/com/android/quickstep/InputConsumerUtils.kt`
  - `quickstep/src/com/android/quickstep/LauncherActivityInterface.java`
  - `src/com/android/launcher3/touch/ItemClickHandler.java`
  - `src/com/android/launcher3/Workspace.java`
  - `docs/bubble-android17.md`（Bubble 旧 bug 参考）
- Bug 3：
  - `quickstep/src/com/android/quickstep/AbsSwipeUpHandler.java`
  - `quickstep/src/com/android/quickstep/views/RecentsView.java`
  - `quickstep/src/com/android/launcher3/uioverrides/states/QuickstepAtomicAnimationFactory.java`
  - `quickstep/src/com/android/quickstep/RecentsAnimationCallbacks.java`
  - `quickstep/src/com/android/quickstep/TaskAnimationManager.java`
- Bug 4：
  - `quickstep/src/com/android/quickstep/views/RecentsViewModelHelper.kt`
  - `quickstep/src/com/android/quickstep/recents/viewmodel/RecentsViewModel.kt`
  - `quickstep/src/com/android/quickstep/recents/data/TasksRepository.kt`
  - `quickstep/src/com/android/quickstep/recents/data/RecentTasksRepository.kt`
  - AOSP：
    `https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r1/libs/WindowManager/Shell/src/com/android/wm/shell/recents/RecentsTransitionHandler.java`

---

## 9. 简史（只保留对当前判断有用的）

- 15:08 首版诊断包；15:30 Bug 1 修复；15:48 手势/输入日志。
- 16:07 Bug 2 兜底 + 治本；16:15 真机确认 `FREEZE thumb BackgroundOnly`，
  并首次捕获 Bug 3 的 `EARLY -> cancel`。
- 16:21 Bug 3 兜底（不卡死，但闪回桌面）。
- 16:43/17:01 `DURING GESTURE` 调用栈定位到
  `QuickstepAtomicAnimationFactory.prepareForAtomicAnimation`；17:07 加治本 guard。
- 17:25/17:45 Bug 4 兼容（repository 写回 + remap），17:49 验证有效；
  因卡片闪烁，18:01 按用户要求移除。
- 当前：18:01 已安装，18:12 去掉 pause 调用栈；Bug 2 的 not-resumed 来源和
  Bug 3 的治本 guard 仍需验证。
