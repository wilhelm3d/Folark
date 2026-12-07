# WP0 baseline: Folark 2.2.6 (226), before the rebuild

Taken 7 Dec 2026 on commit `a56052dc` (tag `v2.2.6-base`, branch `rebuild/3.0`). Every later WP compares itself with these numbers (PLAN.md §3, WP13).

## Build (PC, Windows, JDK 17 for Gradle, `--offline`)

| Measure | Value |
|---|---|
| `assembleDebug testDebugUnitTest`, all modules, after a config change | 3 min 5 s (167 of 616 tasks run) |
| Same, nothing changed (configuration cache reused) | 25 s |
| Kotlin compiler warnings (`^w:`) | 0 |
| Compiler errors | 0 |
| Unit tests (JVM + Robolectric) | 458, 0 failures |
| Debug APK size (`app-debug.apk`) | 49.7 MB (49,710,687 bytes) |
| Release APK size (`app-release.apk`, R8 on) | 49.6 MB (49,592,245 bytes); the build took 9 min 29 s |

Why release is barely smaller than debug: native libraries make up 39 MB of the release APK, packed for four ABIs: x86_64 11.1 MB, x86 11.0 MB, arm64-v8a 10.6 MB, armeabi-v7a 6.5 MB. Dex code is 6.1 MB and the ML Kit OCR models 1.2 MB. The razr only needs arm64-v8a, so an ABI filter would save about 28 MB.

The test run prints 8 JVM `WARNING:` lines (Robolectric's native loader, DataStore's `sun.misc.Unsafe` use). These come from libraries at test run time, not from Folark's code.

## Phone (razr fold, Android 17)

All values are from 7 Dec 2026, Folark 2.2.6, phone folded on the cover screen (1080×2520). System UI ran Folark's module, Anfo, XMorphClock and GlassLayer. Recents held 23 tasks.

| Measure | Cover | Inner |
|---|---|---|
| Cold start home (ms, middle of 3) | 403 (396 / 403 / 420) | still to measure |
| Recents open, warm (ms, middle of 3) | 34 (32 / 34 / 37) | still to measure |
| Folark PSS, home in front (MB) | 290.8 after 40 h running (RSS 402, swapped PSS 98); 195 after a fresh start, settled (244 → 216 → 195 over the first minutes) | still to measure |
| Folark PSS, another app in front for 60 s (MB) | 165 | — |
| System UI PSS, all four modules (MB) | 739 (40 h after a reboot) | — |
| System UI PSS without / with Folark's module (MB) | still to measure | — |
| Folark wake-ups per hour, screen off | still to measure | — |

How the numbers were taken:
- **Cold start.** `am start -S -W` reports `TotalTime: 0` for the home app. The force-stop makes Android restart home on its own, so the measured start finds it already running. Use the system's "Displayed" line instead:
  ```powershell
  adb logcat -c
  adb shell am force-stop org.arkikeskus.launcher
  adb shell input keyevent KEYCODE_HOME
  adb logcat -d -s ActivityTaskManager:I | Select-String "Displayed org.arkikeskus.launcher"
  ```
- **Recents open:** `adb shell am start -W -n org.arkikeskus.launcher/.recents.RecentsActivity`, `TotalTime`.
- **PSS:** `adb shell dumpsys meminfo <package> | Select-String "TOTAL PSS"`.

GlassLayer was installed on 1 Dec 2026, so System UI is larger than it would be with Folark's module alone.

### Still to measure (needs you at the phone)

1. **Inner screen:** unfold, then repeat cold start, Recents open and PSS with home in front, as above.
2. **System UI with and without Folark's module.** Turn GlassLayer off in Vector first. Then turn Folark's module on and off in Vector, restarting System UI after each switch:
   ```powershell
   adb shell su -c "pkill -f '^com.android.systemui$'"
   ```
   After 1 minute:
   ```powershell
   adb shell dumpsys meminfo com.android.systemui | Select-String "TOTAL PSS"
   ```
3. **Wake-ups per hour with the screen off:**
   ```powershell
   adb shell dumpsys batterystats --reset
   ```
   Leave the phone unplugged with the screen off for 2 hours, then:
   ```powershell
   adb shell dumpsys batterystats org.arkikeskus.launcher | Select-String "Wakeup alarm|Wake lock|wakeups"
   ```
   Divide Folark's wake-ups by 2. Also note the Magisk watchdog (`service.sh` polls every 60 s).

## Island spike

Run on 7 Dec 2026, 15:44–15:46, on the cover screen. The spike build was 2.2.6 plus three test pills. Its code is not committed: it is kept in the stash `spike/island: WP0 island spike (uncommitted)`. The pills are 96×36 dp, black, at the top centre and side by side. They are not touchable and not focusable. Each pill sits in a different kind of window:

| Host | Window | Who adds it | AOD (dozing) | Lock screen | Quick settings over the lock screen |
|---|---|---|---|---|---|
| A | `TYPE_APPLICATION_OVERLAY` (2038) | Folark app | — | added but hidden under the keyguard (`isVisible=false`) | — |
| B | `TYPE_ACCESSIBILITY_OVERLAY` (2032) | Folark's accessibility service | shown | shown | shown, above the shade |
| C | type 2015 (secure system overlay) | Folark's Vector module inside System UI | shown | shown | shown, above the shade |

What this means:
- **A is out as the main host.** It needs "Display over other apps", which Folark does not hold today. Without it, `addView` fails with "permission denied for window type 2038". For the test the app-op was allowed for two minutes and then reset to default. Even with the permission, A stays hidden while the lock screen shows.
- **B works without root and without the module.** It only needs the accessibility service on. That makes it the base host.
- **C works when the module is loaded.** It sits in System UI's own window stack, and that is the only host that can later go above or below System UI's own panels deliberately.
- **B and C both stay visible on the always-on display.** The island must hide itself while the phone dozes, because the efficiency rule says nothing runs while the screen is off. This needs a doze watch for the host.

Still open (needs the phone unlocked and unfolded, so you at the phone): home and an app in front, fullscreen video, the shade when unlocked, the inner screen and its top-right camera hole, folding while a pill shows, and touch, since the spike pills ignore touches. To show the pills again (the spike build is still installed):
```powershell
adb shell am broadcast -a org.arkikeskus.launcher.SPIKE_ISLAND -p org.arkikeskus.launcher --es op show
```
```powershell
adb shell am broadcast -a org.arkikeskus.launcher.SPIKE_ISLAND_SYSUI --es op show
```
Use `--es op hide` to remove them.
