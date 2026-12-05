## Automatic builds on GitHub
GitHub builds Tuner for you, runs the tests, and can publish each version so the TV updates itself.

1. **Make a GitHub repository** (it can be private) and upload this whole `Tuner` folder to it. GitHub Desktop is the easiest way: File › Add local repository › pick the Tuner folder › Publish. From then on, every time you press *Push*, GitHub builds it. You'll see a ✓ or ✗ on the repo's **Actions** tab.
2. **Give GitHub your signing key**, so its APKs install over the ones you built yourself. On your PC the key is `C:\Users\<you>\.android\debug.keystore`. In PowerShell:
   ```
   [Convert]::ToBase64String([IO.File]::ReadAllBytes("$env:USERPROFILE\.android\debug.keystore")) | Set-Clipboard
   ```
   Then on GitHub: repo › Settings › Secrets and variables › Actions › New repository secret. Use the name `DEBUG_KEYSTORE_BASE64` and paste the copied text as the value.
   - Also add a secret called `TMDB_KEY` containing your TMDB key, so GitHub builds have film info built in too. (On your PC the key lives in `keys.properties`, which is deliberately never uploaded.)
3. **Get the APK**: open the build on the Actions tab › Artifacts › `tuner-apk`.
4. **Let the TV update itself**: in GitHub Desktop, Repository › Create tag, enter `v5.4.1` (always a higher number than last time), then push. GitHub then publishes a release with the APK. On the TV: Settings › Update Tuner › set the repo (`yourname/Tuner`) › Check now › Install.
   - The TV can only see releases of a **public** repository. If yours is private, download the APK from the release and use the "From your computer" upload instead.

If a build goes ✗, open it and send me a photo of the red error lines.

Version numbers: the version is set in `app/build.gradle.kts` (`"5.4"`), or comes from the tag for GitHub releases. The internal version code is worked out from it (5.4.1 → 50401), so a newer version always installs over an older one.

## Build the APK
1. Open this folder in **Android Studio** (File → Open), and let Gradle sync.
2. **Build → Build App Bundle(s) / APK(s) → Build APK(s)** gives you `app/build/outputs/apk/debug/app-debug.apk`.
3. Install it over the old version. Everything from 2.0 carries over; the first launch re-downloads playlists and guides into the new database.

## Install on the Google TV
- **Send Files to TV / Downloader**: enable developer options (Settings → System → About → click *Android TV OS build* 7×), allow *Unknown sources* for that app, then send and open the APK.
- **ADB**: `adb connect <tv-ip>:5555` then `adb install -r app-debug.apk`.

## Project layout
```
app/src/main/java/com/titanejstudios/tuner/
  MainActivity.kt            entry point, deep links, PiP, pop-ups
  TunerViewModel.kt          state: navigation, playlists, playback, reminders, PIN, search, VOD
  features/                  self-contained parts: Plex, football scores, app updates, Check everything
app/src/test/                tests of the pure logic (run on GitHub with every build)
.github/workflows/build.yml  the GitHub build
  data/                      M3U, Xtream, XMLTV, catch-up URLs, SQLite database, settings, repository
  recording/                 recorder (TS + HLS), background service, alarms, reboot handling
  integrations/              phone setup web server + QR, Home Assistant webhook
  playback/                  shared ExoPlayer (reconnect, pause buffer, tracks, stats, media session), multi-view
  tv/HomeScreen.kt           Favourites row + Continue watching
  tv/GuideRefreshWorker.kt   nightly refresh
  ui/                        Channels, Guide, Player, Search, Films/Series, Settings, Manage, dialogs
```
