# Folark 3.0 — rebuild plan and code map (handoff for Claude Code)

Written 7 Dec 2026 from the PC working copy (`C:\Users\wilhe\Documents\Folark-redesign`) and the Magisk module folder (`C:\Users\wilhe\folark-recents-module`). This is the single source of truth for the rebuild: Claude Code should read it first and work through the work packages (WP) in order.

Target: **Motorola Razr Fold only, Android 17**, ready for **Android 18 (API 38)**. App + Vector (Xposed) module + Magisk module.

---

## 0. Rules for whoever does the work (Claude Code)

- **Ask before every commit and push.** Never commit `folark-release.jks`, `keystore.properties`, `local.properties`, `.artifacts/`, `.agent/`, `gemini/`, `gemini_txt/`.
- One WP = one branch off `rebuild/3.0` = one PR. Old code stays behind an interface until the new one passed the device check, then it is deleted in the same WP.
- Every WP ends with: `./gradlew assembleDebug` 0 errors / 0 warnings, `./gradlew testDebugUnitTest` green (except the 4 known fixture-file failures if they reappear), `checkStrings` and `generateSettingsIndex` pass (they run in preBuild via `arkikeskus.repo.checks`), CHANGELOG entry, and a short **device checklist for the user** (cover + inner, fold/unfold mid-action, lock screen, battery saver, without root/module).
- Code style as in the repo: KDoc on every class/function saying *why*, English-only strings (Folark is English-only), `catching {}` instead of `runCatching` (rethrows CancellationException), `StoredChoice` enums for fixed choices, `@Immutable` models.
- Nothing per frame allocates; nothing runs while its surface is hidden; every Flow is lifecycle-aware.
- No `Build.VERSION` checks outside `Platform` once WP1 exists.

---

## 1. Device facts (verify at run time, never hard-code)

| | Cover | Inner |
|---|---|---|
| Size / shape | 6.6", 2520 × 1080 px, 21:9 | 8.1", 2232 × 2484 px, near square |
| Refresh | up to 165 Hz | LTPO 1–120 Hz |
| Camera hole | **centred at the top** | **top-right corner** |
| Density | ~410 ppi both | |

Snapdragon 8 Gen 5, 12/16 GB RAM (Android 18's 12 GB+ memory tier). A fold/unfold **swaps displays without recreating the activity** (configChanges), so anything read once per view goes stale — every geometry read must be keyed on the current insets/display.

---

## 2. What the code is today (Phase 0 findings)

### Repo state
- `main`, version **2.2.6 (226)** in the working copy; tags up to `v2.2.5`. **216 changed files uncommitted** plus untracked files. Branches: `main`, `master`, `folark-work`, `claude/review-fixes`, `claude/review-2-improvements`.
- compileSdk 37, targetSdk 37, minSdk 30, Java 21 (`build-logic/convention`). Room DB `LauncherDatabase` version 8, one entity (`HomeItemEntity`).

### Modules (main source only)
| Module | Files | Lines | What |
|---|---|---|---|
| `:app` | 46 | 11.1k | activities, Recents (11 themes), quickstep (gesture service), notifications listener, pairs, share |
| `:core:model` | 37 | 2.5k | settings models (`LauncherSettings` + 17 sub-models), `LiveActivity` |
| `:core:data` | 87 | 12.5k | settings repo (DataStore), split engine, apps, search, weather, backup, Room |
| `:core:root` | 9 | 1.4k | `RootShell`, `RootMain` (app_process), `RootGrants`, `TaskPictures` |
| `:core:launcher` | 5 | 0.8k | fold/battery/signal/connectivity monitors |
| `:core:ui` | 43 | 5.1k | app icon, live pill/card, popups, sensors, glass |
| `:core:designsystem` | 6 | 0.4k | theme |
| `:feature:home` | 74 | 19.5k | workspace, widgets (stack, smartspace, people, media…), status bar, edit mode |
| `:feature:taskbar` | 31 | 6.2k | taskbar (Views), overlay hosts, accessibility service |
| `:feature:appdrawer` | 20 | 7.1k | drawer, folders/tabs, search, split picker |
| `:feature:settings` | 50 | 14.3k | settings UI, generated search index |
| `:hook` | 15 | 3.4k | Vector module |

### Vector module (`:hook`)
- **Legacy Xposed API** (`de.robv.android.xposed`, `xposedminversion 93`, `assets/xposed_init` → `xposed.RecentsHook`), compiled against `app/libs/xposed-api-stub.jar` (compileOnly; a project() dependency leaked into dex).
- In **System UI** (main process only): `UnlockHook` (unlock animation sync), `SplitThreeHook` (+`ShellCalls`, `ToFolark`), `StatusBarPaddingHook` (status bar side padding around the hole), `DividerStopsHook` (+`DividerSnaps`), `HeadsUpSideHook` (heads-up over the other split pane), `ShadeDockHook` (QS footer buttons beside Folark's dock).
- In **Motorola's launcher**: `OverviewCommandHelper.addCommand` (Recents key/button → Folark Recents), `AbsSwipeUpHandler` (swipe-and-hold → Folark Recents), nav-handle long-press → Folark search.
- Already done: `Reflect` caches lookups per class (E1–E3), `ToFolark` batches split events (E4), `HookStateCache` answers from memory (E5). `RecentsHookState` provider checks callers.

### Magisk module "folark-recents" v0.2 (separate folder, **not in the repo**)
- Puts a **copy of Folark's APK** into `/system/app/Folark/` (system app, not priv-app), a **static RRO** (`FolarkRecents.apk`, priority 999 > Motorola's 31) setting `config_recentsComponentName` → `org.arkikeskus.launcher/.recents.RecentsActivity`, and `sysconfig/folark-recents.xml` (hidden-API whitelist for the gesture monitor).
- Result: System UI binds **Folark's `QuickstepService`** (swipe up = home, swipe-hold = Recents, Recents key/Alt+Tab) and sends `onSystemUiState(flags, displayId)` (keyguard showing/occluded etc.).
- `service.sh` watchdog: waits for unlock, then checks `dumpsys … LauncherProxyService isConnected=true`; falls back to 3-button navigation after 90 s or 3 misses; **then polls every 60 s forever**. Rescue file `/sdcard/folark-recents-off`.
- `uninstall.sh` re-enables `com.motorola.launcher3/com.android.quickstep.TouchInteractionService`.

### Root (`:core:root`)
- `RootShell`: two persistent `su` shells (quick + bulk), closed after idle; watchdog wrapper per command.
- `RootMain`: run through `app_process` per job: `remove-task <id>`, `snapshots <dir> <id>…` (writes JPGs).
- `RootGrants`: DUMP, usage stats (+appops), WRITE_SECURE_SETTINGS, accessibility, overlay appops, default home; **`restoreIfNeeded` re-checks every 60 s**.
- `TaskPictures`: one process-wide picture cache shared by Recents, the Recents widget and taskbar previews, RGB_565, `MAX_EDGE` px long side, byte-capped; halved/emptied in `onTrimMemory`.

### Overlay windows
- `TaskbarHost`: the taskbar runs either in **`TYPE_APPLICATION_OVERLAY`** windows (with "Display over other apps") or in **`TYPE_ACCESSIBILITY_OVERLAY`** windows of `LockAccessibilityService` (fallback). Hand-over logic between hosts lives there. The accessibility service has no event types by default and no window-content access.

### Live data
- `NotificationDotListenerService.buildLive()` → `NotificationBadgeRepository.live: StateFlow<List<LiveActivity>>` → `LivePill`, `LiveCard`, `TaskbarLivePill`, `IconRing`.
- `LiveActivity` already has: chronometer/count-down, progress, Android 16 `shortCriticalText`, promoted-ongoing (`systemChip`), category, up to 3 actions, app label, sub/big text. Priority: critical/call 4 > navigation 3 > chronometer 2 > progress 1.
- **Media is left out** of `LiveActivity` and watched separately in **four places**: `TaskbarMedia`, `MediaStatsWidgets`, `MediaMixerWidget`, `RecentsAudio`.

### Cutout handling (ad hoc, twice)
- `StatusBar.kt`: refines `boundingRectTop` with the tight `cutoutPath` bounds (the rect can be looser than the visible hole), keyed on the cutout insets.
- `LauncherShellParts.rememberCameraClearance()`: live pill starts below status bar / hole.

### Settings
- 4 groups (Look, Home, Apps, Device) × 17 categories (`SettingsScreen.SettingsCategory`), per-display profiles editable from either screen, pages already ordered most-used first, live preview pinned on top (`CategoryPreview`). One DataStore, `SettingsKeys.kt` (40 kB), `SettingsRead.kt` (37 kB), `SettingsSearchIndex.kt` generated.

### Folders and tabs — two separate models today
- **Home folders**: `HomeItemEntity` rows with `folderName`, children by `containerId`, **separate per screen** (`screenType` OUTER/INNER).
- **Drawer folders**: a serialized string in DataStore (`Keys.DRAWER_FOLDERS`, `SettingsRepositoryFolders.kt`); **drawer tabs are these folders shown as tabs** (`drawerFolderTabs`, `tabsExclusive`, `lockTabOrder`).
- Taskbar: no folders.

### Home
- **Multi-select edit already exists** (`HomeEditState`: tap to select, remove, make folder (≥2), move to page, add apps).
- `WidgetStack` (Nothing-style) rotates on a timer only (off in battery saver / covered).
- Clocks already shared (`MinuteTicker`, `SecondTicker`).

### Recents
- 11 themes (Folark grid, iPad, carousel, deck, compact, switcher, stack, arc, portrait, spotlight, …); each sizes itself (`themeCardWidth`, `sizeScale` = cardHeight/300, `FolarkFewCards`).
- Settings: `columnsInner` 4 (1–6), `columnsOuter` 1 (1–2), `cardHeight` 300 (160–440), `maxApps` 12 (4–30). `cardAspect` already uses each picture's own shape.

### Android 18 hits found in the code
- `onTrimMemory` guarded by `level >= TRIM_MEMORY_UI_HIDDEN` in `LauncherApplication.kt:71` and `TaskPictures.kt:115` → skips `RUNNING_LOW`.
- `Haptics.kt:117–118` uses `PRIMITIVE_THUD`.
- URI grants: already explicit (`AppTaskbarShare.startShare`, `DrawerClipboard`, `ShareBesideActivity`, `SearchActionLauncher`, `BackupSettings`) — keep the lint on.
- Archived apps come from LauncherApps (`applicationInfo.isArchived`) — not affected by the PM flag change; re-test.
- No reflection into `java.*` internals; `synchronized` only on plain objects.
- Manifest: the `com.google.android.datatransport` backend is removed on purpose (`tools:node="remove"`, nothing is sent); the library comes with ML Kit's bundled text recognition (Recents card menu ▸ Text). Keep as is unless the user wants ML Kit gone.

---

## 3. Work packages (in this order)

### WP0 — Safety and baseline
- Ask the user, then commit the working copy on `rebuild/3.0` (exclude secrets), tag `v2.2.6-base`.
- Move the Magisk module folder into the repo as `magisk/` (see WP4) in the same commit or the next.
- Record baseline: build time, warnings, test count, APK size, cold start, Recents open time, PSS (home cover/inner, background), System UI PSS with/without module, wake-ups/h screen off (user runs `adb shell dumpsys batterystats` / `dumpsys meminfo` — give exact commands).
- **Island spike** (half a day, throwaway branch): a 40 dp black pill in (a) `TYPE_APPLICATION_OVERLAY`, (b) `TYPE_ACCESSIBILITY_OVERLAY`, (c) a view added by the hook into System UI's status-bar/shade window; user checks on the phone which one shows over the lock screen (secure + swipe), over the shade, in fullscreen video, on both screens. Result decides the island host order in WP7.
- Done when: branch exists, baseline numbers in `docs/rebuild/baseline.md`, spike result written down.

### WP1 — Device profile and cutout geometry (`:core:device`, new)
- `Platform` (API gates 37/38) — replaces scattered `Build.VERSION` checks (lint rule `NoRawSdkCheck` in build-logic).
- `RazrFoldProfile`: current screen (cover/inner) as a Flow from `FoldStateMonitor` + `DisplayManager.DisplayListener`; display size, density, rotation, insets.
- **`CutoutGeometry`**: the hole rect per display + rotation, from `cutoutPath` bounds inside the top band, falling back to `boundingRectTop` (the logic now in `StatusBar.kt`). Exposes `hole: RectF`, `edge` (top/left/right), `centre`, `radius`. Checked against the expected profile (cover: centre x ≈ W/2 ± 5 %; inner: centre x > 0.8 W) → mismatch logged and shown in Support.
- Move `StatusBar.kt` and `rememberCameraClearance` to it.
- Done when: unit tests for both screens × 4 rotations with recorded insets; status bar and live pill unchanged on the phone.

### WP2 — System layer (`:core:system`, new)
- `SystemBridge`: one typed API, back-ends **hook > root daemon > DUMP shell > accessibility**, chosen per call by capability, automatic fallback, timeouts, typed results. Wraps today's `ShellSplit`, `OpenTasks`, `RootTasks`, `RootShell`, `SplitCoordinator` calls.
- `OverlayWindows`: generalises `TaskbarHost`'s two hosts (app overlay / accessibility overlay) so taskbar **and island** use one host manager; adds the System UI host from WP3.
- `SystemUiState`: keyguard showing/occluded, shade expanded, status bar visible, immersive — from `QuickstepService.onSystemUiState` when the Recents module is active, from the hook when present, else `KeyguardManager` + screen/user-present broadcasts.
- Status page "System access" (one row per back-end ✓/✗ + version, one Fix-it button).
- Done when: every system call in the app goes through the bridge; taskbar behaviour unchanged.

### WP3 — Vector module
- Move to **libxposed API 101/102** (Vector 2.1 is built on 101; 2.2 brings 102, which can swap a module without taking the host process down → module updates without System UI restart). Keep the legacy `xposed_init` entry as fallback until 102 is proven on the phone. libxposed upstream was suspended; Vector mirrors it — vendor the API jar in the repo.
- `HookTargets` table per Android version (17, 18) built at System UI start from `Reflect`; each hook declares its targets; missing target → that feature reports *unavailable*, never a crash.
- Self-test at System UI start (read split state + each hook's targets) → shown in System access.
- New for the island: **System UI host** (draw Folark's island surface in System UI's layer above keyguard and shade — exact mechanism from the WP0 spike), read-only taps for privacy indicators (camera/mic/location), volume/brightness changes, shade expansion, status-bar visibility; optional hiding of System UI's own status-bar chips that the island replaces.
- One binder interface instead of many `contentResolver.call`s.
- Done when: all current hook features work through API 101/102 on the phone, self-test green, System UI PSS not higher than baseline.

### WP4 — Magisk module in the repo + root daemon
- `magisk/` in the repo; Gradle task `:magisk:zip` builds: the RRO from source (`magisk/overlay`), the current release APK copied to `system/app/Folark/`, module.prop with the app's version, `update.json` for in-Magisk updates. Checked on Magisk, KernelSU, APatch.
- **Smarter watchdog**: checks at 15/45/90 s after unlock, then every 5 min; re-arms fast checks only when System UI's pid changes. (Today: every 60 s forever.)
- **Root daemon** (`folarkd`): `service.sh` starts `RootMain` in a new long-lived `serve` mode via `app_process` at boot (or on first use); Folark talks to it over a local socket accepted only for Folark's UID (SO_PEERCRED). Batched calls: remove tasks, snapshots of many tasks in one call (decoded at the requested size), memory, dumpsys reads. Idle sleep + memory cap. Replaces a new `app_process` per Recents open (0.3–0.6 s) and one `su` per command.
- **Grants at boot** from `service.sh` (DUMP, usage stats + appops, WRITE_SECURE_SETTINGS, overlay appops) → `RootGrants.restoreIfNeeded` 60 s loop goes; Folark only checks on resume.
- Investigate `/system/priv-app` + `privapp-permissions-folark.xml`: which of the manifest's protected permissions become grantable that way (fewer root grants).
- Uninstall: re-enable Motorola's TouchInteractionService (as now), stop daemon, revoke boot grants.
- Done when: module zip from Gradle installs and works; Recents open time and wake-ups beat baseline.

### WP5 — Settings stores split
- One DataStore per feature: home, drawer, folders (until WP9 moves them to Room), recents, taskbar, split, look, **island**, notifications/live, search, system. Migration on first start from the single store, with a backup file; `BackupRepository` reads/writes all stores.
- One hot `StateFlow` per store and screen type, `WhileSubscribed(5 s)` unless it must stay warm; `HookStateCache` keeps working.
- Held notifications out of settings into their own small store.
- The settings schema (key, type, default, per-screen, section, synonyms) as one Kotlin source; search index, reset-to-default and "changed" markers come from it.
- Done when: old → new migration test with a real exported settings file; no screen reads the whole `LauncherSettings` any more.

### WP6 — One live hub (`:core:live`, new)
- `LiveHub` merges: `NotificationBadgeRepository.live` (as today), **one `MediaHub`** (replaces the four media watchers), and system events (charging, battery low, ringer/DND, torch via `TorchCallback`, Bluetooth device + battery, hotspot, VPN, screenshot taken via MediaStore observer, calendar countdown from `CalendarRepository`, Folark's own events: split made, scene switched, pair schedule fired).
- Output: `StateFlow<List<IslandItem>>` with kind, priority, expiry (transient events), and the existing `LiveActivity` inside.
- Live pill, live card, taskbar pill, icon rings, media widgets, Recents audio badge and the island all read it.
- Done when: one `MediaSessionManager` listener in the whole app; pill/taskbar unchanged.

### WP7 — Dynamic Island (`:feature:island`, new) — see §4 for the full idea map
- Builds on WP1 (hole geometry), WP2 (overlay hosts + SystemUiState), WP3 (System UI host), WP5 (island store), WP6 (items).

### WP8 — Settings redesign
Current 17 categories regrouped by what the user wants to change; per-display profile switch stays (it works):

| New section | Takes over |
|---|---|
| Home | HOME_SCREEN, GESTURES, smart stack |
| Apps & folders | APP_DRAWER, DOCK_FOLDERS (folders/tabs/new apps after WP9) |
| **Island** | new (WP7) + LiveActivitySettings |
| Recents | RECENTS (+ RecentsLook/Motion/Button pages) |
| Taskbar | TASKBAR |
| Split & peek | SPLIT, AppPairSettings, NudgeSettings |
| Look | THEME, ICONS, MOTION (haptics profile Subtle/Normal/Strong) |
| Notifications | dots, muted channels, popups |
| Search | search providers, file/contact search |
| **System access** | ROOT, PERMISSIONS, module status, Motorola, system updates, unlock sync |
| Backup & about | BACKUP, SUPPORT |

- Search field on top of the start page with synonyms; dot on values changed from default; "Reset this section"; first 5–8 settings per page, rest under "More"; 5 s Undo on destructive actions; previews only animate while visible; accessibility roles on every custom control.
- Done when: every one of today's settings is reachable (test: generated index covers all keys), search finds by synonym.

### WP9 — One folder model
- Room v9: `folders(id, name, iconStyle, sortMode, color)`, `folder_apps(folderId, appKey, position)`; `HomeItemEntity` gets `folderRef` instead of `folderName` + children; drawer folders (DataStore string) and tabs migrate in; a folder can be placed on home (cover, inner or both — linked), in the drawer (tile or **tab**) and on the taskbar (new: taskbar folder pop-up).
- Migration: identical home folders on both screens become one linked folder; others stay separate; drawer folders keep ids. Dry-run test on a copy of the user's DB.
- Sort per folder: manual / name / most used. 2×2 / 3×3 tiles from the same data.
- **Adding apps**: one "Add to…" sheet from any long-press (home page · folder · tab · taskbar) and one setting for where new installs go (none / home / a folder / a tab).
- Done when: rename/add/remove in one place shows everywhere; migration test passes.

### WP10 — Home: smart stack + edit extensions
- **Context smart stack** on top of `WidgetStack`: rules from time of day, audio route (headphones/BT), charging, next calendar event, travel day; light learning (local counts of which widget is scrolled to in which context); pin/skip per widget; off in battery saver except time of day; rules visible and editable.
- **Edit mode extensions** (multi-select exists): auto-arrange page by name / colour / most used with 5 s Undo; move selection into an existing folder; send selection to the other screen; select widgets too; drag the selection as one stack; select all on page.
- Split `Workspace.kt`, `WorkspaceItemCells.kt`, `HomeScreen.kt`, `HomeViewModel.kt` so state is read where used (E22); widget provider lookups off the main thread (E18).

### WP11 — Recents layout engine (`:feature:recents:layout`, pure Kotlin)
- Inputs: `RecentsSpace` (dp size, insets, screen, posture), `TaskShape` per card (picture aspect — a cover task ~9:21, an inner task near square; kind single/split2(ratio)/split3/peek), `RecentsLimits` per screen (min card height, max visible, spacing).
- Cover: carousel, focused card centred, neighbours peeking; compact 2 rows only if min height still fits. Inner: try 1–4 columns × 1–3 rows; card size from the median aspect of visible cards; score = card area × visible count; reject below min height / above max visible.
- Every theme asks the engine instead of `themeCardWidth` / `sizeScale` / `FolarkFewCards`; themes keep their look, the engine decides sizes and count.
- Settings migration: `columnsInner/columnsOuter` → max columns limit, `cardHeight` → min card height, `maxApps` stays; defaults cover 3 visible (1 + 2 peeking), inner 6.
- Pictures from `TaskPictures` decoded at the card's pixel size (via daemon batch, WP4); published every ~100 ms in batches (E14); pre-warm layout + first pictures when the hinge starts opening or the Recents gesture starts.
- Done when: unit tests both screens × postures × 1–50 cards × mixed aspects; all 11 themes look right on the phone.

### WP12 — Android 18
- Build with compileSdk 38 / Java 21 when the SDK is stable; keep targetSdk 37 until every item passed `adb shell am compat enable …` tests.
- Memory: Folark's process hosts a bound NotificationListenerService → soft memory limit while the user is in another app; overlay windows (taskbar, island) don't exempt it. → `<memory-budget>` per state in the manifest, `OnOverBudgetListener` on a background HandlerThread, fix the two `onTrimMemory` guards, free picture/video caches on ON_STOP, watch `REASON_MEMORY_LIMITER` exits.
- Haptics: PWLE for the profiles, replace `PRIMITIVE_THUD`, no `hasAmplitudeControl()` checks.
- URI grants: keep explicit flags; enable `MissingExplicitUriGrant` lint (AGP 9.5+).
- Text: remove fixed label heights (icon labels, island text) — the engine now respects real font bounds.
- Keyboard: Meta+Back / Meta+F1 reserved — none of Folark's shortcuts may use them.
- Hook: fill the Android 18 column of `HookTargets` on the first Razr Fold Android 18 build.

### WP13 — Verification
- Per WP device checklist; Robolectric run; Baseline Profile for home/drawer/Recents start (E29); energy/memory compared with WP0 baseline. Island: hole alignment on both screens in all rotations, idle frames = 0, memory within budget.

---

## 4. Dynamic Island — complete idea map

### 4.1 Where it is (position engine, `IslandPlacement`, pure Kotlin)
- Input: `CutoutGeometry` (WP1) for the display the island is on, rotation, status-bar height, user offset/scale, split layout (inner).
- **Cover (hole centred):** collapsed pill centred on the hole, height = hole + 2 × margin (default margin 6 dp), grows symmetrically left/right; expanded card centred under the hole, width min(screen − 32 dp, 420 dp).
- **Inner (hole top-right):** the hole sits at the pill's right end; the pill grows **leftwards** and down, never off the edge; expanded card right-aligned under the hole, width 420 dp, or the right pane's width in split view (it sits above the right pane; option: grow towards the centre).
- **Rotation:** follow the hole to its new edge as a vertical pill, or hide in landscape — per screen (defaults: cover hide in landscape, inner follow).
- **Fold/unfold:** state carries over; when the new display's geometry is ready the island morphs from the old place to the new hole.
- **Fit check:** the hole must be inside the pill with ≥ 2 dp all round; if the measured hole disagrees with the expected profile, fall back to a plain pill under the status bar and report it.

### 4.2 Where it shows (hosts, chosen by `OverlayWindows`)
1. **System UI host via the hook** (if the WP0 spike confirms): above keyguard, shade and System UI's own chips; best result.
2. **Accessibility overlay** (`LockAccessibilityService`): over all apps; over the lock screen if the spike confirms on this build.
3. **App overlay** (`TYPE_APPLICATION_OVERLAY`, "Display over other apps"): over apps only, not on the lock screen — System access page says so.
- One window per display, sized to the island (+ touch slop); during an expand gesture it is sized to the expanded bounds so it doesn't relayout per frame; `FLAG_NOT_TOUCH_MODAL`, touches outside pass through.
- **Idle = nothing drawn**: with no item, the window has no content and produces no frames.

### 4.3 When it shows (rules, from `SystemUiState`)
| Situation | Default |
|---|---|
| Home, apps | shown |
| Lock screen | shown, content hidden if Android's "sensitive notifications" is off; actions that open an app ask to unlock first (`requestDismissKeyguard` through a tiny trampoline activity) |
| Shade pulled down | hidden (System UI host: moves into the shade header — option) |
| Fullscreen / immersive app | calls + timers only (options: hide / keep / calls+timers) |
| Game or video fullscreen | hidden (per-app rule) |
| Front camera in use (`CameraManager.AvailabilityCallback`) | green ring around the hole; island content moves aside |
| Screen off / AOD | nothing |
| Battery saver | no idle animations, short charging animation |
| Per-app block list | hidden while that app is in front |

### 4.4 What it shows (items from `LiveHub`, WP6)
Priority (user-sortable): call > navigation > timer/stopwatch > recording > media > progress > charging > events.

1. **Calls** — caller, duration, mute, speaker, end (call-style notification actions); green dot.
2. **Navigation** — next turn icon + distance (`shortCriticalText`), ETA when expanded.
3. **Timers, stopwatch, alarms** — countdown in the pill, pause/stop/+1 min (notification actions).
4. **Media** — artwork, play/pause, skip, seek bar, output device; tint from artwork; small bars animation only while playing and visible.
5. **Progress** — downloads, uploads, deliveries, rides; Android 16 "Live updates" (promoted ongoing, ProgressStyle) shown natively.
6. **Recording** — screen or audio recorder notifications with elapsed time and stop.
7. **Charging** — plug-in animation, %, time to full; **battery low** at 20/10/5 %.
8. **Notification peek** — new message grows for ~5 s: sender, text, smart reply chips, inline reply; respects DND, muted channels, Folark's held messages.
9. **System events** (~2.5 s): ringer/silent/vibrate, DND on/off, flashlight, Bluetooth device connected (+ its battery), hotspot, VPN, screenshot taken (thumbnail, share, edit).
10. **Calendar** — "Meeting in 10 min" countdown before an event, tap opens it.
11. **Folark events** — split/peek made (with Swap/Undo), scene switched, pair schedule fired, module/daemon problem.
12. **With the hook** — camera/mic/location in use, volume and brightness levels in the island instead of System UI's panel, unlock animation on the lock screen (from `UnlockHook`).
- Not possible: other apps' clipboard (Android blocks background reads).

### 4.5 How it behaves
- **Compact** (one item), **split** (main pill + small bubble beside it for the second item), **expanded** card (long-press or tap — option), **minimal** (just a dot/ring around the hole for low-priority items).
- Tap: expand or open the app (option). Long-press: expanded with actions. Swipe left/right: switch items. Swipe up: hide this item for 10 min (option). Swipe down: open the app's notification / full card. Auto-collapse after 4 s without touch.
- Spring animations (one spec, speed option), morph between compact/split/expanded, haptics from the profile per gesture.

### 4.6 Options (Settings ▸ Island)
- On/off per screen; host preference (auto / accessibility / overlay); per-item switches and priority order; per-app allow/block list.
- Look: pure black (blends with the hole) / glass / theme colour / artwork tint; outline in dark mode; size scale; margin around the hole; corner style; animation speed.
- Position: follow the hole (default) / user offset; landscape per screen (follow / hide); split view on inner (above right pane / grow to centre).
- Lock screen: show all / hide content / off.
- Fullscreen: hide / keep / calls+timers only.
- Tap action, swipe-up hide duration, auto-collapse time, peek duration.
- Live pill: becomes an optional style; the island and the pill never run on the same screen at once.
- Store: `IslandSettings` model in `:core:model`, island DataStore (WP5), keys `island_*`, all in the settings schema with synonyms ("dynamic island", "pill", "notch", "camera").

### 4.7 Cost rules
- No own notification parsing or timers: reads `LiveHub`, ticks from `SecondTicker`/`MinuteTicker`.
- Frame rate: request 60 Hz for small updates (`Surface.setFrameRate` / view frame-rate API), panel rate only during an expand gesture (the cover can run 165 Hz).
- Artwork decoded at island size only; no allocation per frame; one window per display.
- Android 18: stays inside Folark's `<memory-budget>`; releases artwork and hides its window on `RUNNING_LOW`.

### 4.8 Tests
- `IslandPlacement` unit tests: both screens × 4 rotations × split/no split × user offset.
- Item merge/priority/expiry tests in `LiveHub`.
- Device checklist: hole inside the pill on both screens, fold/unfold during a call and during media, lock screen secure + swipe, shade, fullscreen video, front camera, battery saver, idle frames = 0 (`dumpsys gfxinfo`).

---

## 5. Smarter and cheaper — summary of what changes
- 4 media watchers → 1 (`MediaHub`).
- `RootGrants` 60 s loop → grants at boot by the module.
- Magisk watchdog every 60 s forever → back-off + System UI pid check.
- `app_process` per Recents open + `su` per command → one root daemon with batch calls.
- Recents pictures decoded at card size; pre-warm on hinge/gesture; batched publishing.
- Two overlay hosts + island → one `OverlayWindows`.
- Cutout logic in two places → one `CutoutGeometry`.
- One settings file → stores per feature; no full-model rebuild per change.
- Two folder models → one Room model.
- `onTrimMemory` fixes + memory budgets (Android 18).
- Hook: libxposed API 102 (module updates without System UI restart), per-version target table, self-test.

## 6. Open questions for the user (ask when the WP starts)
- WP0: OK to commit the 216 changed files as the base? Which branch is the real one (`main` vs `master` vs `folark-work`)?
- WP4: move to `/system/priv-app`? (more permissions without root, but a bigger system change)
- WP7: island and live pill — replace the pill by default on screens with a hole?
- WP9: home folders linked across cover and inner by default, or separate?
