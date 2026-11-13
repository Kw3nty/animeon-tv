# AnimeON TV (cc.animeon.tv)

Android TV / Google TV client for animeon.cc (Kotlin, Jetpack Compose for TV, Media3/ExoPlayer).

## Build

```
tools\build.cmd assembleDebug      -> app\build\outputs\apk\debug\app-debug.apk
tools\build.cmd assembleRelease    -> app\build\outputs\apk\release\app-release.apk
```
Result and errors: `build.log` (last line `BUILD_EXIT=0` = success).
Both variants are signed with `keystore\animeon-tv.jks` (`keystore\keystore.properties`).
**Back up the keystore** - without it updates cannot be installed over the existing app.

## Autonomous test (no human needed)

```
tools\test.cmd                      full run: emulator -> build -> e2e -> opens report
tools\test.cmd --only home,player   selected steps
tools\test.cmd --apk app\build\outputs\apk\release\app-release.apk
python tools\e2e.py --keep-data --no-install --skip login,logout
```

* Emulator: AVD `tv34` (Android 14, TV 1080p), started by `tools\emu.ps1`.
* Navigation is D-pad only (like a real remote). The script reads the UI via uiautomator
  (Compose `testTag`s) and the app's `AnimeOnE2E` logcat lines (focus / panel / player state).
* Steps: home, rows, search, catalog, schedule, guest, login (TV pairing code + email),
  lists, history, player (playback, seek, voice switch, next episode, progress saves),
  sync (checks history/voice on the site via API), stats (plays > 60 s and checks that a minute reached
  `/api/analytics/watch-event`; reports the change of `/api/analytics/stats`), logout.
* Test account credentials: `D:\AndroidDev\secrets\test-account.json` (`login`, `password`).
* Output: `e2e\<timestamp>\report.md`, `report.json`, screenshots, `sheet.jpg`, logcat,
  diagnostics (cold start, janky frames, memory, ANR / errors). Latest run: `e2e\LATEST.txt`.

## Helpers

* `tools\tv.ps1` - adb macros: `install ';;' launch ';;' wait 3 ';;' keys DPAD_DOWN 3000 BACK ';;' ui`
* `tools\shot.cmd`, `tools\small.py`, `tools\sheet2.py` - screenshots / contact sheets.
* `tools\probe_stream.py <slug> <ep>` - resolves Kodik links of every voice via the site API and checks the CDN.
* `tools\probe_tls.py host ...` - TLS handshake check per IP (the Kodik CDN *.solodcdn.com drops ~1 of 3 handshakes;
  the player retries quickly and shows a hint to pick another voice if a source stays slow).

## Code map (app/src/main/java/cc/animeon/tv)

* `data/` - Net (HTTP, cookies), Repo (site API), Models, Prefs.
* `ui/` - MainActivity (nav rail), Home, Catalog, Details, UserScreens (search, schedule,
  lists, history, login, settings), Components (cards, rows, focus memory), Theme.
* `player/` - PlayerActivity (TV controls, episodes/voices/subs/quality/speed panels),
  PlayerController (sources, progress sync), WatchStats (profile statistics / XP, see below).

## Watch sync with the site

Two independent channels, both needed (the site player sends both):

* **History** ("История", continue watching): `POST /api/user/history` from `PlayerController.saveProgress`
  every 30 s, on exit and when an episode is watched (+ `PUT /api/user/watchlist/progress`).
* **Profile statistics** (watch time, titles, episodes), XP, levels, quests: `POST /api/analytics/watch-event`
  from `player/WatchStats.kt` - the history does not count there. Same rules as the site player:
  a minute of really played video per event (`watch_seconds` <= 300, failed minutes are re-sent),
  a position-only event on pause (<= 1 per 10 s), `source` "animeon" with the playback token `pst` of
  `/api/playback/resolve` (bound to `X-Watch-FP`, renewed before expiry / after 400-403) or "kodik" without it,
  `ia` = remote key presses, "Вы ещё смотрите?" when the site answers `presence_required`
  (also after 4-6 h without a key press or 10-15 auto-next episodes in a row).
  JVM tests of these rules: `tools/watchstats-test` (`gradle test`, needs only Maven Central).
