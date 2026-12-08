# WP3 device checklist (Vector module)

For you at the phone, with Folark 230 or later. Tick each on the **cover** and on the **inner** screen where it says so. Settings ▸ Support ▸ System access is where most of it shows.

## Already checked on the phone (8 Dec 2026)
- Module updates without a System UI restart (226 → 227 → 228 → 229 → 230, same System UI process each time).
- Self-test after each update and after a reboot: nothing missing.
- Island test pill on the cover screen: centred on the hole, above Settings and the open quick settings, a tap closes it, it closes itself after 5 s.
- "In use now" line: microphone and location with the app during a call; System UI's privacy callback goes when the page is left.
- Module calls to Folark go over the one binder (a split answer seen in the kernel's binder trace: one direct call, no provider lookup).

## Still for you
1. **System access, after a reboot and after unlocking:** the module row says ready, and no "… is off" line.
2. **Island test pill, inner screen:** the camera hole at the pill's right end, the pill inside the screen.
3. **Island test pill over the lock screen:** start the test, lock (power button), wake: the pill shows above the lock screen (swipe lock and PIN lock), and is gone on the always-on display and with the screen off.
4. **Fold or unfold while the pill shows:** no crash; the pill goes or moves to the other screen.
5. **"In use now":** open the camera (Camera: app), a voice recorder (Microphone), Maps with navigation (Location), a screen recording (Screen sharing). Each shows with the right app, on both screens.
6. **Split screen** (the module's calls now go over the binder): a two-app split from Recents, the divider stops at ⅓ / ½ / ⅔, a three-app split, swapping the apps. Settings ▸ Support ▸ Module status still says "Native split: live".
7. **Unlock to home in step:** unlock with the PIN and with the fingerprint; afterwards Module status shows a new "last unlock report" time.
8. **Quick settings beside the dock (inner screen):** pull down the shade; the buttons sit beside Folark's dock.
9. **Status bar margins** on both screens, and **pop-ups on the other side** (a notification while an app is open).
10. **Battery saver on:** steps 2, 5 and 6 once more.
11. **Without the module** (Vector: Folark's module off, then restart System UI): Folark still starts and works; the island test says the module hasn't offered a place; "In use now" says there is no module in System UI. Turn the module back on afterwards.
12. **Memory:** System UI with and without Folark's module at the same uptime (commands in `baseline.md`, step 4 and "WP3 readings"). The old module copy's code after an update is checked already: after 231 went in (20:07, 8 Dec) both copies were still there (6212 KB and 6216 KB), also after two forced garbage collections (`kill -USR1` to System UI), so something holds the old copy; a reboot leaves one. Finding the holder needs a heap dump of System UI (`am dumpheap`), not done yet.
13. **Wake-ups:** 2 hours screen off unplugged (`baseline.md`, step 5).

Found on the way and fixed (Folark 231): after a cold boot Folark didn't hear System UI's "split ready" (the module sent it once, before the first unlock, when Folark can't be reached yet). Since 2.2.6 at least. The module now waits for the first unlock and tries until Folark answers. Checked after a reboot on 8 Dec (20:17): Folark stored System UI's start (20:17:47) after the first unlock (20:17:54). Still worth a look in Settings ▸ Split screen ▸ Check split screen: line 4 shows that start time, line 5 says "connected" (that part lives only in Folark's memory, so only the screen shows it).

The "last unlock report" time (step 7) skips the first unlock after a boot (Folark can't run yet then, and has nothing to keep in step); later unlocks update it (seen at 19:53 after the 19:23 reboot).

Open: after a Folark update the old module copy stays in System UI's memory (about 6 MB) until System UI restarts, even after forced garbage collections; see step 12.
