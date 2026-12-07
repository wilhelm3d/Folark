# Motorola system files — what Folark could implement (19 Nov 2026)

Companion to `android17-update-dump-2026-11-19.md`. That report covered the platform delta; this one
covers the **Motorola system apps and framework files** pulled off the phone and read with `dexdump`,
`aapt2` and the device's own `cmd motsettings` interface. Raw files are in `dump/2026-11-19/system/`.

## What was pulled

| File | Package | Why it matters |
|---|---|---|
| `moto-core_services.jar` (392 KB) | framework | `MotoFoldManager`, `MotoDeviceStateManager` — posture API |
| `moto-settings.jar` (72 KB) | framework | Motorola settings constants |
| `moto-active-stylus.jar` (69 KB) | framework | stylus APIs (Folark has a Moto Note gesture) |
| `com.motorola.frameworks.core.addon.jar` (19 KB) | framework | Moto add-on helpers |
| `MotorolaSettingsProvider.apk` (148 KB) | `com.motorola.android.providers.settings` | every hidden Motorola setting |
| `MotoLaptopPanel.apk` (17 MB) | `com.motorola.laptoppanel` | **Laptop Mode** (new) |
| `MotoTaskBar.apk` (70 MB) | `com.motorola.systemui.desk` | Moto's desk/Ready For taskbar |
| `MobileDesktop.apk` (79 MB) | `com.motorola.mobiledesktop` | Mobile Desktop / Ready For |
| `MotoFreeForm.apk` (8 MB) | `com.motorola.freeform` | pop-up windows |
| `SettingsMoto.apk` (110 MB) | `com.android.settings` | where all the toggles live |
| `moto_secure_keys.txt`, `moto_system_keys.txt`, `moto_global_keys.txt` | — | the live Motorola settings tables (318 keys) |
| `settingsmoto_strings.txt` | — | 144,663 readable strings from Moto Settings |
| `laptoppanel_manifest.txt`, `taskbar_manifest.txt`, `settingsprovider_manifest.txt` | — | decoded manifests |

`SettingsMoto.apk` and `CoreSettingsExt.apk` were deleted after their strings and manifests were
extracted; re-pull from `/system_ext/priv-app/` if needed.

> The settings tables contained account rows (email). Those rows were removed from the saved files;
> nothing personal appears in this document.

## The headline: Laptop Mode

`com.motorola.laptoppanel` ships a first-class **Laptop Mode** for this foldable:

- Strings: *"Fold your phone to enter Laptop Mode. Supported apps will appear on top, along with
  additional controls below."*, *"Open an app on the top screen and a panel with additional controls on
  the bottom screen. Some apps may not support Laptop Mode due to layout limitations."*
- `LaptopPanelActivity` is **exported with no permission** (`aapt2` manifest), so any app can open it by
  component: `com.motorola.laptoppanel/.activity.LaptopPanelActivity`.
- A bound system interface, `ILaptopPanelController.setLaptopPostureEnabled(boolean)`, is used by the
  system server to switch the panel on when the phone is in laptop posture.
- Its service is bound with `com.motorola.permission.BIND_EXPERIENCE` (system only).
- Settings screen exists and resolves by action: **`com.motorola.settings.LAPTOP_MODE_SETTINGS`** →
  `com.android.settings/com.motorola.settings.MotoSettings$LaptopModeActivity`.
- Live settings: `laptop_panel_enabled=1`, and
  `laptop_panel_disabled_apps_list=com.eterno,com.google.android.apps.meetings,…,org.telegram.messenger`
  (apps Moto keeps out of the panel).
- Usage counters exist per posture: `fold_screen_on_time_closed=3844517`, `…_open=0`, `…_laptop=0`,
  `…_stand=0`, `…_tent=0`, plus `fold_events_timestamp` and `fold_education_modal_shown=1`.

**This is the direct competitor to Folark's half-open mode** (`FoldSettings.halfOpenedModeEnabled`).
On this build, folding to a laptop angle can hand the screen to Motorola's panel; Folark's own
half-open home and its taskbar do not know that happened.

## Motorola settings are readable by any app, writable only with root or Moto signature

`MotorolaSettingsProvider` (`content://com.motorola.android.providers.settings`, exported):

- **Read:** no `readPermission` is declared, and `content query --uri …/secure` returns rows. Reading
  `desktop_*`, `laptop_panel_*`, `hide_gesture_pill` etc. is open (verified from the shell; the same
  query from an app was not tested).
- **Write:** requires `com.motorola.permission.WRITE_SECURE_SETTINGS`. As `shell` (uid 2000) a `put`
  fails with `SecurityException`. Under `su` the same `put` succeeds (verified with a no-op write of an
  existing value). So Folark can write these only with root — which this phone has.

Interface: `adb shell cmd motsettings list|get|put|delete|reset <namespace> <key>` with namespaces
`secure`, `system`, `global`, `config`.

### Live keys worth exposing in Folark

| Key | Live value | What Folark could do |
|---|---|---|
| `laptop_panel_enabled` | `1` | Laptop Mode on/off (root) |
| `laptop_panel_disabled_apps_list` | 9 packages | read to know which apps Moto excludes |
| `three_finger_split_screen_gesture_enabled` | `1` | new OS gesture: "swipe up, left or right with three fingers to enter split screen" |
| `split_screen_gesture_enabled` | `1` | Moto's swipe-to-split toggle |
| `hide_gesture_pill` | `0` | hide the gesture bar — a natural Folark toggle |
| `feature_discovery_notification_mute` | `0` | mute Moto's feature-discovery notifications |
| `feature_discovery_notification_opt_out` | `0` | opt out of them entirely |
| `desktop_display_size_scale` | `1.0` | desktop-mode scaling |
| `desktop_font_size_scale` | `1.0` | desktop-mode fonts |
| `desktop_pointer_icon_size` | `2` | desktop pointer size |
| `desktop_screen_timeout_seconds` | `300` | desktop screen timeout |
| `desktop_resolution_dp`, `desktop_resolution_wfd`, `desktop_resolution_remote` | empty | per-display desktop resolution |
| `ready_for_show_notification_list` | 9 packages | which apps show notifications on Ready For |
| `show_foldable_tips_modal` | `1` | Moto's foldable tips prompt |

## Other usable system surfaces (all resolve on this phone)

| Action | Resolves to | Use in Folark |
|---|---|---|
| `com.motorola.settings.LAPTOP_MODE_SETTINGS` | `MotoSettings$LaptopModeActivity` | "Laptop mode" row in Settings |
| `com.motorola.laptoppanel/.activity.LaptopPanelActivity` | exported activity | open Laptop Mode from home / long-press |
| `com.motorola.personalize.action.STYLES` | `com.motorola.personalize/.app.StylesActivity` | already in `MotoLinks.STYLES` |
| `com.motorola.freeform.ACTION_SETTINGS` | `com.motorola.freeform/.activity.SettingsActivity` | already in `MotoPopup` |
| `com.motorola.taskbar.action.RECENTS` | Moto desk taskbar recents | already used (`AppTaskbar.kt:904`) |
| `com.motorola.taskbar.ModeChooserActivityReceiver` | exported receiver | Mode Chooser (Desktop / TV / Game / Chat) |
| `com.motorola.mobiledesktop.action.*` | activities guarded by `com.motorola.permission.mobiledesktop.rdp` | not third-party callable; link to Moto's own screens instead |

`MotoLaptopPanel` also declares `com.motorola.laptoppanel.ACTION_DISMISS_PANEL`,
`EXTRA_TARGET_ACTIVITY_ID` and `com.motorola.permission.LAPTOP_PANEL_BROADCAST` (its own signature
permission), i.e. the panel can be dismissed by the system but not driven from outside.

## Implementation candidates, ordered

### P0 — Posture, once (already listed in the platform report)

1. `FoldState` gains `LAPTOP`, `STAND`, `TENT`; `FoldStateMonitor` reads `MotoFoldManager.getDeviceState()`
   (`CLOSED=0, TENT=1, STAND=2, LAPTOP=3, OPENED=4, HALF_OPENED_INNER=8`) and falls back to
   `WindowInfoTracker`. Files: `core/model/.../FoldState.kt`,
   `core/launcher/.../FoldStateMonitor.kt`, `FoldStateMonitorTest`.

### P1 — Laptop Mode: coexist instead of collide

2. **Yield to Laptop Mode.** When the posture is `LAPTOP` and `laptop_panel_enabled=1`, Folark's
   half-open layout and its overlay taskbar should stand down (same code path that hides the taskbar
   for the drawer/video). Otherwise two UIs fight for the same half-screen.
   Files: `feature/home/.../HomeScreen.kt` (half-open layout gate), `feature/taskbar/.../AppTaskbar.kt`.
3. **Offer it.** Add "Laptop mode" to the app long-press / home gesture list that opens
   `com.motorola.laptoppanel/.activity.LaptopPanelActivity`, and a row that opens
   `com.motorola.settings.LAPTOP_MODE_SETTINGS` — both in `core/data/.../MotoLinks.kt` plus a
   `HomeGesture.MOTO_LAPTOP` entry, following the existing `MOTO_READY_FOR` pattern.
4. **Show the blacklist.** Read `laptop_panel_disabled_apps_list` and, in a new Settings card, list
   which of the user's apps Laptop Mode refuses — or use it to grey out "Open in Laptop Mode" per app.
   Writing the list is root-only (`cmd motsettings put secure laptop_panel_disabled_apps_list …`).

### P1 — A "Motorola" page in Settings (read everywhere, write with root)

5. One card with switches that mirror the keys above: Laptop Mode, three-finger split, swipe-to-split,
   hide gesture pill, Moto feature notifications. Read with a single `dumpsys`/`content query`, write
   through the existing daemonized `RootShell` (`cmd motsettings put secure <key> <0|1>`).
   Non-root: show the value read-only and the ADB command to change it, exactly like the existing
   ADB-grant rows. Files: new `feature/settings/.../MotoSettingsPage.kt`, `core/data/SettingsKeys.kt`
   is *not* the place for these (they are not Folark's own settings), a new `MotoSystemSettings.kt`
   repository in `:core:root` fits better because writes need `su`.
6. `feature_discovery_notification_mute` / `_opt_out` pair is the cleanest win: one switch removes
   Motorola's "try this feature" notifications.

### P2 — Desktop / external display

7. Read `desktop_resolution_dp`, `desktop_display_size_scale`, `desktop_screen_timeout_seconds` and show
   them on the Recents/taskbar page when a desktop display is present; add a row opening Motorola's
   desktop settings. Use them to scale Recents thumbnails on the external display.
8. `ready_for_show_notification_list` tells Folark which apps Moto puts on the Ready For display; the
   notification widget could use the same ordering when a desktop display is attached.

### P2 — Small, self-contained

9. Posture usage counters (`fold_screen_on_time_*`) could feed a "How you use the fold" card in
   Settings ▸ Displays & fold. Cheap, read-only, no permissions.
10. Stylus: `moto-active-stylus.jar` is present; Folark's Moto Note gesture only launches Moto Journal.
    A stylus-aware quick action (open note on stylus removal) would use the same jar, but is unverified.

## Feasibility notes

- `MotoFoldManager` and friends live in a **world-readable** `/system/framework/moto-core_services.jar`
  that is *not* on `BOOTCLASSPATH`; the AIDL stub is also inside `framework.jar`. Reflection via
  `PathClassLoader` on the jar works for an app; `MotoLaptopPanel` itself declares
  `<uses-library android:name="moto-core_services"/>`, so the library is a supported system API, not a
  private hack.
- No Motorola permission is needed to **read** `MotorolaSettingsProvider`; writes need root or a
  Moto-signed permission, so any UI must degrade to "ADB/root only".
- Everything above is Motorola-specific. Each entry must resolve/hide on other phones, as `MotoLinks`
  already does with `available(context, action)`.

## What was not verified

- Laptop Mode was **not launched** (it would take over the screen mid-dump), so its behaviour, and
  whether `LaptopPanelActivity` opens cleanly from a third-party app, is untested.
- The three-finger split gesture was not performed.
- Reading Motorola settings **from inside an app** was not tested; only the shell query was.
- Root write was tested only with a no-op write of an existing value.
- No UI in Moto Settings was opened; its strings and actions were read statically.
