# WP0 baseline: Folark 2.2.6 (226), before the rebuild

Taken 7 Dec 2026 on commit `a56052dc` (tag `v2.2.6-base`, branch `rebuild/3.0`). Every later WP compares itself with these numbers (PLAN.md §3, WP13).

## Build (PC, Windows, JDK 17 for Gradle, `--offline`)

| Measure | Value |
|---|---|
| `assembleDebug testDebugUnitTest`, all modules, after a config change | 3 min 5 s (167 of 616 tasks run) |
| Same, nothing changed (configuration cache reused) | 25 s |
| Kotlin compiler warnings (`^w:`) | 0 on a cached build; a full recompile showed 4 (fixed in WP1) |
| Compiler errors | 0 |
| Unit tests (JVM + Robolectric) | 458, 0 failures |
| Debug APK size (`app-debug.apk`) | 49.7 MB (49,710,687 bytes) |
| Release APK size | still to measure: `./gradlew :app:assembleRelease --offline` (about 6 min) |

The test run prints 8 JVM `WARNING:` lines (Robolectric's native loader, DataStore's `sun.misc.Unsafe` use). These come from libraries at test run time, not from Folark's code.

## Phone (razr fold, Android 17)

Already read on the phone (read-only, 7 Dec 2026, phone folded on the cover screen, 40 h after a reboot, GlassLayer active in System UI):

| Measure | Value |
|---|---|
| Folark PSS, home in front, cover | 290.8 MB (RSS 402 MB, swapped PSS 98 MB) |
| System UI PSS (Folark module + Anfo + XMorphClock + GlassLayer) | 739 MB |

Note: GlassLayer was installed on 1 Dec 2026, so System UI is now larger than it would be with Folark's module alone. For a fair comparison, measure System UI with only Folark's module (see below).

### Still to measure (you run these; some steps stop Folark or need a module turned off)

Run each command 3 times and write down the middle value.

1. **Cold start of home.** This restarts Folark once:
   ```powershell
   adb shell am start -S -W -n org.arkikeskus.launcher/.LauncherActivity
   ```
   Note `TotalTime`, once on the cover screen and once unfolded.

2. **Recents open time:**
   ```powershell
   adb shell am start -W -n org.arkikeskus.launcher/.recents.RecentsActivity
   ```
   Note `TotalTime`, with about 10 apps in Recents.

3. **Folark memory (PSS).** Run it with home in front, on the cover and then on the inner screen, and again with another app in front for 1 minute (background):
   ```powershell
   adb shell dumpsys meminfo org.arkikeskus.launcher | Select-String "TOTAL PSS"
   ```

4. **System UI with and without Folark's module.** Turn GlassLayer off in Vector first. Then turn Folark's module on and off in Vector, and restart System UI after each switch:
   ```powershell
   adb shell su -c "pkill -f '^com.android.systemui$'"
   ```
   After 1 minute:
   ```powershell
   adb shell dumpsys meminfo com.android.systemui | Select-String "TOTAL PSS"
   ```

5. **Wake-ups per hour with the screen off:**
   ```powershell
   adb shell dumpsys batterystats --reset
   ```
   Leave the phone unplugged with the screen off for 2 hours, then:
   ```powershell
   adb shell dumpsys batterystats org.arkikeskus.launcher | Select-String "Wakeup alarm|Wake lock|wakeups"
   ```
   Divide Folark's wake-ups by 2. Also note the Magisk watchdog (`service.sh` polls every 60 s).

| Measure | Cover | Inner |
|---|---|---|
| Cold start home (ms) | | |
| Recents open (ms) | | |
| Folark PSS, home in front (MB) | 290.8 | |
| Folark PSS, in background (MB) | | |
| System UI PSS without / with Folark module (MB) | | |
| Folark wake-ups per hour, screen off | | |

## WP3 readings (8 Dec 2026, Folark 230)

Read-only, about 5 minutes after a reboot, phone folded on the cover screen; System UI with Folark's module, Anfo, XMorphClock and GlassLayer (as in the baseline, but fresh instead of 40 h up, so not comparable one to one):

| Measure | Value |
|---|---|
| System UI TOTAL PSS | 476 MB (RSS 678 MB) |
| Of that, modules' code loaded into memory by Vector (`[anon:dalvik-DEX data]`, all modules) | 88.5 MB in 69 regions |
| Of that, Folark's module code (the region matching Folark's 6.0 MB `classes.dex`) | 6.2 MB |

Why Folark's share is its whole dex: Vector loads a module's APK code into memory in full, and Folark's module ships inside the app, so System UI holds all of Folark's code (6.0 MB after R8), not only the hooks. A smaller separate module APK would shrink that; not planned yet.

Two System UI processes run: user 0's (the one with the modules) and the Vault profile's (user 10, no modules loaded, about 195 MB RSS). `dumpsys meminfo com.android.systemui` by name timed out here; use user 0's pid:
```powershell
adb shell "ps -A -o PID,USER,NAME | grep 'u0_.* com.android.systemui$'"
```
```powershell
adb shell dumpsys meminfo <PID> | Select-String "TOTAL PSS"
```

Still for you: the with/without comparison (step 4 above), at the same uptime. And after a Folark update (hot reload), check that the old copy's code goes: after a minute there should again be only one region of about 6.2 MB in this list:
```powershell
adb shell "su -c 'grep -A1 dalvik-DEX /proc/<PID>/smaps | grep Size:'"
```

## Island spike

Not done yet (WP0, last item). Its result goes here.
