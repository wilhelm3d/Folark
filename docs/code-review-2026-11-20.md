# Folark code review — 20 November 2026

Review of the working tree at `2.2.6` (versionCode 226, uncommitted on top of `43707e8c`), aimed at
Android 17 / SDK 37 and at cost per interaction rather than features.

**Scope.** All 457 Kotlin files were listed and sized; the hot paths were read in full: launcher
app source and icon pipeline, home layout persistence and its Room DAO, the home/recents view
models, the new `quickstep` package (gesture monitor + WM Shell transition), `LauncherActivity`,
the manifest, the R8 rules and the build convention plugins. Nothing was changed and nothing was
built: the findings below are from reading, not from a profile or a running build.

**How to read the priority.** P1 = measurable cost on a common interaction (cold start, drawer
scroll, fold, gesture) or a defect visible to the user. P2 = real but bounded. P3 = hygiene.

---

## The eight things worth doing first

| # | Finding | Where | Why it matters | Effort |
|---|---------|-------|----------------|--------|
| 1 | Every icon fetch does a Binder call to find its own `ActivityInfo` | `LauncherAppsSource.kt:592` | Hundreds of IPC round-trips per drawer scroll / cold start | M |
| 2 | High-churn counters share the settings DataStore, so every write re-parses ~hundreds of keys twice | `SettingsRepository.kt:88-112`, `AppUsageRepository.kt:106` | Wasted main-thread-adjacent work on every app launch and notification | M |
| 3 | Pinned-shortcut resolution suspends inside the home `combine` | `HomeViewModel.kt:197-207` | A slow/failing shortcut resolve stalls the whole home state | S |
| 4 | Frame loop allocates a `SurfaceControl.Transaction` per frame | `RecentsTransition.kt:138,252` | Native handle churn + GC during the one animation that must not stutter | S |
| 5 | Late shell answer always reports "went home" | `RecentsTransition.kt:134` | Wrong recents/back-to-app hand-off when the shell is slow | S |
| 6 | Batch operations loop one transaction/UPDATE per row | `HomeLayoutRepository.kt:116,194-203` | Multi-page drag/reflow = dozens of commits and fsyncs | S |
| 7 | O(n²) card de-duplication that allocates per card | `RecentsViewModel.kt:207,269` | Recents open cost grows with open-task count; dead duplicate resolver | S |
| 8 | Fold/unlock reads the store from disk on the main thread; a second permanent collector duplicates one | `LauncherActivity.kt:124,179,207,237` | 1–3 DataStore reads in the frame that starts the fold animation | S |

---

## 1. Data and IPC

### 1.1 `loadIcon` re-queries the package manager for an `ActivityInfo` it may already have — **P1**

`core/data/src/main/kotlin/org/arkikeskus/launcher/data/LauncherAppsSource.kt:592`

```kotlin
val info = launcherApps.getActivityList(appItem.packageName, appItem.user)
    .firstOrNull { it.componentName.className == appItem.className }
    ?: return@catching null
```

`loadIcon` runs once per `IconRequest`, from `AppIconFetcher` (`Dispatchers.Default`). The file's
own comment at `appColors` notes that an icon is *"drawn at several sizes (each a separate fetch)"*.
So a drawer with ~60 visible icons costs dozens to a couple of hundred cross-process
`getActivityList` calls, each returning a full `List<LauncherActivityInfo>` that is then filtered to
one element — during the exact window where the launcher must hit 120 Hz.

`queryApps()` (`:262-279`) has already paid for this data once per scan. Fix:

- Keep an `LruCache<String, LauncherActivityInfo>` (or plain `ConcurrentHashMap`) keyed by
  `"$packageName#${user.hashCode()}@${applicationInfo.sourceDir.hashCode()}"` — the same key shape
  `colorKey()` already uses, so an update invalidates it for free.
- Populate it in `queryApps()` while the list is in hand, and drop a key on
  `onPackageChanged`/`onPackageRemoved` (`packageEvent` already funnels every case).
- `loadIcon` then falls back to the Binder call only on a miss.

Expected effect: one Binder call per *icon version*, not per fetch or per size.

### 1.2 The settings store is also the counters store — **P1**

`core/data/src/main/kotlin/org/arkikeskus/launcher/data/SettingsRepository.kt:88-112`,
`AppUsageRepository.kt:106`

`settings(screen)` maps **every** `dataStore.data` emission through `settingsFor()`, which reads a
few hundred keys (`readSettings`), memoised on the *identity* of the `Preferences` object. A
`Preferences` instance changes on every write to the file, so any unrelated write — an app-usage
count, a held notification — rebuilds `LauncherSettings` once per screen and once per collector.
`distinctUntilChanged()` (line 111) suppresses the *emission*; it does not avoid the *work*.

The comment at line 108-110 shows this was known; the fix is structural: give the churny keys
(`APP_USAGE`, held notifications, badge state) their own `preferencesDataStore` file, so the settings
file only changes when settings change. Second best: map over `p.asMap().keys` and short-circuit with
a hash of the settings-relevant keys before calling `readSettings`.

### 1.3 Shortcut resolution inside the home state transform — **P1**

`feature/home/src/main/kotlin/org/arkikeskus/launcher/feature/home/HomeViewModel.kt:197-207`

```kotlin
if (!shortcutCache.containsKey(k)) {
    withContext(Dispatchers.IO) {
        AppShortcuts.resolve(...) { icon -> ... }
    }?.let { shortcutCache[k] = it }
}
```

This runs inside the `combine` that builds `HomeUiState`. Any emission — a dock edit, an app
install, a layout change — walks every row and suspends on a Binder resolve for every shortcut
whose resolve previously failed (a removed shortcut is retried forever). While it suspends, the
home screen keeps the old state, including an outdated dock/page count.

Fix: resolve shortcuts in their own flow, keyed by
`rows.filter { it.isShortcut }.map { shortcutKey(it) }.distinctUntilChanged()`; cache misses with a
timestamp (like `RecentsViewModel.noPicture`) so a genuinely dead shortcut is not retried on every
emission. The combine then reads only the cache, synchronously.

### 1.4 `queryApps()` sorting and per-scan `PackageManager` probe — **P3**

`LauncherAppsSource.kt:262-279` — `sortedBy { it.label.lowercase() }` allocates a lower-cased copy
of every label on every scan (installs, profile changes, every unlock storm). `sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })`
allocates nothing. Same file, line ~292: `getPackageInfo("com.motorola.smartmode")` runs on every
scan; hoist it to a `lazy`/`@Volatile` probed once per process (the package cannot appear without a
`packageAdditions` event).

---

## 2. Compose and the activity

### 2.1 Main-thread store reads on fold and unlock — **P1**

`app/src/main/kotlin/org/arkikeskus/launcher/LauncherActivity.kt:179,207,237`

```kotlin
val target = settingsRepository.settings(foldState.screenType).first()
```

`first()` on a cold `settings()` flow performs a DataStore read (disk I/O on first access, then the
in-memory snapshot) from a `LaunchedEffect` on the main dispatcher. It happens at the start of every
fold transition (line 179 and 207) and every unlock reveal (237) — the frames where the app has the
least budget. The same profile is already collected at line 131 (`settings`) and line 159
(`innerSettings`). Use those values, or `remember(screenType) { ... }` with the collected state, and
fall back to `.first()` only when the collected value is still the default.

Related: line 124 starts a permanent `lifecycleScope` collector on the whole INNER settings flow
just to mirror one boolean (`motion.unlockSystemHook`). `SettingsRepository.keyFlow()` exists for
exactly this and costs one key parse instead of a full `readSettings`.

### 2.2 Three separate `hiltViewModel` collections in one composition — **P3**

`LauncherActivity.kt:293-295`: `hiltViewModel<LauncherShellViewModel>()` is called three times and
each property is collected separately. The VM instance is shared, so this is cheap, but it creates
three recomposition scopes and three `State` reads; one `val shellVm = hiltViewModel<...>()` plus a
single combined state (or one `collectAsStateWithLifecycle` on a `data class` state) is simpler and
recomposes once.

### 2.3 Dark-mode staleness in the home state — **P2**

`feature/home/.../HomeViewModel.kt:185`

```kotlin
val dark = (context.resources.configuration.uiMode and UI_MODE_NIGHT_MASK) == UI_MODE_NIGHT_YES
```

`LauncherActivity` declares `uiMode` in `android:configChanges`, so the activity is **not** recreated
when the theme flips; and `uiMode` is not an input of the `combine`, so `uiState` does not rebuild.
Pinned shortcut icons resolved with a themed style keep the previous polarity until some unrelated
emission happens. Pass the current `isSystemInDarkTheme()`/`LocalConfiguration` value in as a
`StateFlow` input of the combine instead of reading the context inside it.

---

## 3. Room and the layout repository

### 3.1 `restoreAll` opens one transaction per row — **P2**

`core/data/src/main/kotlin/org/arkikeskus/launcher/data/HomeLayoutRepository.kt:116`

```kotlin
suspend fun restoreAll(rows: List<HomeItemEntity>, columns: Int, gridRows: Int) {
    for (row in rows) restore(row, columns, gridRows)
}
```

`restore()` calls `db.withTransaction` itself, so undoing a multi-select removal commits once per
row. Each commit is an fsync; on a 40-app undo this is 40 of them. Wrap the loop in one
`db.withTransaction` (Room nests transactions as savepoints, so `restore()` can stay as is) or add a
`restoreMany` that plans all placements from one container read.

### 3.2 `reflow` writes twice per row — **P2**

`HomeLayoutRepository.kt:194-203`

```kotlin
items.forEachIndexed { i, row -> dao.moveById(row.id, HOME, -1, -(i + 1), -1) }
items.zip(plan).forEach { (row, p) -> dao.moveById(p.id, HOME, p.page, p.cellX, p.cellY) ... }
```

The negative-page trick exists to dodge the unique `(containerId, page, cellX, cellY)` index, which
is correct, but it doubles the statement count and re-prepares `moveById` 2N times. Options:
a single `@Update suspend fun updateAll(items: List<HomeItemEntity>)` (Room prepares the statement
once and runs the list in one transaction), or an `UPDATE ... SET page = CASE id WHEN ... END`
query. The rest of the file (`swap`, `push`, `moveRow`) uses the same pattern at lines 482-519,
559-560, 665-678 — one batch helper would remove all of them.

### 3.3 Also worth a look

- `moveAllToPage` (line ~122) reloads the whole container **per app** (`dao.getContainer` inside the
  loop) — O(n²) row reads for a multi-select "move to page".
- `copyHomeLayout` inserts row by row (line ~175+). `dao.insertAll` inside the existing transaction
  would be one prepared statement for the home rows and one for folder children.

---

## 4. Folark Recents (new `quickstep` package)

### 4.1 One `SurfaceControl.Transaction` per animation frame — **P2**

`app/src/main/kotlin/org/arkikeskus/launcher/quickstep/RecentsTransition.kt:250-258` (also `:138`)

```kotlin
val t = SurfaceControl.Transaction()
t.setScale(...); t.setPosition(...); t.setAlpha(...); ...
t.apply()
```

`finishTo()` posts this every `FRAME_MS = 8` (~125 Hz) for `END_MS = 260`, and `drag()` calls it on
every `ACTION_MOVE`. Each `Transaction` is a native object with a finaliser; this is allocation and
GC pressure on the gesture thread at the worst possible moment. Use one transaction for the gesture
(create in `start()`, `apply()` per frame, `close()` in `release()`); on API 31+ also
`setEarlyWakeup()` once per gesture so the frame is not paced twice by the shell.

### 4.2 A late shell answer always reports "home" — **P2, user-visible**

`RecentsTransition.kt:130-136`

```kotlin
private fun onAnimationStart(controller: IBinder?, apps: Array<Any?>?) {
    if (finished) {
        // Too late (the fallback already ran)
        controller?.let { finishCall(it, toHome = true) }
        return
    }
```

`finished` is set by `noAnswer` after 600 ms, after which the fallback already did the right thing
(`runFallback(how)`). But the late path tells the shell `toHome = true` unconditionally, so a
swipe that ended as *back to app* or *recents* is reported to WM Shell as the app having been
closed — the app gets the "user left" hint (`finishCall` writes it twice) and the shell may finish
the transition as if going home. Remember the end that ran (`lastEnd`) and pass
`toHome = lastEnd != End.BACK_TO_APP`, exactly as `finishTo()` does.

### 4.3 Pilfer failure is swallowed but the classifier keeps going — **P2**

`app/src/main/kotlin/org/arkikeskus/launcher/quickstep/SwipeGestures.kt:94-99`

```kotlin
private fun pilfer() {
    catching { monitor?.let { ... "pilferPointers" ... } }
        .onFailure { Log.w(TAG, "can't take the touch from the app", it) }
}
```

If `pilferPointers()` throws, the app under the finger still receives the stream, but the classifier
remains pilfered and will deliver `HOME`/`RECENTS` on `ACTION_UP` — the swipe both scrolls the app
and opens Recents. Make `pilfer()` return `Boolean` and `classifier.cancel()` on failure (with the
existing `CANCEL` path, which just ends the live transition).

### 4.4 `stop()` can leave the gesture thread dead while `monitor` is live — **P3**

`SwipeGestures.kt:66-73`: `stop()` posts `close()` and `thread.quitSafely()`; the thread is created
in the constructor. `QuickstepService` creates a new instance per bind, so today this is safe, but a
double `stop()` (onUnbind then onDestroy — both are wired) posts to a quit looper, and any future
reuse of the instance gives a `monitor` that is open with no receiver. Create the `HandlerThread` in
`start()` and guard with a `stopped` flag; it also removes the thread entirely while System UI is
not bound.

### 4.5 Hardcoded binder transaction codes are the most brittle code in the repo — **P2, by design**

`RecentsTransition.kt` (`START_RECENTS_TRANSITION = 6`, `FINISH = 2`,
`RUNNER_ON_ANIMATION_START = 3`) and the `QuickStepContract` flag constants in `SwipeGestures.kt`
were read out of *this phone's* `Launcher3QuickStep`. A Play system update can change either without
touching Folark. The code already fails soft (`catching`, `noAnswer`, fallback), which is the right
posture. Two cheap hardening steps: (a) log the build fingerprint/`ro.build.version.incremental`
once at `onCreate` so a future break is identifiable from a bug report, and (b) add a startup
self-check that the runner callbacks line up (call `transact` and treat a `TransactionTooLarge`/
`SecurityException` as "disable live mode for this process" instead of retrying per gesture).

### 4.6 Recents view model details — **P2/P3**

- Line 207: `if (partner.taskId in cards.flatMap { c -> c.tasks.map { it.taskId } }) continue` runs
  inside the per-task loop → O(n²) list+map allocation on every Recents open. Keep a `HashSet<Int>`
  of added task ids next to `cards`.
- Line 269: `private fun appFor(task, apps)` does a linear `firstOrNull` scan and is **unused** — the
  map-based local `appFor` at line 194 shadows it. Deleting it avoids someone reintroducing the O(n)
  lookup; a `detekt` run would have flagged it.
- `closeAll()` (line ~355) removes cards from the UI before the shell/root call, and if both fail
  nothing is restored and no message is shown. Re-read (`refresh()`) on failure, or surface the
  failure once.

---

## 5. Build, size, and process

- **`packaging.jniLibs.keepDebugSymbols += "**/*.so"`** (`app/build.gradle.kts`) is deliberate
  (byte-identical F-Droid output) — keep it, but note it means native symbol size in the APK is not
  a regression signal; the release APK is currently 5.6 MB, which is healthy for this feature set.
- **Debug builds run R8** and are not debuggable unless `-Pfolark.plainDebug` is passed. Documented
  in the file; worth repeating in the README so nobody spends an hour attaching a debugger.
- **No static analysis gate.** `build-logic` runs string checks and the settings-index generator
  before every build, but there is no `detekt`/`ktlint`. The dead `appFor` above, plus 45
  `@Suppress` sites, are the kind of thing a ratchet (new issues only) catches for free. Adding
  `detekt` with a baseline is a small, contained build change — the only new dependency this review
  would suggest.
- **God files:** `ThemingSettings.kt` 1149 lines, `NotificationDotListenerService.kt` 1108,
  `WidgetPickerScreen.kt` 1079, `AppTaskbar.kt` 939. They are cohesive but hard to review and slow
  to compile incrementally; splitting each `XSettings.kt` into `XSettingsScreen.kt` +
  `XSettingsRows.kt` follows the pattern already used by `Workspace*` and `Recents*`.
- **Build toolchain:** `AGP 9.6.0-alpha03` on `configuration-cache` with Kotlin 2.4.0 and KSP
  `2.3.9`. It builds today (artifacts from 17/19 Nov), but an alpha AGP plus a KSP whose prefix does
  not match the Kotlin version is the first thing to suspect when a clean build or a CI machine
  behaves differently. Pin a stable AGP before the next release tag.

---

## 6. Android 17 / SDK 37 checklist

- `compileSdk = targetSdk = 37`, `minSdk = 30`, Java 21 — consistent across application and library
  conventions (`build-logic/.../AndroidApplicationConventionPlugin.kt`).
- Edge-to-edge: `enableEdgeToEdge()` plus enforced edge-to-edge at target 37 — handled; the
  `SplashScreen` install has no `setKeepOnScreenCondition`, so a cold start shows the splash until
  the first composition. That is the right trade for a launcher (no empty home flash); no change
  needed.
- `configChanges` lists `keyboard|keyboardHidden|navigation|orientation|screenSize|screenLayout|smallestScreenSize|density|uiMode` on `LauncherActivity` but adds `fontScale` only on
  `SplitPickerActivity`. Either add `fontScale` to the launcher (the theme already scales text from
  settings, and a system font-scale change currently recreates home) or remove it from the picker.
  Recreation in the middle of a split setup is the worse of the two.
- `android:screenOrientation="portrait"` is a no-op on large screens since Android 16 (acknowledged
  in the manifest comment). Since the home grid is fixed at 6 rows, consider `resizeableActivity="false"`
  for the launcher only if split-screen-from-Recents misfires; otherwise leave as is.
- New-in-17 surfaces used here — `MONITOR_INPUT`, `START_TASKS_FROM_RECENTS`,
  `MANAGE_ACTIVITY_TASKS`, `CONTROL_REMOTE_APP_TRANSITION_ANIMATIONS`, the quickstep service — are
  all requested with `tools:ignore="ProtectedPermissions"` and are only granted to a system app. The
  runtime degradation without the Magisk module is correct (service is never bound).
- `SCHEDULE_EXACT_ALARM`: checked — `PairScheduler.kt:197-200` gates `setExactAndAllowWhileIdle`
  on `canScheduleExactAlarms()` and uses `setWindow(..., 10 * 60_000L, ...)` otherwise. Correct, no
  change needed.

---

## 7. What is already good (do not "fix" these)

- `catching {}` + `Result` at every system boundary in `LauncherAppsSource` and the quickstep code:
  correct posture for a process that is the device HOME.
- `AppIconFetcher`: rasterise once, `HARDWARE` bitmap, `RGB_565` when opaque, recycle the drawing
  copy immediately — this is the right set of icon decisions, and well documented.
- `RecentsViewModel`: byte-budgeted `LruCache` (`allocationByteCount`), `inSampleSize` decoding,
  `onTrimMemory` halving vs. evicting — better than most launchers.
- `AppRepositoryImpl.allApps`: a single eagerly shared scan with a written rationale; the duplicate
  Binder scans it removed are exactly the class of bug finding 1.1 is about.
- `SwipeClassifier` / `GestureMotion`: pure Kotlin, unit-tested, no Android types — the reason the
  gesture thresholds are reviewable at all.
- Manifest and R8 comments explain *why* each protected permission and keep rule exists. Keep that
  habit; it is what makes a system-integrated app maintainable.

---

## 8. Suggested order of work

1. Icon `ActivityInfo` cache (1.1) — biggest measurable win, contained in one file.
2. Shortcut resolution out of the combine (1.3) + fold/unlock store reads (2.1) — home responsiveness.
3. `SurfaceControl.Transaction` reuse (4.1) + late-answer end (4.2) — gesture correctness and smoothness.
4. Batch DAO writes (3.1, 3.2) — edit-mode latency.
5. Separate counters DataStore (1.2) — removes standing background cost.
6. Recents O(n²) + dead code (4.6), pilfer failure (4.3), dark-mode input (2.3).
7. `detekt` with a baseline, then the god-file splits.

## 9. How to verify (not run for this review)

```bash
./gradlew :app:compileDebugKotlin          # typecheck the touched modules
./gradlew :app:testDebugUnitTest           # 476 @Test methods across the modules
./gradlew :app:lintDebug                   # manifest/permission regressions
./gradlew :app:assembleDebug -Pfolark.plainDebug   # if you need a debuggable APK
```

On-device checks that matter for these findings: cold start to first frame with a full drawer,
one drawer scroll at 120 Hz (`dumpsys gfxinfo org.arkikeskus.launcher`), a 40-app multi-select undo,
and a swipe-up-and-hold from an app with the shell answering slowly (airplane-mode toggle is not
enough — force-stop System UI's shell via a reboot into a cold shell).

---

# Status: 20 November, after the fix pass

Every finding in sections 1–4 that could be fixed without a device or a refactor was fixed, then
the whole project was compiled, unit-tested and linted:

```
./gradlew :app:compileDebugKotlin testDebugUnitTest   # BUILD SUCCESSFUL, all tests pass
./gradlew :app:lintDebug                             # BUILD SUCCESSFUL (was 4 errors)
```

## 10. What was fixed

| # | Change | Where |
|---|--------|-------|
| 1.1 | `ActivityInfo` LRU (512) filled by the app scan; `loadIcon` reads it instead of calling `getActivityList` per fetch. Invalidated per package on add/change/remove/unavailable. | `LauncherAppsSource.kt` |
| 1.2 | `SettingsMemo` now compares the store snapshot key by key and reuses the built settings when only counter keys (`app_usage`, `people_held_notifications`) changed — no more full re-parse per launch/notification. | `SettingsRepository.kt` |
| 1.3 | Shortcut resolution moved to its own flow (screen + dark + layout + settings + a reload tick), publishing each result as it lands. Failures are cached for 60 s instead of retried on every emission; a package event re-resolves its rows. | `HomeViewModel.kt` |
| 1.4 | Labels sorted with `String.CASE_INSENSITIVE_ORDER` (no lower-cased copy per app per scan); the Smart Rules probe is cached per process instead of run on every scan. | `LauncherAppsSource.kt` |
| 2.1 | Both display profiles are collected for the activity's lifetime; the three `.first()` store reads inside fold/unlock effects are gone. `unlockSync` watches one key instead of the whole profile. | `LauncherActivity.kt`, `SettingsRepository.kt` |
| 2.2 | One `LauncherShellViewModel` lookup per composition. | `LauncherActivity.kt` |
| 2.3 | `dark` is a `StateFlow` fed by `ComponentCallbacks2.onConfigurationChanged`, so a theme flip re-themes shortcut icons (and `uiMode` in `configChanges` no longer leaves them stale). | `HomeViewModel.kt` |
| 3.1 | `restoreAll` = one transaction, one container read, one `insertAll`. | `HomeLayoutRepository.kt` |
| 3.2 | `reflow` = two batch `@Update` calls instead of 2N; `moveAllToPage` reads the container once; `copyHomeLayout` inserts in one batch. | `HomeLayoutRepository.kt`, `HomeItemDao.kt` |
| 4.1 | One `SurfaceControl.Transaction` per gesture, `close()`d in `release()`; per-frame `apply()` reuses it. | `RecentsTransition.kt` |
| 4.2 | A late shell answer reports `lastEnd` (home / recents / back-to-app) instead of always `toHome = true`. | `RecentsTransition.kt` |
| 4.3 | `pilfer()` returns success; on failure the classifier is cancelled, so the swipe cannot both scroll the app and open home. | `SwipeGestures.kt` |
| 4.4 | `start()`/`stop()` are idempotent and post nothing to a quitting thread. | `SwipeGestures.kt` |
| 4.6 | O(n²) card de-duplication → a `HashSet`; dead `appFor` removed; `closeAll` refreshes when nothing was actually closed; `togglePin` uses an atomic `update`. | `RecentsViewModel.kt` |
| 5 | `fontScale` added to the launcher's and settings' `configChanges` (the picker already had it). | `AndroidManifest.xml` |
| lint | API 34/33 calls guarded (`setPendingIntentCreatorBackgroundActivityStartMode`, `setScale`/`setPosition`), the launcher's PendingIntent bit combination is a documented `@SuppressLint("WrongConstant")`. 4 errors → 0. | `RecentsTransition.kt` |

Found in the deeper pass and fixed too:

- **The Quickstep unit tests had never compiled**: `GestureMotionTest` used `assertThat(x).named(...)`, which is not Truth API. Rewritten to `assertWithMessage(...).that(...)`; the app test source set now builds and all 8 of its tests run.
- `NotificationDotListenerService.holdForBatch` built a full `PersonEntry` for every posted notification even with batching off (a no-op answer otherwise). Short-circuited.
- `RootShell` kept a screenshot-sized output buffer for the life of the process; buffers over 4 MiB are now released after the command.
- `WidgetPickerScreen`'s sibling `rememberLauncherIconBitmap` (Settings) and the media mixer's per-session app icon decoded bitmaps on the composition thread; both moved to `Dispatchers.IO` with a one-frame placeholder.
- `QuickstepService.onSystemUiState` ignored `displayId`; flags from another display could switch the gestures off on a foldable.
- `AppDrawerViewModel`'s "most used" ordering called `lowercase()` once per comparison; it uses a case-insensitive comparator.

## 11. Deeper pass — second round

The findings left open in the first pass were taken next: four code changes and two file splits.
What is still open is listed at the end.

| # | Change | Where |
|---|--------|-------|
| 1 | Badges and the most-used row left `AppDrawerUiState` and became their own `StateFlow`s (the usage ranking is fed the list the drawer currently shows), so a notification or an app launch no longer rebuilds the ~80-field state and recomposes every drawer consumer. The badge map is not read in `AppDrawerScreen` at all: it is handed down as a `DrawerBadges` holder and looked up at the icon that draws the count (`AppListRow`, the grid cell, `FrequentAppIcon`, `FolderApp`, and the folder tile for its sum), so a notification recomposes those icon scopes and nothing above them. | `AppDrawerViewModel.kt`, `AppDrawerScreen.kt`, `DrawerItems.kt`, `DrawerAppList.kt`, `DrawerFolderEditor.kt` |
| 2 | The service logs `Build.FINGERPRINT` and `VERSION.INCREMENTAL` once at `onCreate`. A `SecurityException` or `TransactionTooLargeException` from a transition call turns live mode off for the process (`RecentsTransition.liveMode`), and `SwipeGestures` then does only the plain action — no failing binder call per gesture. | `QuickstepService.kt`, `RecentsTransition.kt`, `SwipeGestures.kt` |
| 3 | `ShapedIconDrawable` recycles the previous size's bitmap (and clears the shader that points at it) when its bounds change, instead of leaving ~113 KB per size variant to the GC. | `IconShapes.kt` |
| 4 | `RootShell.Lane` has two locks now: one serialises commands, one guards the session. `close()` no longer waits behind a slow command — it ends the shell, and with it the command — and the idle timer is cancelled before a command so it cannot fire mid-command. | `RootShell.kt` |
| 5 | `ThemingSettings.kt` 1149 → 575 lines plus `ThemingRows.kt` 598; `WidgetPickerScreen.kt` 1079 → 354 plus `WidgetGallery.kt` 745. Only visibility widened where the two files share a helper, and imports were pruned per file. | `feature/settings`, `feature/home/widgets` |

Still open, and why:

- ~~`NotificationDotListenerService.kt` (1112) and `AppTaskbar.kt` (939)~~ and ~~no static-analysis
  gate~~ are both done in §13: the files are split without changing what they do, and `detekt` now
  runs with a baseline.
- Lint warnings are unchanged from the first pass: reviewed, none actionable.
## 12. What is still not verified

No APK was installed and nothing was driven on the device: the icon cache, the shortcut flow, the
fold/unlock path, the batched layout writes and the gesture changes are compile- and test-verified
only. Before trusting them, check on the phone: a full drawer scroll (no icon flicker, and icons
still update after an app update), fold/unfold with a live-hinge transition, a 20+ app multi-select
undo, a swipe up from an app ending as back-to-app, and one theme flip while home is open.

The second round adds: badge counts and the most-used row in the drawer (open it with a notification
pending, and again after using an app), the drawer and settings tiles after a theme or icon-shape
change (the recycled icon raster), a Settings ▸ Root command fired while a screenshot job is running,
and a swipe up after the shell has refused the interface (live mode should stay off for the process,
with the plain action still working). The file splits only move code between files, so the compiled build covers them.

## 13. Third pass — the two god files, and a static-analysis gate

### 13.1 The splits

Both files were split by moving cohesive groups of members into sibling files as extension
functions on the same class. Nothing was redesigned: every piece of mutable state stays in the class
that owned it, so a move cannot change behaviour. That also means the compiled build covers them —
there is still no device run.

| Before | After | What moved |
|--------|-------|------------|
| `NotificationDotListenerService.kt` **1112** | **531** | `NotificationSnapshotBuild.kt` 234: the `Snapshot` holder, `buildSnapshot`, and the heads-up / badge / icon filters plus `isHiddenChannel` and `channelName`. `NotificationPeople.kt` 205: `personEntry`, `appEntry`, `appLabel`, `replyAction`, `isOwnMessage`, the mail-client query. `NotificationLive.kt` 93: `buildLive`, `liveEntry`, `liveActions` and the live order. `NotificationHeld.kt` 65: the batch ledger — save, flush, hold, prune. `NotificationIconColor.kt` 59: `IconColorCache`, the icon-colour decode and its per-version cache, now a small class instead of three members on the service. |
| `AppTaskbar.kt` **939** | **623** | `AppTaskbarStart.kt` 238: `start()`/`stop()` — the Hilt entry point, the settings → `TaskbarSetup` flow, the screen receiver and the notification/live/icon collectors. `AppTaskbarWindows.kt` 133: adding and removing windows, the 1 px inset probe, the accent and bottom inset, `dp`/`dpf`, prefs. `AppTaskbarIconLoad.kt` 50: preloading, setting and resetting an icon. |

Visibility went from `private` to `internal` only where two files now share a member: the
scheduler's `handler`/`scope` and the held map, three companion constants that the extension files
need, the app-label cache, and a handful of setters (`batchEnabled`, `settingsReady`, `connected`).
The class doc of the service now names the five files and what each owns.

### 13.2 detekt

detekt **2.0.0-alpha.6** is on the root project (built against Kotlin 2.4, the version this project
compiles with), and one `detekt` task covers every module's `src/main` and `src/test`, Kotlin and
Java:

```bash
./gradlew detekt                 # the gate (also part of the root `check`)
./gradlew detektBaseline         # re-record after fixing a batch, shrinking the baseline
```

`config/detekt/detekt.yml` is the generated default configuration, then tuned so the gate only
reports what this codebase does *not* do everywhere. The first run on pure defaults recorded **490**
findings, 352 of them from three size/complexity counters alone (`LongMethod` 152,
`CyclomaticComplexMethod` 148, `ComplexCondition` 52) — a rule set that would fail any new Compose
screen for the shape every screen here already has. So:

| Off, because the tree does it deliberately | Why |
|---|---|
| `LongMethod` (152 sites at 60 lines) | a Compose screen or one gesture handler is routinely this long |
| `CyclomaticComplexMethod` (148 at 14) | gesture, visibility and settings code branches by nature |
| `LoopWithTooManyJumpStatements` (24) | scans use break, continue and a guard together |
| `MatchingDeclarationName` (30) | a file groups a feature's classes, so the first rarely matches the file name |
| `TooGenericExceptionCaught`, `SwallowedException` (8 + 8) | `catching {}` at every system boundary is the posture §7 praises |

Scoped instead of off: `UnusedParameter` stays on with `ignoreAnnotated: ['Composable']`, so the
Compose uniform-parameter convention is exempt and nothing else is. Against the tree it then named
eight genuinely dead parameters: the `w` argument of `GestureMotion.drag`/`back`, the `screenType` of
`HomeLayoutRepository.removeFromWidgetStack`, the `firstOnRight` of `SplitCoordinator.pickerNatively`,
the `info` of `WidgetPreviewContainer.render`, `loadPicture`'s `context`, and the `s`/`controls` of
`AppTaskbar.barButton`/`mediaIconView` — all removed rather than baselined.

Relaxed instead of off: `ComplexCondition` 3 → 8 terms (still flags a condition nobody can read),
`VariableNaming` accepts `CONSTANT_STYLE` for `val`s, `WildcardImport` allows the Compose/flow/data
groups used across the tree, `TooManyFunctions` 40 per file/class/object (the Settings repositories
are many small partials by design), `LongParameterList` 8/10, `MaxLineLength`, `MagicNumber` and
`ReturnCount` off, `FunctionNaming` ignores `@Composable`.

With that, the baseline is **20** entries — the genuine outliers (`LargeClass` 2, `TooManyFunctions`
in ten classes over 40 functions, and a handful of one-offs) — so a new file starts clean.

Checked both directions with throwaway probe files in `:app` (removed again):

- a new file written in house style — a long `@Composable`, a 20-branch `when`, an eight-term
  condition, a loop with three jumps, magic numbers, Compose wildcard imports, a second class named
  differently from the file and `catching {}` — passed, and so did a `@Composable` that does not read
  one of its parameters;
- the same dead parameter in a plain helper (`probePlain`) failed the gate with `UnusedParameter`;
- a file with real defects failed (`FunctionOnlyReturningConstant` on a dead private function).

**Limit, stated plainly:** run from the root project, detekt has no classpath, so rules that require
type resolution do not run at all — including `UnusedPrivateFunction`, `UnusedPrivateProperty` and
`UnsafeCast`, i.e. exactly the dead-code class of finding this review made by hand. Catching those
needs detekt applied to each module (whose variant tasks carry the classpath) or a custom task given
one; that is a heavier, slower setup than this gate, so it is left as a follow-up rather than
pretended to be covered.

