## Remote controls
| Where | Button | Action |
|---|---|---|
| Lists | OK / hold OK | Watch / options menu (favourite, hide, catch-up, reorder) |
| Guide | OK | On now → watch · finished → catch-up · upcoming → reminder |
| Guide | Hold OK | Menu: watch live, watch from start, remind me, favourite |
| Guide | ◀ ▶ at the edge | Move back/forward 30 min |
| Live TV | ▲ ▼ / CH+ CH− | Change channel |
| Live TV | ◀ | Channel list overlay |
| Live TV | ▶ | Previous channel (the last one watched for 10 seconds or more) |
| Live TV | Hold ▶ | Recent channels strip |
| Live TV | 0–9 | Jump to channel number |
| Live TV | OK | Show info · OK again opens the mini guide (or resumes if paused) |
| Mini guide | ▲▼ / ◀▶ / OK | Other channels / their programmes / watch, remind or catch-up |
| Timeshift | ◀ ▶ | Skip back 10 s / forward 30 s (forward past live = back to live) |
| Any player | Hold OK / MENU | Options: pause, audio, subtitles, stream info, PiP, catch-up… |
| Films / catch-up | OK | Play/pause |
| Films / catch-up | ◀ ▶ | Back 10 s / forward 30 s |
| Live TV | Hold ▼ | Favourites strip |
| Anywhere | Red | Sport |
| Anywhere | Green / DVR | Recordings |
| Anywhere | Yellow | Search |
| Anywhere | Blue | TV Guide on Favourites |
| Anywhere | Guide | Grid guide |
| Anywhere | TV | Back to the last channel |
| Apps | OK / hold OK | Open the app / hide or show it on Home |

Colour, Guide and TV buttons only work if your remote has them (the standard Chromecast remote doesn't; many TV remotes do).

## Google TV extras

**Live tab.** Settings › Google TV › *Channels in the TV's Live tab* → Favourites. Tuner copies them in about 20 seconds later, then again overnight and whenever favourites change. On some Google TV devices the Live tab only appears after restarting the TV, and some only show channels from apps Google has partnered with. If they don't appear in the Live tab, they still appear in the "Live Channels" app (free on the Play Store).

**Screensaver.** Google TV hides other apps' screensavers in its settings. To turn it on once from a computer, use adb:
```
adb shell settings put secure screensaver_components com.titanejstudios.tuner/.tv.TunerDream
```
To go back to Google's ambient mode:
```
adb shell settings put secure screensaver_components com.google.android.apps.tv.dreamx/.service.Backdrop
```

**Voice.** Google decides which app handles "play … on Tuner". If it opens YouTube or does nothing, use a Home Assistant script with `tuner://play?name=BBC%20One` instead, which always works.
