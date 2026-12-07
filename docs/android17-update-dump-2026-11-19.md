# Android 17 update — razr fold dump and Folark findings (19 Nov 2026)

Everything here was read off the phone over ADB (root available, Magisk) and diffed against the
mirrors already in this folder (`SystemUI.apk`, `SystemUI_Decompiled/`, `Launcher3QuickStep.apk`,
all dumped 27 Oct / 9 Oct). Raw evidence lives in `dump/2026-11-19/`.

## Device

| | |
|---|---|
| Model | motorola razr fold (`blanc`, `blanc_ge`) |
| Build | **A171WB.27-35-1** (27-36-2 is the build reported in the press; this phone is one step earlier) |
| Android | 17, SDK 37, `user/release-keys` |
| Build date | 2026-10-28, security patch 2026-10-01 |
| Root | `u:r:magisk:s0`, `su` works |
| Default home | `org.arkikeskus.launcher` (Folark 2.2.6, versionCode 226, installed 18 Nov 20:05) |
| Module | Vector/LSPosed loads Folark in SystemUI and `com.motorola.launcher3` |

The previous dumps in the repo root came from the Android 17 **beta** (SystemUI/launcher already
report `versionName=17`), so the old→new delta is beta→stable, not 16→17. Most of the delta is
translation and small fixes; the *interesting* material is what the whole Android 17 build exposes,
which Folark does not use yet.

## Dump inventory (`dump/2026-11-19/`)

| File | What it is |
|---|---|
| `props.txt` | full `getprop` |
| `packages*.txt`, `pkg_versions.txt` | all / system / third-party packages, with version codes |
| `settings_secure/global/system.txt` | Android settings |
| `cmd_list.txt`, `dumpsys_list.txt` | shell commands and services this build has |
| `window.txt`, `activity.txt`, `input.txt`, `processes.txt`, `display.txt` | framework state |
| `systemui_package.txt` | SystemUI package, permissions, providers |
| `SystemUI.apk` | current SystemUI (69.5 MB), vs `SystemUI.apk` in the root (old) |
| `old_classes.txt` / `new_classes.txt` | class descriptor diff of the two SystemUI builds |
| `old_strings.txt` / `new_strings.txt` | resource string pool diff |
| `Launcher3_new.apk`, `launcher_*_classes.txt` | current Motorola launcher + class diff |
| `moto_fold.txt` | the new `moto_fold` service |
| `moto_core/moto-core_services.jar` | Motorola core-services framework (fold API) |
| `MotoTaskBar.apk` | `com.motorola.systemui.desk` — Motorola's desk/Ready For taskbar, v37 |
| `MobileDesktop.apk` | `com.motorola.mobiledesktop` 09.0.4.005.0 |
| `MotoSpaces.apk` | `com.motorola.spaces` 3.1.55.13 — "Family Space" (parental controls) |
| `mobiledesktop_manifest.txt`, `taskbar_manifest.txt` | decoded manifests of those two |

The extracted `classes*.dex` copies used for the class diffs were deleted afterwards (they are a
second copy of the APKs); re-extract with `unzip -o -q <apk> 'classes*.dex' -d <dir>`. The folder is
about 280 MB, almost all of it the five APK mirrors, which are untracked.

## Folark's hooks on this build: all green

From `/data/adb/lspd/log/modules_*.log` (19 Nov 12:32, after the update):

```
Folark: unlock sync: hooked 1 SystemUI method(s)
Folark: split hook: hooked 2 SystemUI method(s) / ready (SplitScreenController captured)
Folark: status bar margins: hooked 5 method(s)
Folark: divider stops: hooked updateTargets (1) / two-app sizes laid out (2)
Folark: free divider: hooked 15 method(s)
Folark: hooking Recents in com.motorola.launcher3 / swipe-home end: 2 hook(s)
```

And the targets still exist in the *new* SystemUI dex (checked with `dexdump`):

- `SplitScreenController.startTasks / startIntent / startIntentAndTask / isSplitScreenVisible`
- `StageCoordinator.setSideStagePosition / startTasks / startIntents / startIntentAndTask`
- `DividerSnapAlgorithm.updateTargets / calculateNearestSplitSnapPosition`
- `KeyguardUnlockAnimationController.notifyStartSurfaceBehindRemoteAnimation`

So the update did **not** break the module. No action needed there.

Note: a second module, `AnfoBridge` (`anfo_sysui_hooks=50|BurnInGuard,MediaCompact,NotifGlass,ShadeFooter,SilentFold,StatusBarClock`),
also hooks `com.android.systemui.statusbar.policy.Clock` in the same process. Worth remembering when
debugging clock/status-bar quirks; it is not Folark's code.

## What the build changed (delta against the 27 Oct dumps)

### SystemUI

- 103 new class descriptors, 161 gone. Real (non-lambda) additions:
  `statusbar/connectivity/SysUiWifiPickerTracker`, `statusbar/pipeline/mobile/ui/model/MobileContentDescription`.
- New keyguard/media surface: `KeyguardTouchViewBinder` (new lock-screen touch handling),
  `KeyguardMediaController.listenForLockscreenSettingChanges` (media on the lock screen now follows a setting),
  `media/controls/.../KeyguardMediaController$getMediaLockScreenSetting`.
- New large-foldable subsystem: `com.motorola.systemui.largefoldable.deskmode.binder.LargeFoldableDeskModeViewBinder`
  (a "Desk mode" surface for book foldables).
- `com.motorola.systemui.wallpapers.WallpaperPresentationManager` (wallpaper on a second/external display).
- `supervision/data/repository/SupervisionRepositoryImpl` (Family Link / supervision state).
- `statusbar/pipeline/mobile/.../MobileContentDescription$SatelliteContentDescription` (satellite messaging).
- `volume/dialog/boost/...` + `VolumeNavigator.createNewVolumePanelDialog` (new volume panel).
- `screenshot/MotoGlobalScreenshot$DisplayScreenshotSession` (per-display screenshots).
- Removed: the whole `wm.shell.bubbles.bar.*` / `bubbles/fold/BubblesUnfoldListener` set — WM Shell's bubble bar
  was reshuffled. Nothing in Folark hooks bubbles.
- New strings: "Desktop windowing", "Move between desktops", "Open Window %1$d", "Use desktop windowing",
  "Open in Freeform", "Minimize window", "Move window to the left/right", "Desk screen" battery/saver
  error messages, "Drag the top bar to rearrange the window", "Tap the top bar to quickly enter Split Screen
  or Freeform Mode", and Motorola's lock-screen carousel copy ("Discover stories and stunning changing
  wallpapers right on your lock screen").

### Launcher (`com.motorola.launcher3`, v37)

- 1,882 new class descriptors, but bundled Google Play Services accounts for nearly all of it
  (`com.google.android.gms.*`). Only 43 new launcher/Motorola classes, e.g.
  `ExposedSourceService` / `ExposedTargetService` (cross-app exposed shortcuts), `OsmosisCheckinHelper` /
  `OsmosisLayoutHelper`, `WallpaperUtilKt`, `interrupt/SlowInterpolator`. No removed Motorola classes.
- The home/drawer/Recents behaviour is essentially the same launcher as the one mirrored in October.

### New system service

`moto_fold` → `com.motorola.fold.IMotoFoldManager` (registered in `service list`, no `cmd`/`dumpsys`
implementation, so it answers nothing from the shell). Its client API is in
`/system/framework/moto-core_services.jar`, see below.

### Motorola apps present

`com.motorola.mobiledesktop` 09.0.4.005.0 + `com.motorola.mobiledesktop.core` (Mobile Desktop / Ready For),
`com.motorola.systemui.desk` 37 (MotoTaskBar — the desk/Ready For taskbar Folark already talks to),
`com.motorola.freeform` (pop-up windows), `com.motorola.spaces` 3.1.55.13 ("Family Space", new),
`com.motorola.moto` 9.0.751.16, `com.motorola.actions` 08.90.07, `com.motorola.motocare` 4.17.02.
Props: `ro.product.motodesktop=1`, `ro.vendor.mot.hw.fold=1`, `sys.fold.devicestate=0`,
`ro.config.fold_disp=2232,2484,1080,2520`.

## New capability 1 — precise posture: `MotoFoldManager`

`motorola.core_services.fold.MotoFoldManager` (`/system/framework/moto-core_services.jar`,
world-readable 644, not on `BOOTCLASSPATH`), with a matching `motorola.core_services.devicestate.MotoDeviceStateManager`:

```
DEVICE_CLOSED           0
DEVICE_TENT             1
DEVICE_STAND            2
DEVICE_LAPTOP           3
DEVICE_OPENED           4
DEVICE_HALF_OPENED_INNER 8
DEVICE_UNKNOWN         -1

getInstance(Context) -> MotoFoldManager
getDeviceState() -> int
getRotationModeForLaptop() -> int
forceLandscapeOrientation() / releaseLandscapeOrientation()
```

`MotoDeviceStateManager` additionally exposes `DeviceStateListener.onDeviceStateChanged(int)` and
`FoldStateListener` wrappers with an executor.

Folark today models only three states (`core/model/.../FoldState.kt`):
`CLOSED`, `OPENED`, `HALF_OPENED`. `FoldStateMonitor` derives them from `WindowInfoTracker` and the hinge
sensor, and every half-open pose (laptop, tabletop, tent) collapses into `HALF_OPENED`. That is why the
half-open layout has to guess, and why `FoldSettings.hingeTilt` needs a hinge sensor.

With `MotoFoldManager` Folark could tell **laptop (3)** from **tabletop/stand (2)** and **tent (1)**, which are
different usage shapes:

- laptop: keyboard up, screen at an angle — home should stay landscape, tall grid, no hinge-tilt lean;
- stand/tabletop: device parked, hands-off — clock/ambient-heavy home, media-first;
- tent: outer screen down, inner screen propped.

Feasibility: the jar is readable and the AIDL stub is also in `framework.jar` (already on the boot
classpath), so this works from the app with reflection or a small `DexClassLoader` — no root needed.
Read it on device first (`adb shell dumpsys moto_fold` is empty, so verify via the API from a debug build).

## New capability 2 — desktop windowing and the Desk screen

This build carries the full Android 17 desktop stack, off by default (`DesktopDisplayMode=-1` in the
display dump), plus Motorola's own desktop front end:

- `com.android.wm.shell.shared.desktopmode.DesktopConfigImpl` / `DesktopStateImpl`
- `com.motorola.systemui.desktop.*`: `DesktopHeadsUpController`, `DesktopNotificationPanelLayout`,
  `DesktopQSPanelLayout`, `DesktopUnreadNotificationMonitor`
- `DesktopSystemUI`, `Desktop settings`, `Desktop mode`, "Desktop windowing", "Move between desktops",
  "Minimize / Maximize / Move window", "Resize window to left/right" (SystemUI resources)
- `com.motorola.mobiledesktop` (+ `MotoDesktopCore`): Mobile Desktop / Ready For desktop on an external
  display, with a "Desk screen" that refuses to start on low battery or with battery saver on.
- The existing shell windows `OverviewFreeform` and `FreeformPillView` are already present.

Relevant surfaces `MotoTaskBar` (`com.motorola.systemui.desk`) exports, per its manifest:
`com.motorola.taskbar.ModeChooserActivityReceiver` (the Mode Chooser: Desktop / TV / Game / Video chat),
`LockScreenReceiver`, `settings.helper.KeyboardShortcutHelper`, `settings.advanced.AppRestartConfiger`.
Folark already uses `com.motorola.taskbar.action.RECENTS` from that package
(`feature/taskbar/.../AppTaskbar.kt:904`).
`com.motorola.mobiledesktop` declares `.action.START / OPEN / EXTERNAL / PC / PHONE / RESTART`, but the
desktop activity is guarded by `com.motorola.permission.mobiledesktop.rdp`, i.e. not third-party callable —
deep-linking the user-facing Moto screens (or Motorola's own launcher entry points) is the safe route.

Implications for Folark:

- **Taskbar.** Over desktop windows Folark's overlay taskbar and Motorola's desk taskbar can both want the
  bottom edge. Folark already stands down for the drawer, full-screen video and the mini pill; desktop/
  freeform windows are not in that list.
- **Recents.** `OpenTasks` maps windowing modes to `"fullscreen" / "multi-window" / "freeform"` only
  (`core/data/.../OpenTasks.kt:12`), and the taskbar counts `freeform` and `multi-window` windows per package
  (`feature/taskbar/.../AppTaskbarRecents.kt:78-87`). Desktop windows arrive as freeform tasks, so a
  desktop session shows up as a pile of unrelated pop-ups with no sense of "desktop" or of which window
  belongs to which desktop.
- **Long-press menu.** `LaunchSettings` already offers freeform/pop-up launching via
  `LauncherAppsSource` (`KEY_LAUNCH_WINDOWING_MODE`), so an "Open in desktop window" entry would reuse that path.

## New capability 3 — Family Space / supervision

`com.motorola.spaces` 3.1.55.13 is Motorola's new family app (screen time, bedtime, app limits, family
members), and SystemUI now has `SupervisionRepositoryImpl`. On a supervised device several things Folark
does daily become policy-sensitive: uninstalling, hiding, force-stopping (root Recents), "close all", and
Private Space. Folark should read `UserManager.getUserRestrictions()` / `DevicePolicyManager` and say why
an action is unavailable rather than failing silently. Nothing on this phone is currently supervised, so
this is untested ground.

## New capability 4 — lock-screen carousel (observation, not launcher work)

`com.motorola.systemui.keyguard.MonetizationCarouselController` and `MonetizationViewBinder` are new, with
copy about "stories and stunning changing wallpapers on your lock screen" and an "It's time to personalize
your Live lock screen" prompt. This is ad/promo surface inside Motorola's keyguard. It is not Folark's job
to remove it, but it is worth knowing it exists when the unlock-transition hook misbehaves: a carousel
animation can run under the unlock animation.

## Improvement list for Folark (ordered)

| # | Change | Where | Why / evidence | Effort | Risk |
|---|---|---|---|---|---|
| 1 | Posture model: add `LAPTOP`, `STAND`, `TENT` (keep the three existing values) | `core/model/.../FoldState.kt`, `FoldStateMonitor.computeFoldState`, `FoldStateMonitorTest` | `MotoFoldManager` exposes 0/1/2/3/4/8; today all half-open poses are one state | M | low (additive; Sensor path stays the fallback) |
| 2 | Read `MotoFoldManager.getDeviceState()` (reflection + `MotoDeviceStateManager` listener), fall back to `WindowInfoTracker` | `core/launcher/.../FoldStateMonitor.kt` | Same, plus it distinguishes half-open inner from closed without hinge heuristics | M | medium (vendor API, must degrade cleanly on other phones) |
| 3 | Laptop pose: lock landscape and skip hinge-tilt | `FoldSettings.hingeTilt`, `LauncherActivity` transitions, home tilt effect | `getRotationModeForLaptop()` / `forceLandscapeOrientation()` exist for exactly this | S | low |
| 4 | Taskbar stands down in desktop/freeform windows, like it does for the drawer and video | `feature/taskbar/.../AppTaskbar.kt` (visibility rules) | Both taskbars would otherwise fight for the bottom edge; `DesktopHeadsUpController`, `FreeformPillView` are live | S | low |
| 5 | Recents: recognise desktop windows and group them (desktop vs freeform pop-up) | `core/data/.../OpenTasks.kt`, `RecentsViewModel`/`RecentsScenes` | `OpenTasks` only knows three windowing modes; desktop tasks look like freeform | M | medium (needs a real desktop session to test) |
| 6 | Long-press: "Open in desktop window" beside Freeform/Pop-up | `LaunchSettings`, `LauncherAppsSource` freeform options | Launch options path already exists; OS support is now present | S | low, hide where unsupported |
| 7 | Moto links: add Mode Chooser, Mobile Desktop settings, desk taskbar settings to `MotoLinks` | `core/data/.../MotoLinks.kt` | `ModeChooserActivityReceiver` and the desk settings activities are exported | S | low (rows hide when nothing resolves) |
| 8 | Respect supervision/parental-control restrictions in Remove/Hide/Uninstall/Close all | `AppActions`, `RootTasks`, drawer "Remove…" | New `com.motorola.spaces` + `SupervisionRepositoryImpl` on this build | M | low |
| 9 | Document the second module (`AnfoBridge`) as a known co-hooker of `Clock` | `docs/` or troubleshooting notes | Two modules hook the same SystemUI class; a stack trace may point at the other one | S | none |

Items 1–3 are the ones that use something genuinely new in this build and are testable with adb alone.
Items 4–6 need a desktop session (external display or the desktop-windowing developer toggle) to verify,
which was **not** available in this dump.

## What was not verified

- Desktop windowing / Desk screen were **not** started (no external display attached, `DesktopDisplayMode=-1`).
  Every desktop statement above is from classes, strings and manifests, not from observed behaviour.
- Family Space was not configured, so restriction behaviour is untested.
- Hinge/posture states were read from the API surface only; the numeric mapping comes from the dex static
  fields, not from a posture sweep on the device.
- No UI was clicked or screenshotted; this report is a static analysis of the dump.

## Reproducing the dump

```bash
adb shell getprop > dump/2026-11-19/props.txt
adb shell pm list packages -f > dump/2026-11-19/packages.txt
adb shell dumpsys window > dump/2026-11-19/window.txt
adb shell dumpsys activity activities > dump/2026-11-19/activity.txt
adb shell dumpsys display > dump/2026-11-19/display.txt
adb shell service list | grep moto_fold
MSYS_NO_PATHCONV=1 adb pull /system/system_ext/priv-app/SystemUI/SystemUI.apk dump/2026-11-19/
MSYS_NO_PATHCONV=1 adb pull /system/framework/moto-core_services.jar dump/2026-11-19/moto_core/
```

Diffing two builds needs `dexdump` (SDK build-tools 37.0.0) for class descriptors and
`aapt2 dump strings` for the resource pool; both were used to produce the deltas above.
