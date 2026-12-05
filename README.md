# Flicker – IPTV player for Google TV, Firestick, Android phones and Windows

*Flicker was called Tuner. The app ID (`com.titanejstudios.tuner`) and backups keep the old name so updates install over the top and nothing is lost.*

A TiviMate-style live TV app by Titan EJ Studios. The TV and phone app is Kotlin, Jetpack Compose and Media3 ExoPlayer; the Windows app (`desktop/`) is Compose Desktop with VLC.

## What it does
- **Live TV** from M3U playlists and Xtream logins, with a TV guide, catch-up, favourites, multi-view and backup links when a stream drops.
- **Films and series** from your playlist, plus **Plex, Emby and Jellyfin** libraries, all in one search.
- **Recordings, reminders and series links**, including your followed teams' matches.
- **YouTube** with subscriptions, a queue and Watch later.
- **Sync** between TVs, phones and the PC (playlists are encrypted with your Google account).
- **Android Auto** for radio and favourite channels on the phone.

## Get it
Each release on the [Releases page](https://github.com/titanejstudios/Flicker/releases) has the Android APK and the Windows installer. Installed copies update themselves from there (Settings › Update Flicker).

## More
| | |
|---|---|
| [docs/building.md](docs/building.md) | Building, GitHub releases, installing on a TV, project layout |
| [docs/setup.md](docs/setup.md) | One-off setups: Google Drive sync, YouTube, IMDb ratings, Trakt |
| [docs/remote-controls.md](docs/remote-controls.md) | Remote buttons and Google TV extras |
| [docs/limits.md](docs/limits.md) | Limits worth knowing |
| [docs/home-assistant.md](docs/home-assistant.md) | Home Assistant (older feature) |
| [docs/history.md](docs/history.md) | What was new in 5.4 and earlier |

## Releasing
Open a pull request with `vX.Y.Z` in its title and a `## Release notes` section in its description. The build, Windows and virtual-TV checks must pass; merging tags and publishes the release.
