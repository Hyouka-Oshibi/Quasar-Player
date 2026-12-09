# Quasar Player

An open-source, offline-first multiplatform music player for **Android**, **Windows**, **macOS**, **Linux**, and **iOS / iPadOS (early preview)** with built-in YouTube & SoundCloud search/downloading, zero-server playlist sharing, external playlist importing (YouTube, SoundCloud, Spotify), and LAN Wi-Fi device sync.

## Why Quasar Player?
- **100% Free & Offline-First:** No accounts, no subscriptions, no ads. Your tracks live directly on your device (`Music/QuasarPlayer` or any folder you pick)—even without internet, your entire library and playlists stay playable.
- **Multiplatform (Kotlin Multiplatform + Compose):** Native Material 3 UI shared across Android, Windows, macOS, Linux (no Electron—runs under ~300 MB RAM on Desktop), and early iOS / iPadOS builds.
- **High-Quality Audio:** Uses embedded `yt-dlp` + `FFmpeg` for high-bitrate Opus audio on Android/Desktop (and native `.m4a` on iOS), while also supporting local `.mp3`, `.m4a`, `.opus`, `.ogg`, `.flac`, `.wav`, and `.webm` files.
- **Battery-Conscious Playback:** AndroidX Media3 (ExoPlayer) with hardware audio offload on Android, and foreground-gated artwork decoding/animations on all platforms.
- **Zero-Server Sharing & LAN Sync:** Share full playlists or single songs as tiny text codes over Discord/Messenger, or group devices on the same Wi-Fi to control playback and sync Sleep Mode timers.

## Honest Drawbacks
- Downloads free audio from YouTube and SoundCloud, which goes against their platform ToS.
- Requires downloading songs you want to keep offline (though stream preview is built in, and imported playlists auto-download only missing tracks).
- SoundCloud limits free downloads to lower bitrates (~64 kbps Opus / 128 kbps MP3), so YouTube is recommended for best audio quality.
- **iOS / iPadOS builds are still in early stages** and have not been thoroughly tested on physical iPhones yet—expect rough edges and report any issues.

---

## Features

### Search & Download
- **Fast Native Search:** Direct search for **YouTube** and **SoundCloud**, plus instant direct URL pasting (even for multi-hour mixes/videos).
- **Stream Preview:** Preview tracks before downloading.
- **Self-Updating `yt-dlp`:** Built-in `yt-dlp` updater in Settings across Android, Desktop, and iOS so extractor fixes don't require reinstalling the app.

### Import Playlists from YouTube, SoundCloud & Spotify
You can import full playlists straight into Quasar Player without any login or API keys—tracks you already own are matched locally and skipped so nothing gets downloaded twice:
- **YouTube & YouTube Music Playlists (Unlimited tracks):** Paste any public `youtube.com/playlist?list=...` or `music.youtube.com/playlist?list=...` URL directly into the **Library** or **Search** bar (or **Import Playlist**).
- **SoundCloud Playlists / Sets (Unlimited tracks):** Paste any `soundcloud.com/.../sets/...` URL directly into the **Library** or **Search** bar.
- **Spotify Public Playlists & Albums (1-Paste URL, up to 100 tracks):** Paste any `open.spotify.com/playlist/...` or `open.spotify.com/album/...` link directly into the **Library** or **Search** bar. Quasar Player reads the tracklist from Spotify and automatically matches & downloads each song from YouTube (using duration-aware matching to avoid 1-hour loops or covers).
- **Large (100+ / 1,000+ Tracks) or Private Playlists (CSV Import):** Because Spotify caps public embeds at 100 tracks, you can import playlists of any size (including 1,000+ songs, private/Liked playlists, or exports from Exportify, TuneMyMusic, Soundiiz, YouTube Takeout, or custom CSVs) via CSV:
  1. Export your playlist to `.csv` (for example with [Exportify](https://exportify.net/), or any CSV containing `Track Name` / `Title` + `Artist Name(s)` / `Artist`, or `Video ID` / `URL` columns).
  2. In Quasar Player, open **Create Playlist → Import from CSV** (Android & iOS) or **Import Playlist → Import from CSV** (Desktop) and pick the `.csv` file.

### LAN Wi-Fi Device Sync & Group Sleep Mode
- **Multi-Device Discovery:** Automatically discovers Quasar Player instances on the same Wi-Fi (with manual IP entry fallback) across Android, Windows, macOS, Linux, and iOS.
- **Device Groups & Remote Control:** Invite nearby devices into a sync group to view live playback status, control playback remotely, and browse/import each other's tracks and playlists.
- **Group Sleep Mode Sync:** When a device in a sync group turns on Sleep Mode, every device in the group automatically adopts the same timer. If multiple devices already have Sleep Mode on when joining, the device that joined the group first takes priority—and any subsequent change from any device syncs to the whole group.

### Playback & Gestures
- **Hold / Hover Next & Previous to Peek:** Long-press Skip Next/Previous on mobile (or hover on Desktop) to preview the upcoming or previous song and jump straight to it.
- **Adaptive Artwork Display:** Automatically adapts vertical, square, and widescreen thumbnails on the Playing screen (with smart YouTube letterbox/pillarbox detection), or lock to Square in Settings.
- **Play Next Queueing:** Queue any song right after the current track without editing saved playlists.
- **Audio Balancing (Stable Volume) & Smart Controls:** Gentle/Balanced/Strong loudness leveling, **Ignore Audio Focus** toggle (Android & iOS—keep music playing over social feeds), **Sleep Mode**, **3-second Previous** rule, and native OS media controls (Lock Screen / Bluetooth / system media keys).

### Library & Playlists
- **Pinned Playlists & Custom Order:** Pin playlists to the top, set optional author/mixtape notes, drag-to-reorder tracks, and display the first track's cover on playlist icons.
- **In-Playlist Search & Quick Jump:** Highlight the currently playing track across Library & Playlists, use **Find in Playlists**, tap the playlist name on the Playing screen to jump to it, or click/long-press the song title/art for quick actions.
- **Library Tools:** Multi-select batch actions, custom music folder picker (Android SAF / Desktop / iOS Files), library rescan, and file integrity checker.

### Zero-Server Song & Playlist Sharing (`QPL` / `QTR`)
- **Tiny Text Share Codes:** Share a 50-song playlist in ~700 characters inside a single Discord or chat message, with optional author and note metadata.
- **Smart Overlap Matching:** Paste any `QTR1` / `QPL1` / `QPL2` code into the **Library** or **Search** bar to preview and download only the songs you don't already own.

### Built-In App Updates
- Automatically checks [GitHub Releases](https://github.com/Hyouka-Oshibi/Quasar-Player/releases) (with automatic web-release fallback if GitHub API rate-limits shared IPs) and downloads updates directly on Android & Desktop.

---

## Tech Stack
- **Shared Core (KMP):** Kotlin Multiplatform (`:shared`), `kotlinx.serialization`, Ktor (`OkHttp` on JVM/Android, `Darwin` on iOS)
- **UI:** Jetpack Compose & Compose Multiplatform Material 3 (Android, Desktop, iOS/iPadOS)
- **Playback:** AndroidX Media3 / ExoPlayer (Android), FFmpeg + Java Sound (Desktop), AVPlayer + MediaPlayer (iOS)
- **Extraction & Tagging:** `yt-dlp` (`youtubedl-android`, Desktop binary, `ytdlp-apple` on iOS), FFmpeg, OkHttp, Moshi, and pure-Kotlin Ogg `OpusTags` parsing

## Installation

Download the latest release from [GitHub Releases](https://github.com/Hyouka-Oshibi/Quasar-Player/releases):

- **Android (8.0+):** Download `QuasarPlayer.<version>.apk` and tap to install *(allow "Install unknown apps" if prompted)*.
- **Windows (x64):** Download `QuasarPlayer-<version>-windows-x64.msi` and run the installer. *(If SmartScreen warns about an unrecognized publisher, click **More info → Run anyway**.)*
- **macOS (Apple Silicon / Intel):** Download the matching `.dmg`, drag **Quasar Player** into Applications, and if Gatekeeper blocks first launch run `xattr -cr "/Applications/Quasar Player.app"` once in Terminal.
- **Linux (x64):** Download `QuasarPlayer-<version>-linux-x64.deb` and install with `sudo apt install ./QuasarPlayer-<version>-linux-x64.deb`.
- **iOS / iPadOS (16.0+, early preview):** Download `QuasarPlayer-<version>-ios.ipa` (ad-hoc signed) and sideload via **AltStore**, **SideStore**, **Sideloadly**, or **TrollStore**.

### Building from Source
Clone the repository (JDK 21+) and run:
```bash
./gradlew :shared:jvmTest :desktop:test :app:testDebugUnitTest
```

## Contributing
Pull requests are welcome! Focus areas include extractor maintenance, Compose Multiplatform UI polish, iOS real-device testing, and playback efficiency.

## License
Licensed under the GNU General Public License v3.0 (GPLv3). See [LICENSE](LICENSE) for details.
