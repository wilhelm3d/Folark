# Folark — notes for Claude Code

Folark (package `org.arkikeskus.launcher`) is a launcher, Recents, taskbar and split-screen tool made only for the **Motorola Razr Fold on Android 17**, to be kept working on **Android 18 (API 38)**. It ships three parts: the app, a **Vector (Xposed) module** (`:hook`, runs in System UI and Motorola's launcher) and a **Magisk module** ("folark-recents", today in `C:\Users\wilhe\folark-recents-module`, moving into `magisk/`).

## Start here
- **The rebuild plan is `docs/rebuild/PLAN.md`.** Read it fully before changing code. It has the code map (what exists, where), the work packages WP0–WP13 in order, the Dynamic Island idea map (§4) and the open questions (§6).
- Work one WP at a time, in order. At the start of a WP, ask the user the open questions that belong to it.
- Background docs: `docs/android17-update-dump-2026-11-19.md`, `docs/system-apps-analysis-2026-11-19.md`, `docs/code-review-2026-11-20.md`, `docs/energy-efficiency-report.md`, `docs/cross-surface-drag.md`, and `CHANGELOG.md`.

## Rules
- **Ask before every commit and every push.** Branch first; never commit on `main`/`master` directly. One WP = one branch off `rebuild/3.0` = one PR.
- Never commit or print: `folark-release.jks`, `keystore.properties`, `local.properties`. Leave `.artifacts/`, `.agent/`, `gemini/`, `gemini_txt/` alone.
- Folark is English-only. Every new string goes in `values/strings.xml` and must pass `checkStrings`.
- Settings: every new setting goes into the settings model, its repository, the Settings UI and the settings search index (`generateSettingsIndex` regenerates it). No setting without a place in Settings.
- Style as in the repo: KDoc on every class and function saying *why*; `catching {}` (from `:core:model`) instead of `runCatching`; fixed choices as `StoredChoice` enums; models `@Immutable`.
- Efficiency: nothing allocates per frame; nothing runs while its surface is hidden or the screen is off; flows are lifecycle-aware; the Vector module runs inside System UI, so its cost is the whole phone's — no blocking, no per-frame reflection, no logging on hot paths.
- Fold/unfold swaps displays **without** recreating the activity: never cache display size, insets or the camera cutout per view; key them on the current insets/display.
- Camera holes: cover = centred at the top, inner = top-right corner. Always measure them (cutout path bounds), never hard-code.
- Root commands are fixed text built from Folark's own values; nothing a user types ever reaches a root shell.

## Build and check (Windows; Git Bash or PowerShell)
- `./gradlew assembleDebug` (PowerShell: `.\gradlew.bat assembleDebug`) — must end with 0 errors and 0 warnings.
- `./gradlew testDebugUnitTest` — JVM tests must stay green.
- `checkStrings` runs before every module's preBuild; `generateSettingsIndex` before `:feature:settings` preBuild (plugin `arkikeskus.repo.checks` in `build-logic`).
- Release build signs with `keystore.properties` when present, else the debug key.
- Each WP ends with a short **device checklist for the user**: cover and inner screen, fold/unfold in the middle of an action, lock screen, battery saver, and without root / without the module.

## Module map
`:app` (activities, Recents, quickstep gesture service, notification listener) · `:core:model` (settings models, `LiveActivity`) · `:core:data` (settings DataStore, split engine, apps, search, Room) · `:core:root` (`RootShell`, `RootMain`, `RootGrants`, `TaskPictures`) · `:core:launcher` (fold/battery/signal monitors) · `:core:ui` · `:core:designsystem` · `:feature:home` · `:feature:taskbar` (Views; overlay hosts; accessibility service) · `:feature:appdrawer` · `:feature:settings` · `:hook` (Vector module, legacy Xposed API via `app/libs/xposed-api-stub.jar`, compileOnly — a project() dependency leaks it into the dex). `:core:device` (WP1: Platform, CutoutGeometry, RazrFoldProfile) · `:core:system` (WP2: SystemBridge, OverlayWindows, SystemUiState; every root / DUMP / module / accessibility call goes through SystemBridge, enforced by `checkSystemCalls`). New modules planned: `:core:live`, `:feature:island`, `:feature:recents:layout`, `magisk/`.

## Status
- 7 Dec 2026: Phase 0 code mapping done (PLAN.md §2). Not done yet: the base commit of the 216 uncommitted files (ask the user first, and which branch is the real one), baseline build/test numbers, the island host spike on the phone.
