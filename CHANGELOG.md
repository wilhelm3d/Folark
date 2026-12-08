# Changelog

## Unreleased

### 3.0 rebuild, WP3 part 7: one binder from the module to Folark (8 December)
- Every call the module makes into Folark now goes over one binder: split answers and events, the unlock, the settings the System UI hooks read (status bar margins, divider stops), the shade's dock, the module's build and self-test reports, the island link, and the launcher's Recents question. Before, each was a call to Folark's provider of its own.
- Why: a provider call from System UI first asks the system for Folark's provider (a call into the activity manager, which may wait for its lock) and lets go of it after, every time. Over the binder a call is one transaction straight to Folark.
- Folark's provider stays the door: the module's first call goes through it, which also starts Folark when it isn't running, and gets the binder back. When Folark dies or is updated, the module goes through the door again on its next call; when Folark can't be reached at all (right after a boot), calls go through the provider as before.
- The calls themselves are unchanged: the binder hands each one to the provider's own handlers, so the two ways can't drift apart and a module copy from before still works. Each call on the binder checks who sent it by the sender's uid: only System UI for System UI's calls, only the module's launchers for the Recents question.
- A unit test keeps it that way: no hook may call Folark's provider except through the one door.
- On the razr, installing this build (version code 230) swapped the module into the running System UI (same process; the old copy's 39 hooks removed). The new copy's first calls into Folark were answered at once: the divider stops' settings, the island link. After a reboot, the kernel's binder trace caught one call on the wire: a split request sent over adb (System UI refuses those, only Folark may ask) was answered to Folark as one direct call on the binder, with no provider lookup in the activity manager.

### 3.0 rebuild, WP3: System UI's memory, "split ready" after a boot, and the device checklist (8 December)
- System UI measured 5 minutes after a reboot with Folark's module, Anfo, XMorphClock and GlassLayer: 476 MB PSS. Of that, 88.5 MB is the modules' code, which Vector keeps in memory in full; Folark's share is 6.2 MB, its whole app code (6.0 MB after R8), since the module ships inside the app. The baseline's 739 MB was read after 40 hours up, so the two aren't comparable one to one; the with/without comparison at the same uptime is on the device checklist. The Vault profile's own System UI loads no modules.
- The WP3 device checklist is in `docs/rebuild/wp3-checklist.md`; the readings and the commands for the rest are in `docs/rebuild/baseline.md`.
- After a cold boot Folark never heard System UI's "split ready" (since 2.2.6 at least). The module sent it once, before the first unlock, when Folark can't start yet (its data is still locked). So the split check showed the previous start, the split events stayed unconnected until Folark asked for them, and the crash guard missed that start. Now the module waits for the first unlock (one system broadcast; nothing polls while the phone lies locked), then sends "ready" and tries again every 5 seconds, for up to 2 minutes, until Folark answers that it heard. When "ready" lands late, WM Shell sends the split state once more, because Folark drops what it knew on "ready". The module's build report waits for the unlock the same way, instead of trying every 5 seconds for 10 minutes while the phone is locked.
- "Ready" now carries the time System UI really started, and the crash guard judges by that. A split request sent while "ready" was still on its way went to the System UI running now, so it no longer counts as that System UI's crash (that would have paused the native split for no reason). Requests still waiting fail at once only when "ready" comes right after the start; later, they were sent to the new System UI and get its answer. The split check's "System UI started" time is the real start too.
- Two compiler warnings in the module's link to Folark (a `return` in a function without a block body) are fixed; a cached build had hidden them in part 7.
- On the razr, installing this build (version code 231) swapped the module into the running System UI again (same process, the old copy's 39 hooks removed). Folark stored "ready" with System UI's own start time (20:07:23.737, 1 ms after the module caught the split controller), and the self-test landed in the same moment with nothing missing; neither process logged an error.
- Then a reboot (20:17): System UI's module started at 20:17:47, seven seconds before the first unlock (20:17:54), and Folark stored exactly that start as "ready" (Folark can only write its settings after the unlock, so "ready" came after it, where the old module had sent it once and lost it). The self-test arrived too, with nothing missing.
- After the update (before that reboot) the old copy's code (6.2 MB) was still in System UI's memory next to the new copy's, even after two forced garbage collections (`kill -USR1`, which System UI logged). So something in System UI still holds the old copy until System UI restarts: about 6 MB per Folark update. It no longer listens (System UI has only one receiver for Folark's split requests), and what it hands to the new copy is only System UI's own objects, so the holder is elsewhere; finding it needs a heap dump of System UI (still open). After the reboot there is one copy again.

### 3.0 rebuild, WP3 part 6: what uses the camera, for the island (8 December)
- The module now tells Folark what uses the camera, the microphone, location or screen sharing, and which app, as System UI's privacy chip and dot show it. Only System UI knows all four together with the app behind each (its `PrivacyItemController`); the island (WP7) will show them from here.
- It reads only, and only while Folark listens. The module catches System UI's list when System UI's own parts register with it, adds one callback of its own while Folark watches, and takes it away again as soon as Folark stops watching or dies. With the island hidden, nothing of this runs. Each change goes to Folark as one one-way call; nothing runs per frame.
- It travels over the island host's binder, with the same caller checks. The wire's version is now 2; an older module copy still gives the island its window, only without this list. Across a module update the old copy hands over System UI's list and takes its callback away.
- Folark tidies the list: a use reported twice shows once, an ongoing one wins over one that just ended, and the order (camera, microphone, location, screen; then by app) doesn't jump when System UI only changes its time stamps.
- Settings ▸ Support ▸ System access shows the list as System UI has it now, read only while the page is on screen: open the camera and it shows there. The module's self-test has a new line for it, so a System UI update that moves the list shows up there.
- Shade and status bar state already come from System UI through the Recents service, and volume and brightness are open to any app (WP6); so this part only adds the privacy list.
- On the razr, installing this build (version code 229) swapped the module into the running System UI again (same process; the old copy's 37 hooks removed), and the island host linked to Folark at once. During a WhatsApp call, System access showed "Microphone: WhatsApp" and "Location: THX", as System UI's chip had them. System UI's own list of privacy callbacks showed the module's one while the page was open and no longer once it was left. The self-test reported nothing missing, and neither process logged an error.

### 3.0 rebuild, WP3 part 5: a place for the island in System UI (8 December)
- The module now keeps a place for the Dynamic Island inside System UI: a window in System UI's own window stack, the kind the WP0 spike showed above the lock screen and the shade, where Folark's own windows can't go. Folark still draws the island itself, in its own process (`SurfaceControlViewHost`); System UI only shows that surface in its window and passes the touches on it back to Folark. So the island's code exists once for every host, and System UI does no island work of its own.
- It hooks no System UI class, so no System UI update can break it. Idle, it costs System UI one binder object and one observer. While the island shows, the window hides itself as soon as the screen leaves "on" (always-on display, screen off), where the spike showed it would otherwise stay.
- Folark and the module talk over one binder each way, every call one-way, so neither process ever waits for the other. Each side checks who calls it: only System UI can hand Folark a host, only Folark can put a window up through it. When System UI restarts, Folark dies, or a module update replaces the copy in System UI, the windows go and the island is put up again in the new host.
- Settings ▸ Support ▸ System access ▸ Show the island in System UI: a test pill around the camera hole for five seconds (cover: centred on the hole; inner: the hole at its right end). Tap it to close it, which also checks that touches reach Folark.
- On the razr's cover screen, installing this build (version code 228) swapped the module into the running System UI again without a restart; the host offered itself to Folark at once. The test pill showed in System UI's window centred on the camera hole (270 × 90 px around the 68 px hole), above Folark's Settings and above the open quick settings. A tap closed it at once, so touches reach Folark through System UI's window; untouched, it closed itself after five seconds. No errors in either process.
- Still for you at the phone: the lock screen (secure and swipe), the inner screen with its top-right hole, folding while the pill shows, and that it hides on the always-on display.
- Not yet: the island itself (WP7).

### 3.0 rebuild, WP3 part 4: module updates without a System UI restart (8 December)
- A Folark update now replaces the module's code in System UI and Motorola's launcher while they keep running (libxposed API 102's hot reload, `autoHotReload` in `module.prop`). Before, the new hooks only came with the next System UI restart or reboot.
- How it goes: Vector asks the running copy to step aside. It hands over what System UI made once at its start and the new copy can't find again (the split controller, the status bars with the padding Android gave them, the shade's views, the pop-up list), then stops everything it started: its threads, its observers on Folark, the split listener and receiver in WM Shell, the bar it drew in the shade. From that moment its hooks only pass calls through. The new copy hooks first, then removes the old copy's hooks, so there is no moment without hooks and none with both.
- Each thread, observer and listener of the module is now registered in one place (`Generation`) as it is made, so nothing of an old copy keeps running beside the new one.
- Only System UI's own objects and plain values go across, never the module's own objects (Vector refuses those; they would keep the old code in memory).
- One limit: the shade buttons beside the dock come back once System UI lays out those buttons anew (opening the shade after a fold or unfold at the latest); until then the shade shows them where Android puts them.
- The first update to this version still needs one System UI restart: the copy already running is from before and does not know how to step aside, so it declines.
- Found on the razr: Vector only replaces the module when the installed version code differs from the one running. Every release raises it; installing the same build again (or two debug builds of one version) changes nothing until System UI restarts. Android also refuses a lower one on the razr (Folark is an updated system app there, not debuggable). So this step raises the version code to 227 (the name stays 2.2.6).
- On the razr, updating from 226 to 227 replaced the module in the running System UI in about 0.2 seconds: the same process, every feature hooked again by the new code, the old copy's 37 hooks removed, the split controller taken over, the self-test with nothing missing. Afterwards System UI ran one of each of the module's threads, none left over from the old copy.

### 3.0 rebuild, WP3 part 3: libxposed API 102 (7 December)
- Folark's module now runs on libxposed API 102, Vector's maintained API: the APK carries `META-INF/xposed` (entry `FolarkModule`, target API 102, the same four apps in scope). Vector 2.2 picks this entry over the legacy one whenever the target is 101 or later; `assets/xposed_init` (`RecentsHook`) stays for frameworks without API 102. The API jar is vendored in `hook/libs` (compile-only, Apache 2.0), because upstream stopped publishing it.
- The hooks themselves are unchanged: both entries hand each loaded app to one shared core (`FolarkHooks`), and the API 102 back-end keeps the legacy rules for before/after hooks (a result set before skips the method, after also runs for a skipped or throwing call, a hook that throws is logged and ignored). Like the legacy side, it reuses its call wrappers and argument arrays per thread, so it adds no allocation per call. Code on the API 102 path no longer names a legacy class at all: Vector hides those from an API 102 module.
- API 102 can report a package more than once in a process (once per split APK); the core now hooks each app once per process.
- Your split history, split sizes, pair schedules, taskbar and system-control choices come along: while the module used the legacy API, Vector kept Folark's small settings files in its own folder, and under API 102 it no longer does. On the first start under API 102, Folark reads them back from there once with root and writes them into its own files (Vector's copies stay, so going back to the old version finds them). It runs only with Settings ▸ Root ▸ Use root on; without root it tries again at the next start. The main settings were never in that folder.
- Found on the razr: Folark restarts within a second of being updated, and Vector still hands that process the previous build's module (System UI, restarted later, gets the new one). So the import first checks that Vector no longer keeps Folark's files in its folder in this process, and otherwise waits for a later start instead of marking itself done.
- Root commands no longer fail every second time. Folark keeps one root shell open and used to run each command with a small watchdog in the background, which it stopped afterwards. On the razr (Magisk's `su`) stopping that watchdog at the wrong moment also ended the root shell itself, so the next command failed and the one after that started a new shell. Root features used in quick succession (and the settings import below) lost every second step. Each command now runs in a shell of its own under `timeout`, with nothing in the background, and costs about 15 ms instead of 37.
- Also found on the razr: the import took a failed root command for a file Vector's folder does not have and marked itself done, so the split history and pair schedules stayed behind twice. It now tells the two apart, and when root did not answer it tries again at the next start. It reads the files with Android's own pull parser, as Android does for these files, and runs once more; a file is only brought over when Folark's own copy is missing or older, so nothing chosen since is undone.
- On the razr, System UI loads the module through API 102 with every feature hooked as before, and the self-test reports nothing missing. Its log lines now go to Android's log (tag `Folark`), which Settings ▸ Support ▸ Module log already reads first.
- Not yet: module updates without a System UI restart (API 102's hot reload) come in the next step, once this part has run on the phone.

### 3.0 rebuild, WP3 part 2: one class table, own hook layer (7 December)
- Every System UI and WM Shell class the module hooks is now listed once, in `SystemUiClass` (`:hook`), newest name first. When Android 18 or a Motorola update moves a class, its new name goes in front and the Android 17 name stays as the fallback; the six hooks no longer carry their own class names.
- System UI's second, empty load of the module (see part 1) is now skipped outright: the module only hooks a class loader that has System UI's own Application class, so the split hook no longer restarts its message queue two seconds after start.
- The self-test now also covers divider stops' free divider and two-app sizes, not only the stops themselves.
- The self-test no longer reports "Notifications on the other side" as off on the razr: its list doesn't override `onFinishInflate`, which the feature doesn't need there.
- The hooks no longer use the legacy Xposed API directly: they hook through Folark's own small layer (`HookCall`, `HookCallback`, `Hooks`), which runs on the legacy API today. The move to libxposed API 102 (module updates without a System UI restart) then only needs a second back-end, not a rewrite of every hook. The legacy side reuses a few call wrappers per thread, so it adds no allocation per call (the divider drag hooks run on every frame).

### 3.0 rebuild, WP3 part 1: module self-test (7 December)
- The module checks itself each time System UI starts: every feature (unlock to home, split commands, status bar margins, divider stops, notifications on the other side, the shade buttons beside the dock) notes which System UI classes and methods it found and which it did not. A missing one still only turns that feature off, as before; now the report reaches Folark (retried for two minutes after a boot, while Folark's storage is still locked).
- Found on the razr while writing it: System UI loads the module code a second time, about two seconds after start, in another class loader where nothing is found (Vector's log shows every feature "off" there). The self-test keeps the pass that really hooked System UI; the hooks themselves find nothing to hook in that second pass.
- Settings ▸ Support ▸ System access shows it: the module line says "running, but System UI changed under some of its features" and lists each feature that is off and what System UI no longer has. Split screen still counts as working while only other module features are off.
- Not yet: libxposed API 102, the System UI host for the island and one binder interface come in the next WP3 steps.

### 3.0 rebuild, WP2: system layer (7 December)
- New `:core:system`: every call past an ordinary app's rights goes through one `SystemBridge`. It tries the module in System UI, root, the DUMP grant and the accessibility service, best first, and says which one did it or why none could (done, not there, refused, no answer in time). Before, each screen picked its own way and fallback. The repo check `checkSystemCalls` fails the build, with file and line, when code calls root, `dumpsys` or the module around it.
- The window-list reader, the split commands, the module's split requests and the open-task list moved into `:core:system` (same names); root keys and gestures (lock, Recents, quick switch, the shade, the divider drag) moved into the bridge, with root and the accessibility service as each other's fallback as before. The split commands now also fall back to root on their own when the DUMP grant is missing.
- One `OverlayWindows` host manager: the taskbar asks it for its windows instead of choosing between its own overlay and the accessibility service itself, so the island (WP7) can share the same host. Behaviour is unchanged.
- `SystemUiState`: lock screen, shade, quick settings, dozing and immersive in one state, from System UI's own flags while Folark is the system Recents, else from the keyguard and screen broadcasts (registered only while something watches).
- Settings ▸ Support ▸ System access: one line per way in (module, root, DUMP, accessibility service) with ✓ or ✗, and Fix system access (with root it gives every grant; without root it copies the adb command).

### 3.0 rebuild, WP1: device profile and camera holes (7 December)
- Folark now needs Android 17 (minSdk 37). Every Android version check below that was removed; the few that may matter for Android 18 go through `Platform` in the new `:core:device` module, and the build fails (`checkSdkGates`, with file and line) when code anywhere else reads `Build.VERSION`.
- New `:core:device`: the razr fold profile (cover or inner screen, size, rotation) and the camera hole, measured from the display cutout's path on every fold, unfold and rotation, never hard-coded. The status bar and the launcher's top clearance use it; a hole that is not where the cover (centred at the top) or the inner screen (top right) has it is logged.
- Settings ▸ Support: "Camera hole" shows what Folark measured on this screen (centre, radius, edge) and whether it matches.
- Four compiler warnings fixed (a needless `!!`, two extension functions shadowed by members, two deprecated background-start modes).
- Unit tests: Robolectric 4.16 cannot run Android 17 yet, so only the unit-test manifest is lowered (to API 21) so every Robolectric SDK can load it, and the app module's tests run without its resources (they only use android.R); the app keeps minSdk 37.

### Split screen and Recents ideas (25 November)
- Share sheet: "Open beside" opens what is shared in the app you pick, in split screen beside the app it came from (Settings ▸ Split screen ▸ Share beside; the most picked apps come first).
- Recents card menu: Picture-in-picture (apps that support it), "<App> as a window" for each pane of a split, and "Second window beside" for apps that allow several windows.
- Recents: cards of apps playing media show cover, title, artist and live progress (Settings ▸ Recents).
- Recents card menu: "Text" reads the text on a card's picture, on the phone (ML Kit's bundled Latin model; nothing is downloaded or sent). Tap lines to pick them, copy them or all, or open a link or mail address found in them. ML Kit's usage statistics backend is removed from the app, so it sends nothing.
- Split screen: Folark's own divider moves settle with a small spring (module; needs a System UI restart).
- Split screen: in a side-by-side split on the inner screen, pop-up notifications show over the half not in use when the app in focus is on the right (System UI already shows them on the right). Settings ▸ Split screen ▸ Notifications on the other side; module, needs a System UI restart.
- System UI: while notifications and quick settings are open on the inner screen, the profile, settings and power buttons move to the dock's height, left of Folark's dock, which slides right to make room; one bar is drawn behind both (Settings ▸ Status bar ▸ Quick settings buttons beside the dock, on by default; module, needs a System UI restart). The shade can also be made shorter (Height of notifications and quick settings, 60 to 100 percent, used only with that switch off).
  The module now tries again for a moment while the buttons are still being laid out or Folark is slow to answer, always puts the dock back on closing, lifts the "N apps are active" pill above the bar, and logs why it left things where Android put them.
- Device status widget: with Anfo PowerLab installed (a version with its charge provider), a "Charging" ring shows Anfo's charging profile (Fast, Care, Morning or Off) and how it is doing (the current cap in mA, paused at the limit or too warm); a tap switches off → fast, then gentle → battery care → off. Anfo answers Folark only.
- Quick note widget: the editor can save the note as a new note in Motorola's notes app (Moto Note, or the older Moto Journal) or open that app, when the phone has it.

### Review round (17 November)
- App drawer: folder tiles follow the folder colour setting like the ones on home ("Like icons" takes the themed icons' plate); Liquid Glass keeps the translucent tile.
- App drawer: holding a tab chip, or the options button of the open tab in the two-pane drawer, opens one sheet with the tab's name, every app with a checkmark and Delete folder, instead of a name dialog followed by drags onto a chip. A checkmark applies at once, so the drawer behind the sheet already shows the tab the way it will stay; the name is written once, when the sheet is done. A new tab opens the sheet as it is made, so naming it and picking its apps is one step. Unchecking a tab's last app leaves the tab in place until the sheet closes, so it does not vanish under the finger; deleting asks first, and the apps themselves stay in the drawer.
- Settings: the display switch at the top reads "Outer" / "Inner" (it was cut to "Outer dis…" in the side column on the inner screen). TalkBack reads it as a tab with the full name and whether it is chosen.
- Settings ▸ Start: "New in 2.2" lists what this version brings (taskbar, Recents, drawer, split screen, folders like icons, cut-out themed icons, progress round the live pill), each line opening its page.
- Recents: the sideways themes (Carousel, Deck, Stack, Arc, Portrait, Spotlight, Gallery) size their cards with one shared rule, and pick the inner or outer size by the fold, like the columns do, instead of by window width. Same sizes as before on both screens.
- Tests: the picture-fit and few-cards tests use the razr fold's real screens (outer 0.43, inner 0.90 wide per height).
- Split screen, fully your own sizes: the divider no longer shows the three guide lines at ⅓, ½ and ⅔ while dragged, doesn't pull towards them when let go, and doesn't tick as it passes them. It stays exactly where you let go. Both can be turned on again (Settings ▸ Split screen ▸ Marks while dragging the divider, and the tick switch below it). Peek view and closing near the edge work as before. Needs a System UI restart for the module's part.
- Folders: the new colour "Like icons" (the new default) draws a folder, closed and open, in the same plate and glyph colours as the themed app icons beside it (Classic, Inverted, Duotone, Own and Soft; Glass stays Liquid Glass). Without themed icons, or with an icon pack, it is Liquid Glass as before. A folder that was Glass, the old default, becomes "Like icons"; Dark, Light and Accent stay. The System theme preset uses it too.
- Settings: a choice of five (App opening, Folder colour) is laid out three and two instead of two, two and one alone.
- Recents works out the fold state again on every configuration change, as Home and Settings do.
- Home: pinned shortcuts (Play Store's "My apps", a contact, a website) wear the themed icon style like the apps beside them: their monochrome layer when they ship one, else (with Theme all icons on) one made from their artwork, in the chosen style and the app colour for Own and Soft. Changing the style, or dark and light, redraws them. With themed icons off, or an icon pack, they keep their own icons.
- `site/` (the website build) is ignored by Git.
- Recents: the app icons on the cards are the same as on home and in the drawer (themed, icon pack, icon shape) instead of always the apps' own.
- Recents: a picture shown whole over a fill of itself has that fill blurred, so its text no longer reads as a second copy of the app.
- Clipboard card: a copied phone number, mail address, link or postal address gets a button beside "Copy again" that opens the dialer (nothing is called by itself), a new mail, the browser or a map. Plain text gets none. Tests for what counts as which.
- Themed icon colour of its own: long-press an app ▸ Change icon ▸ "Themed icon colour" gives that one app's themed glyph one of eight colours (Inverted: its plate; Glass: its glyph), on home, in the drawer and the taskbar. "Theme" returns it. Shown only while themed icons are on without an icon pack.
- Long-press menu notifications: on the inner screen, each has a split-screen button that opens it beside the app used last (Settings ▸ Split screen ▸ notifications in split screen). When no split can be made it opens on its own and says so. The taskbar and the home notification card already could; the taskbar now shares the code for this with the menu (`SplitCoordinator.openBesideOrOpen`).
- Code: a folder's colours come from one place (`folderSolidColor` in core/ui) for home, the open folder and the Settings preview, instead of two copies.
- Code: `detekt` 2.0.0-alpha.6 runs as one `detekt` task on the root project over every module's `src/main` and `src/test` (also part of `check`), with a tuned `config/detekt/detekt.yml` and a 20-entry baseline. Counters the tree breaks by design are off (a Compose screen is routinely a long method, a gesture handler is a branch nest); `UnusedParameter` stays on but ignores `@Composable`, so the Compose uniform-parameter habit is exempt and a plain helper's dead parameter is not — the eight it named were removed rather than baselined. Run from the root the task has no classpath, so rules that need type resolution (`UnusedPrivateFunction`, `UnusedPrivateProperty`, `UnsafeCast`) do not run yet.

### Recents: few cards, menu, pictures from the other screen (14 November)
- Recents (Folark look): when all open apps fit in one row, they stand in the middle of the screen and grow into the room of the empty columns (up to 1.8 times, never taller than the screen allows), instead of sitting small in the bottom-left corner. With two apps on the inner screen they are now about twice as big; a full row or more keeps the grid as before. Both screens.
- The long-press menu on a card is nearly solid: the card's picture no longer shows through its lower rows.
- "Lock / Unlock" in that menu is "Pin / Unpin", with a push pin instead of a padlock, as on the pinned card and in Settings.
- "Split screen (pick app)" is "Split with Motorola's picker" ("Add app with Motorola's picker" on a split), so it no longer reads like Folark's own Split screen above it. It is not offered on the outer screen, where the app came to the front but Motorola's picker never appeared; Folark's own Split screen works there.
- A card's picture taken on the other screen (an inner-screen app in a tall outer card, or the other way round) is shown whole over a dimmed fill of itself instead of cut to a middle strip. Pictures that nearly fit are cropped as before.
- Code: `RecentsScreen.kt` is 428 lines (was 1,093; the drag layer and the card pieces are their own files), `RecentsViewModel.kt` about 480 (was 717; saving scenes and making split views are `RecentsScenes` and `RecentsSplitActions`), `SplitPickerDrawer.kt` 327 (was 903; effects and parts split out), and the module's `SplitThreeHook.kt` 579 (was 943; WM Shell reflection, the divider and the answers to Folark are `ShellCalls`, `DividerSnaps` and `ToFolark`). Nothing changed in what they do. Tests for the few-cards size and the picture fit.

### Folders, themed icons, compact letters (14 November)
- Home folders: the new folder shape "Like icons" (Settings ▸ Dock & folders ▸ Folder shape) is the default. A closed folder takes the outline of the icon shape (cookie, diamond, square, …) instead of always being a rounded square, and its little icons sit far enough in that the corners don't cut them. The Theme preview shows the same. Squircle, circle and square stay as they were; a folder that was set to squircle keeps it.
- Themed icons for apps without a monochrome icon: when an app's own artwork fills most of the icon (a full-bleed disc or picture), the glyph is cut out of a tinted plate instead of being drawn as a solid blob, so these icons look like the real themed ones beside them. Small logos on a blank background are drawn as before.
- App drawer ▸ "Compact letters" (grid with letter headings): each letter is one cell before its apps, as tall as the icons and level with them, so the grid runs on instead of breaking into a short row per letter. Off by default; per screen.
- The A–Z bar draws the letters that have apps clearly and the others faint, and the whole strip takes a finger (the padding round the letters was outside the touch area).
- Measured on the razr fold, nothing to change: a cold start to home takes 243–253 ms folded and 288–299 ms unfolded (the baseline profile covers all of Folark's code), and in the background Folark drops to about 155 MB, with Coil and Recents already giving their memory back when Android asks.
- Tests: screenshot tests for the folder shapes (three icon shapes) and the drawer's letters, each on the outer and the inner display size; the references are in `src/test/screenshots`, `-Pfolark.recordScreenshots` renews them. The four deprecated test calls are replaced (Compose test rule v2, `idleFor`, an intent filter instead of a canned resolve result).

### Review, third round (14 November)
- Device status widget: the Bluetooth tile that asks for the permission looks like the rings beside it (an empty ring, "Allow" where the percentage goes, "Bluetooth" as its name) instead of a bare icon on a lower line; screen readers announce it as a button.

### Settings with fixed choices are enums (14 November)
- Code: the 90 remaining String settings with a fixed set of choices (drawer, dock, folders, icons, dots, home gestures, fold, Recents, taskbar, widgets, motion, fonts, the split picker) are enums now, 68 in all next to the Root modes. Each one keeps the text it was always stored as (`StoredChoice.stored`), so settings, backups and the Vector module's divider lock read back exactly as before; a test pins every stored text.
- A stored value that is not one of the choices reads as that setting's default everywhere. Some settings were read unchecked before (minus-one screen, icon rings, settings style, the taskbar handles and media icon, among others), and a damaged value could leave them showing no choice at all.
- Code: mixing up two settings, or a setting and a text, is a compile error now; Settings' `ChoicePicker` takes the enum itself, and the `LauncherSettings` constants for these choices are gone. The search index generator also reads generic functions (`fun <T> ChoicePicker`), so the index stays the same.

### Live pill without a bar (14 November)
- The Progress effect of the live pill (Settings ▸ Live activities) no longer draws a bar: the pill's rim fills round it in the app's colour, clockwise from the top, instead of the pill filling up from the left, and with no known end the rim breathes in that colour instead of a block sliding back and forth. On home and on the taskbar alike.
- The opened-up pill (long press) shows the progress as a ring round the app's icon instead of a bar under the text; a busy task with no known end has an arc circling the icon. The ring redraws by itself without recomposing the card.

### Code review, second round (14 November)
- System updates (Settings ▸ Backup & restore): the switch shows whether the updates are really blocked (it read only whether the update app was switched off, and showed "on" while the updates were held back). The update app's own state is shown at once; with root, its real background permission is read a moment later.
- Clipboard history (Settings ▸ App drawer ▸ Clipboard row): "Keep copied items" for Always (as before), 1 hour, 1 day or 1 week; older items and their pictures go by themselves.
- Scheduled pairs: their notification shows Folark's own split-screen icon instead of an old Android one.
- The notification dots, icons and lists are built off the main thread (a burst of notifications no longer holds up the screen); app names are looked up in one shared cache.
- Root actions (lock, Recents key, notification shade) run on one shared worker instead of a new thread each; background jobs that fail are logged instead of ending the app.
- The Settings search index is built from the page list wherever it lives, and the build stops if it finds no pages (an empty index would quietly take every setting out of the search).
- Code: the taskbar is its own module, `:feature:taskbar` (27 files, about 6,000 lines, with its texts, icons and the accessibility service). Its classes keep their names, so an accessibility service the user allowed stays allowed, and root grants it as before.
- Code: `SettingsRepository` is 720 lines (was 1,723): its 350 setters are in ten files by settings group, and reading the settings is `SettingsRead.kt`. `HomeViewModel` is 643 lines (was 1,043): the home entries, the mapping from stored rows to entries (a plain function, now with tests) and the icon picker (its own ViewModel) are separate.
- Code: `AppDrawerContent` is 288 lines (was about 800; the list and the grid share one item builder), `SettingsScreen` 197 (was about 750; one state for all its dialogs), `LauncherShell` 165 (was about 490; the drawer's slide is one small class) and `RecentsScreen` 197 (was about 380; picking apps for a split is one small class).
- Code: `Workspace()` takes two bundles, its settings and its actions, instead of 53 parameters, with no defaults, so a forgotten callback is a compile error rather than a dead tap. Widgets, their placeholders, built-ins and stacks share a `WidgetEntry` interface; the fit, drag and resize checks use one helper.
- Code: three process-wide objects are injected singletons now (split overlays, "Folark on screen", the module's settings cache); the four that stay process-wide (crash log, root modes, haptics, taskbar host) say why. The modes of Settings ▸ Root are an enum, stored as the same text as before (the first group of the String settings). 70 public declarations of the feature modules that nothing outside used are `internal`.
- Code: one place for the shell-safety checks (also used by the split history), one name for the module's preferences file, one sender for notification taps (three copies before); a fade that was animated but never drawn is gone.

### Code review (13 November)
- System updates (Settings ▸ Backup & restore): switching them off remembers each AppOp mode (running in the background, wake locks) of the update apps, and switching them on puts those modes back; it set "allow" before, whatever the phone had.
- Page bounce (Settings ▸ Home): turning it on or off takes effect at once (it was read only when home first appeared). It also decides whether pulling the first page opens the minus-one screen.
- App search in the drawer and the split picker: each app name is folded (accents, case, words, initials) once and kept, so a keystroke compares strings instead of normalising every name again. The answers are unchanged (checked against the old matching on 177,000 name and query pairs).
- Recents no longer finishes itself twice when it closes (Android logged "Duplicate finish request"); the undo bar stops collecting while the screen is stopped.
- Code: `Workspace()` is about 480 lines (was 1,060) and `HomeScreen()` about 440 (was 1,290). The widget drag, the page gestures and the unfold animation, the entries with their pending moves, the widget bind pipeline, the drag targets, the popups and dialogs, and the frame around the pages (status bar, dock, look settings) are files of their own with the same behaviour. Where a widget fits and what it stacks onto are plain functions with tests.
- Code: the new module `:core:root` holds everything that runs `su` (RootShell, RootTasks, RootGrants, RootFeatures, SystemTaskbar, SystemUpdates and the RootMain helper) and its tests; the data layer, the screens and the app build on it. "Check screenshots" moved to `ScreenshotCheck` in the data layer.
- Code: no blank lines inside import blocks and no wildcard imports of Folark's own packages; the three change notices to the Vector module share one helper; the root grants check runs on the app scope.
- Scheduled pairs: the receiver for boot and time changes is switched on only while a pair has a schedule. Without one, those broadcasts started Folark's whole process for nothing, also in a profile where Folark is installed but never opened (a private space), where a second launcher process then sat in memory. Saving a schedule switches it back on.
- The scrims of the app drawer, the widget picker and the drawer's folder editor call the newest close callback (their tap detectors live as long as the scrim and kept the first one they saw); the dock's drop highlight follows a replaced drag controller.
- Build: `-Pfolark.plainDebug` builds the debug APK debuggable and without R8, for the debugger and the Layout Inspector; the default debug build is unchanged. The VerifyError that once made R8 necessary is gone (ART verified all 6,469 Folark classes of a build without R8 on a phone).

### Moving icons on home
- The dragged icon keeps the spot it was picked up by and its real size (it used to jump to centre itself under the finger at a fixed 52 dp), and lifts with a short grow.
- On drop the icon glides into its cell; dropped on App info, Uninstall, Split or the taskbar, or on a full dock, it glides back to where it was.
- The cell it will land in is the one under the icon (not under the finger), shown as a faint outline of the icon that glides from cell to cell instead of a jumping white dot.
- Turning the page while dragging: a wider edge strip (40 dp instead of 20) that turns after a short hold (0.4 s) and, held on, again after a pause, instead of at the first touch and straight on; the same for apps, folders, shortcuts and apps dragged in from the dock or the app list.
- Picking up: a little finger drift during the hold no longer cancels it; in Edit home an icon moves as soon as it is dragged (no long-press), and home swipes pause while editing.
- Home grid: up to 10 columns and 10 rows (was 8).

### Energy (review, 10 November)
- Taskbar: the music progress line is drawn again only when it has moved about a pixel (every 1–10 s instead of twice a second for as long as music plays), and not while the bar is hidden.
- Notifications held for later delivery are saved a few seconds after the last change, not with every held message (each save rewrote the whole settings file); saved at once when the listener stops.
- The hinge is read from its non-wake-up sensor where the phone has one (Android's default hinge sensor may wake the processor for each reading).
- Recents: the glow on a picked card breathes four times and then rests, instead of redrawing every frame while Recents stays open.
- Smartspace: the next calendar event is worked out from the widget's existing minute clock instead of a second, separate timer that woke the app every minute even with the screen off.
- Timer rings on app icons (a running stopwatch or call) redraw only the ring each second instead of rebuilding the whole icon.

### Adding and removing apps (redesign)
- One "Remove…" in the long-press menu: a page with Remove from home (or from the dock), Hide from app list and Uninstall, each with a line saying what it does; Uninstall only for apps that can be uninstalled.
- Undo instead of "are you sure": "Spotify removed from home · Undo" (also for the dock, hiding, and several apps at once); the app goes back to its own place.
- A shorter long-press menu: App info, Split, Pop-up and Customize as an icon row on top; Rename, Change icon, Add to folder, Aspect ratio and the floating shortcut together on the Customize page.
- Dragging an app shows Remove, Uninstall and App info at the top (home, dock and app list).
- Add to home shows where it went: home jumps to the page and the icon pops in (a new page when home is full).
- Edit home (long-press empty space ▸ Edit home): a minus on every icon, tap to select several, then Remove, put in a Folder, Move to another page, or Add apps from a list.
- Hidden apps at the end of the app list, to open or show again; optionally behind the fingerprint (Settings ▸ App drawer ▸ Lock hidden apps).
- Add new apps to home (Settings ▸ Home), and a dot under apps installed lately until they are opened.
- The same words and icons everywhere: × for remove, an eye for hide, a bin for uninstall.

### Fixes and checks (review, 10 November)
- Root: commands run under a watchdog instead of a `timeout` prefix, which broke every root script starting with a variable, `if` or `for` (Recents screenshots, closing apps, keeping pinned apps alive, the system taskbar mode, the module log fallback) and could take the root shell down.
- Scheduled pairs: Folark asks for notifications when a schedule is saved (Android 13+), and the schedule dialog says when they are off; a pair opens straight away only while a Folark screen is really in front (it could open over other apps); the next alarm is laid before the receiver finishes; alarms are re-laid only when a pair or its schedule changes.
- Split picker: Swap really puts the picked app in the other half (and the size on the right app); no Swap for three apps.
- Search switches: "turn off …", "… off", "switch off …", "disable …" all mean off (some did the opposite); Do Not Disturb and auto-rotate toggle properly; the flashlight follows its real state.
- Recents ▸ Native peek (System UI) now does what it says: on, System UI's own peek first; off, the divider is dragged; each is the other's fallback.
- Recents opens fast again: its screenshot cache is halved when Folark leaves the screen and emptied only in the background (Android 14+ emptied it on every app opened from Recents).
- Drop-to-share on the taskbar: files from other apps are copied while the drop allows it and handed on from Folark, with a clear message when the source app keeps them locked.
- Muted notification channels: listed in Settings ▸ Notifications with Unmute / Unmute all; muting and unmuting take effect at once, the live pill included.
- Video background: "Video plays for" 15 s, 30 s (default), 2 min or Always (Settings ▸ Theme).
- File search: pictures, videos and sounds; documents with "Documents too" (Android's All files access).
- Clocks refresh when the screen comes on and when the time or time zone changes; the status bar keeps its last state while the drawer covers home; busy icon rings hand their spin over instead of freezing; app-usage scores survive a launch made right after a cold start.
- Build: string resources are checked and the Settings search index is regenerated before every build (Gradle tasks `checkStrings` and `generateSettingsIndex`, no Python needed); a light `lint.xml`.
- Tests for root scripts with `if`/`for`/variables, the search switches, and pair schedules on weekdays and daylight-saving days. Dead code, unused strings and icons, old settings names and compiler warnings removed.

### Efficiency and fixes (audit)
- One hinge listener for all of Folark (HingeSensor): the live hinge effect, the hinge tilt of home and the wallpaper following the hinge share it, at the fastest rate any of them needs, and it stops when none does.
- Weather widget: "Sky moves for" 15 s, 45 s (default), 2 min or Always (Settings ▸ Home screen ▸ Folark widgets).
- Battery: calendar sync no longer makes Folark read the calendar in the background; it is read when the smartspace widget is showing (and on every return to home).
- Battery: the weather widget's sky moves for 45 s each time home comes back or the widget scrolls into view, then rests (a phone left on home drew rain at 30 frames a second until the screen went off).
- Battery: a busy icon ring spins for 30 s and then rests, and it redraws only the ring (it recomposed the icon every frame).
- Battery: the status bar and the notifications widget redraw only when what they show changes (every notification update made new icon objects, so they redrew on every download tick).
- Battery: over an app with only the taskbar's pull handles showing, the list of open apps is read when the bar opens, not on every switch between home and an app.
- Battery: an ongoing notification already shown (a download, a timer, navigation, music) rebuilds dots, people tiles, widgets and the live pill at most once a second instead of on every update.
- Battery: the taskbar's app watch (without the accessibility service) pauses on the cover screen when there is no bar there, instead of reading the usage history every 1–3 s; it resumes on unfolding.
- Split drawer: leaving it without a pick after choosing 33/33/33 now closes the half-made split again (it stayed half made).
- Folders that open apps from the tile: switching the tile between 2×2 and 3×3 no longer leaves old places that could open the wrong app.
- Wallpaper follows the hinge: Android's zoom call is looked up once, not on every frame of a hinge move.
- An ongoing download or timer no longer recomposes the whole home shell every second: the live pill and the icon rings read the live list on their own, and app notifications are read by the long-press menu only when it opens.
- Icon rings: each app's ring is its own state, so a ticking download redraws one icon, not every icon on home and in the drawer.
- The shared second clock (live pills, cards, timer rings) stops while home is behind an app.
- Live widget resize: only the widget being resized recomposes per frame; it goes back to its cells if edit mode closes mid-drag; its size is sent in 16 dp steps.
- Folark's own widgets (top apps, note, now playing, mixer, device status) redraw only when widget settings change, not on any setting.
- The settings watch behind app launches and icon theming, and the weather place watch, survive a single failure instead of stopping for good.
- Widget picker: a preview of a previous choice can no longer crash it.
- Taskbar previews: the record of when pictures were read no longer grows without end.

### Home screen
- Live widget resize: while a resize handle is held the widget's frame follows the finger (not just whole cells) and the widget lays itself out at that size as it goes; it settles on the cells when let go.
- Open apps from the folder tile (Settings ▸ Dock & folders ▸ Folders): a tap on an app in a 2×2 or 3×3 folder tile opens that app; the label, a free place or the "+N" place opens the folder.
- Wallpaper follows the hinge (Settings ▸ Theme ▸ Home backdrop, phones with a hinge sensor): the home picture zooms in a little as the phone folds and back out as it opens; Android's own wallpaper too, where Android lets a launcher zoom it.
- Ring around icons (Settings ▸ Icons & badges ▸ Notifications): a ring fills with a download's or upload's progress, ticks round with a running timer, spins for work without an end, and with "Progress & unread" circles apps with new notifications.

### Taskbar
- Lock taskbar apps (Settings ▸ Taskbar ▸ Apps on the bar): nothing is added, removed or moved from the bar, the drawer, home or Recents; only the pinned-apps list in Settings changes it. Pins that followed the dock are kept as they are when locked.
- Swipe down to hide (Settings ▸ Taskbar ▸ Pull handles, on by default): a swipe down on the bar tucks it away to the pull handles, as the hide button does.
- Open apps as previews (Settings ▸ Taskbar, root): the recent apps on the bar show a small picture of the app window, with its icon in the corner, as Recents does.

### Settings
- Fixed: after System UI crashed once, Folark's own split stayed paused until the phone restarted, which hid the size buttons in the split drawer and turned the three-app split into a floating window. The pause now ends the next time System UI starts normally, and dropping a third app while it's paused says why.
- Settings sorted anew, one topic per page: Look & feel (Theme & colours, Icons & badges, Motion & haptics), Home screen (Home screen, Dock & folders, Gestures), Apps & multitasking (App drawer, Taskbar, Recents, Split screen & peek) and Phone & system (Displays & fold, System, Permissions, Root, Backup). Everything about split screen and peek is now on one page, wherever the split starts from.
- Each page has one live preview pinned on top that stays while the settings scroll under it. A change brings the view it touches to the front (the menu, the glass, the backdrop, the dots…) and the frame lights up; slider values show while dragging. Tap the chips to switch views, or the title to fold the preview away.

### Split screen
- Efficiency: the animated previews in Settings (taskbar, split drawer, icon nudge) pause while scrolled out of sight; Folark's code is compiled ahead of time at install (baseline profile), for a faster first start of home, the drawer and Recents; Compose may skip redrawing parts whose settings and apps didn't change (stability config).
- Split screen (Settings ▸ Recents & split screen): faint marks at ⅓, ½ and ⅔ while dragging the divider, and a let-go near one lands on it; a haptic tick at each mark; sizes kept when the phone turns or folds; each set of apps reopens at the sizes it had last time; the divider can be locked (2 apps, 3 apps or always; also from the taskbar's split menu); while text or a picture is dragged out of an app in split screen the panes light up; peek view's divider flung towards the strip closes that app (off by default).
- Three apps: 50 / 25 / 25, 25 / 50 / 25 and 25 / 25 / 50 in the taskbar's split menu.
- Scenes keep their sizes: a split added to home or the taskbar from Recents opens at the sizes it had (free sizes, three apps, peek), and peek scenes show a peek mark on home.
- Recents: with three apps picked for peek view, tap the one to show big.
- Taskbar: long-press a pinned scene to open it another way this once: peek view, half and half, first app ⅔ or ⅓; a three-app scene as a third each or as peek view (middle app big).
- Taskbar: the mark between pinned and recent apps can be a line, a bold line, a dot, a gap or nothing (Settings ▸ Taskbar).
- Efficiency (taskbar): icons are kept per dark / light theme (switching back finds them drawn), and pinned icons load together in the background.
- Efficiency (home): a widget being placed reads its name and icon off the main thread; live pills and cards share one clock; the weather animation looks less often whether it is scrolled back in.
- Recents opens faster: the task list and the split are read at once, all saved screenshots come in one root call and show together, apps are looked up by index, the memory badge is read again only after 30 s, and the root helper isn't started again for apps it had no picture for a moment ago. Cards recompose only when what they show changes.
- Recents: split cards show the split as it really is (a third, peek, three apps side by side as placed), when Android reports where the apps sit.
- Recents: a split card dropped on the taskbar is pinned there as one scene (single apps as before).
- Recents: optional haptic tick for each card scrolled past (Settings ▸ Recents ▸ Motion ▸ Tick while scrolling).
- Efficiency (data): deleting a scene removes its home shortcuts with one query; each app's own colour (themed icons) is kept across restarts and read again only after an update; text patterns in search and root parsing are built once.
- Efficiency (System UI module): reflection is looked up once and kept (it ran on every frame of a divider drag); split events go to Folark in batches; System UI's questions to Folark wait 0.4 s at most.
- Efficiency (split screen): a third app started from its intent is found from System UI's split events instead of re-reading the window list; window-list reads without events are fewer; the window-list parser only reads the lines that matter.
- Efficiency (settings): the settings are built once per change, not once per reader.
- Three-app split: a third pane System UI says yes to but doesn't show no longer counts; the third app then floats over the split.
- Divider sizes: the module checks that the divider stayed at 30 / 70 % after a snap; where System UI moves it straight back (50/50 only), the split drawer and the taskbar's split menu stop offering the sizes until System UI restarts.
- The crash guard no longer pauses Folark's module after a reboot (System UI starting right after the phone booted is a restart, not a crash), and a pause ends when the phone restarts. A false pause hid the split drawer's size row and blocked three-app split.
- Three-app split: the module finds System UI's startTask / startIntent for the third pane by their leading parameters (the split index in the first number after them) and reports why it failed; the divider stops leave three-app layouts alone.
- The split drawer's Size row shows whenever Folark's module runs, labelled 30/70, 50/50, 70/30; picking a size turns peek off.
- Switching apps in peek view (tapping the app peeking in) no longer crashes System UI: Motorola's StageCoordinator.setSideStagePosition picks a stage by each split listener's place in its list, so one listener more than apps (Folark's) threw IndexOutOfBounds. Folark's listener steps out while it runs.
- Recents: split cards take a dropped app as the third whenever Folark's Vector module runs (not only with the three-app split setting on).
- Split drawer: Peek is a symbol like the size buttons.
- Peek view no longer crashes System UI: while Motorola's own divider animation runs (to peek, half and half, closing, its three-app layouts) Folark's sizing keeps out of it; switching layouts under it mid-way wiped data Motorola reads every frame.
- Three apps: moving a divider resizes the apps too (they kept their old widths and were cut off): the all-on-screen layout is laid out at the dividers.
- Recents: an app dropped on a split card joins it as the third app (Recents went home and the app floated): the split is made again and the third added once it has settled, as the split drawer does.
- Split check: with root, "10. Last System UI crash" shows what System UI died of last.
- The split divider stays where you let go, for two apps and three (Settings ▸ Recents & split screen ▸ Divider stays where you let go, on by default): Motorola only knew half and half, peek and closing, so 70/30 jumped to peek view. Between 15 % and 85 % of the screen the divider stays put and the apps take exactly that size; nearer the edge peek view and closing still work. Three apps stay as let go while each has at least 15 % of the screen.
- Recents: "Add split to home screen" / "Add 3-app split to home screen" in a split card's long-press menu (saved as a scene, the same scene reused when those apps were saved before, with a shortcut on the home screen of the display Recents is on).
- Recents: peek view is a symbol on the picking bar, and takes three apps where Folark's Vector module runs (Motorola's three-app peek: the first app picked big in the middle, the other two peeking in at the edges); a three-app split card's "Peek view" switches to it too. Without the module it stays two apps.
- The third app of a three-app split waits in System UI until the new two-app split has settled: it went into the split shown before (System UI was still forming the new one) and no three-app split came of it. The module now logs the split state before and after the third app.
- Three apps a third each: a third app joining a split now makes three equal thirds (33 / 33 / 33) instead of Motorola's carousel, where one app shrank to a 10 % strip and the split looked like two apps. Folark's Vector module uses the even three-app layout Motorola already has but never picks on the Razr Fold. Also 33/33/33 in the split drawer's corner next to 67/33 · 50/50 · 33/67 (pick two more apps, made a real three-app split whatever the setting), "A third each" in the taskbar's split menu with three apps, and Settings ▸ Recents & split screen ▸ Three apps a third each (on by default; off keeps Motorola's carousel).
- A third / two thirds for two apps is usable now: Motorola's own sizing only knows 50/50 and its 5/90 layouts and kept the smaller app as wide as the bigger one, cut off under it. For ⅓ and ⅔ Folark's Vector module lays the two apps out side by side at the divider, each really that wide.
- The divider stops at ⅓, ½ and ⅔ (33 / 50 / 67 %, the sizes Motorola's split screen lays apps out at; Settings ▸ Recents & split screen ▸ Divider stops). Folark's Vector module adds the stops in System UI after every rebuild of the divider's stops (DividerSnapAlgorithm.updateTargets), so they no longer fall back to 50/50 after a move; three-app layouts keep Motorola's own.
- Works on the Razr's Android 17 build again: the module finds System UI's split calls by their leading parameters and passes a real InstanceId; the split drawer docks beside the app with `startTasks` (System UI's `startIntentAndTask` throws there) after waiting for its task to reach WM Shell; the Native engine falls back to the commands when System UI turns a request down. Check split screen shows the reason for a failure.

### Taskbar
- Steps aside while the app drawer is open (or being pulled up) and comes back when it closes.
- The bar scrolls sideways when it holds more than fits (never from a pinned icon, nor on a drag up to split).
- Media controls show a progress bar, worked out from the player's last state (no polling); a drag seeks.
- Over a full-screen video the mini pill steps aside too, and the pull handles shrink to a thin strip so the player's corner buttons stay tappable.
- The launch glow reuses one window and caches its colour; the app watcher backs off while nothing changes and restarts properly after the screen was off.

### Home, drawer and look
- Opening or closing a folder in the app drawer never brings the keyboard up.
- Unfolding the phone opens the home pages out from the hinge (Settings ▸ Appearance ▸ Unfold animation).
- Per-app icon shapes (app menu ▸ Change icon ▸ Shape).
- A separate heading font, and six more fonts every phone has (Condensed, Light, Medium, Casual, Small caps, Cursive).
- Forgiving app search in the drawer and the split picker: initials ("gm"), letters in order ("gml"), one typo ("spotfy"), accents ignored; best match first.

### Setup and backup
- The first-run intro has a Split screen & taskbar page with live checks (overlay, usage access, the ADB grant with its command to copy, the Vector module).
- Backups also keep the apps the taskbar hides in, the split pairs used most and the system-control choices; **Share setup** sends the whole setup to another phone.

### Code
- Workspace.kt (1,801 → 1,118 lines) and AppTaskbar.kt (1,662 → 865 lines) are split into smaller files; the home grid's cells are separate composables that skip recomposition while unchanged.
- Split dumps are reused within a gesture (750 ms) instead of being read again.

## 2.1.0 (versionCode 210)

### Settings
- New **Start** page: whether Folark is your home app and has notification access (one tap to fix), quick switches (taskbar, Folark's Recents, Liquid Glass everywhere, notifications in long-press menus, app-open animation) and what's new, each line opening its page.
- Pages are listed in four groups: Look & feel, Home screen, Apps & multitasking, Phone & system. Shorter, consistent page descriptions; "Recents" is now "Recents & split screen".
- Taskbar, Recents and App drawer pages are split into separate cards (for example *Apps on the bar*, *Look & motion*, *Pull handles*, *Split screen from the bar*, *Placement*); rarely changed options sit under a folding **Advanced** row. A setting found with the search opens its Advanced section by itself.
- App drawer search options have their own *Search* card; the A–Z fine scroll sits with the A–Z bar; two-pane with the tabs.
- Appearance page: sub-headings for icons, weather & status bar, widgets and home pages.
- The search index is generated again (all new settings are findable; the Start page's shortcuts are left out so results point to the real pages).

### Taskbar
- Recent apps and running dots follow app switches while the bar is open over an app.
- Pull handles and the mini pill stay above the gesture strip in overlay mode; side handles are excluded from the back gesture.
- The app watcher pauses while the screen is off and checks at once on screen-on and when the bar opens.
- The hide button over an app is remembered for that app ("Keep taskbar open in this app again" undoes it).
- Pin / unpin from the long-press menu; drag a pinned icon along the bar to reorder.
- Drop an app from the drawer, the home grid or a Recents card onto the bar to pin it.
- An open split screen shows as one tile; a tap brings the split back.
- TalkBack actions on icons (split, floating window, shortcuts, pin, move left/right); haptics on every drop zone.
- Launch glow in the app's colour (or accent, white, off).
- Themes AMOLED and Neon; show animations Flip, Unfold and Pop.
- One accent colour helper for every highlight on the bar.

### Recents
- Older split pairs shown as one double card (switchable).
- The app you just left gets a fresh picture.
- Memory use per card with root (off by default).
- Drag a card onto the taskbar to pin its app.
- The tapped card grows into the app.
- Entrances Wave, Swing and Drop.

### App drawer
- Two-pane drawer when unfolded (off by default).
- Shortcut chips under the top search result.
- 27 more Android settings pages in search; pages the phone lacks are left out.
- A–Z bar: hold a letter, then slide to scroll smoothly.

### Split screen
- With Folark's Vector module the picker opens in the half beside the first app instead of full screen.
- Size row: ⅓, ½ or ⅔ for the picked app.
- Header below the status bar; last row clear of the taskbar; the picked icon glows; the picker uses Folark's accent colour.

### Animations
- App-open animations Pop and Unfold.

### Icons
- Five more icon shapes: Square, Arch, Hexagon, Diamond and Cookie.
- Themed icons in each app's own colour: **Own colour** (a bold plate of the app's colour, the glyph almost white) and **Soft colour** (a pale or deep plate tinted with it, the glyph in the colour). Apps without a themed icon get one made in their colour too ("Theme all icons").
- **Shape every icon** (on by default with a shape chosen): older apps' plain icons sit on a plate in a pale tone of their own colour, so they take the shape like the rest.
- The taskbar's launch glow reads the app's colour the same way as the themed icons.

### Haptics
- Settings ▸ Appearance ▸ Haptics: one switch, Light / Medium / Strong, and each moment on its own: opening apps (a crisp click), split screen (a rising double tap), closing apps (a soft thud, firmer for Close all), opening Recents (a gentle swell) and dragging (ticks on pick-up, drop zones and landing).
- Built from the vibration motor's own haptic primitives where supported, Android's standard effects otherwise; follows the phone's touch-feedback setting. A split plays only its own feel, not a launch click as well.

### Fixes and clean-up
- Android 16/17 API updates (background activity starts, widget sizes, VPN detection).
- Zero compiler warnings; deliberate uses of deprecated platform APIs are marked and explained.
- Removed a setting that did nothing (Recents "show actions") and 13 unused texts; one usage-access check instead of two.
