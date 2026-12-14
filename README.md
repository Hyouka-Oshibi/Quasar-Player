# Quasar Player

An open-source, offline-first multiplatform local music player for **Android**, **Windows**, **macOS**, **Linux**, and **iOS / iPadOS (early preview)** featuring local library & playlist management, audio loudness balancing, zero-server playlist share codes, LAN Wi-Fi device sync, and optional external `yt-dlp` integration.

## Editions

- **Desktop (Windows, macOS, Linux):** Ships as a single clean installer with **no bundled `yt-dlp` or `ffmpeg`**. Starts in **bare local music player** mode (Library, Playing, Sync, Settings). In Settings, you can install official `ffmpeg` for universal local audio decoding (`.opus`, `.mp3`, `.m4a`, `.flac`, `.ogg`, `.wav`, `.webm`) and optionally install or remove external `yt-dlp`.
- **Android (`Bare` & `Full`):**
  - **Bare (`QuasarPlayer-bare.<version>.apk`):** Lightweight pure local music player (~15 MB) with zero `yt-dlp`, Python, or FFmpeg bundled. Uses AndroidX Media3 (ExoPlayer) natively for all local audio formats, playlists, and LAN Sync.
  - **Full (`QuasarPlayer.<version>.apk`):** Includes an optional `yt-dlp` frontend for user-provided media URLs and playlists. Uses the same package ID so you can switch between Bare and Full in-place while preserving your library and playlists.
- **iOS / iPadOS (`Bare` & `Full`):**
  - **Bare (`QuasarPlayer-<version>-ios-bare.ipa`):** Pure local music player using `AVPlayer` with zero embedded Python or `yt-dlp`.
  - **Full (`QuasarPlayer-<version>-ios.ipa`):** Sideloadable build with optional `yt-dlp` support.

## Why Quasar Player?
- **100% Free & Offline-First:** No accounts, no subscriptions, no ads. Your tracks live directly on your device (`Music/QuasarPlayer` or any folder you pick)—even without internet, your entire library and playlists stay playable.
- **Multiplatform (Kotlin Multiplatform + Compose):** Native Material 3 UI shared across Android, Windows, macOS, Linux (no Electron—runs under ~300 MB RAM on Desktop), and early iOS / iPadOS builds.
- **Universal Local Audio Support:** Plays `.opus`, `.mp3`, `.m4a`, `.ogg`, `.flac`, `.wav`, and `.webm` natively on Android/iOS and via official `ffmpeg` on Desktop.
- **Battery-Conscious Playback:** AndroidX Media3 (ExoPlayer) with hardware audio offload on Android, and foreground-gated artwork decoding/animations on all platforms.
- **Zero-Server Sharing & LAN Sync:** Share playlists or single tracks as compact text codes, or group devices on the same Wi-Fi to control playback and sync Sleep Mode timers.

---

## Features

### Library & Playlists
- **Pinned Playlists & Custom Order:** Pin playlists to the top, set optional author/mixtape notes, drag-to-reorder tracks, and display the first track's cover on playlist icons.
- **In-Playlist Search & Quick Jump:** Highlight the currently playing track across Library & Playlists, use **Find in Playlists**, tap the playlist name on the Playing screen to jump to it, or click/long-press the song title/art for quick actions.
- **CSV Playlist Import:** Import playlists of any size (including 1,000+ tracks) from standard `.csv` files containing track titles and artists.
- **Library Tools:** Multi-select batch actions, custom music folder picker (Android SAF / Desktop / iOS Files), library rescan, and file integrity checker.

### LAN Wi-Fi Device Sync & Group Sleep Mode
- **Multi-Device Discovery:** Automatically discovers Quasar Player instances on the same Wi-Fi (with manual IP entry fallback) across Android, Windows, macOS, Linux, and iOS.
- **Device Groups & Remote Control:** Invite nearby devices into a sync group to view live playback status, control playback remotely, and browse each other's libraries with automatic local-library match badges (**In Library ✓**).
- **Group Sleep Mode Sync:** When a device in a sync group turns on Sleep Mode, every device in the group automatically adopts the same timer. If multiple devices already have Sleep Mode on when joining, the device that joined first takes priority—and any later change syncs to the group.

### Playback & Gestures
- **Hold / Hover Next & Previous to Peek:** Long-press Skip Next/Previous on mobile (or hover on Desktop) to preview the upcoming or previous song and jump straight to it.
- **Adaptive Artwork Display:** Automatically adapts vertical, square, and widescreen thumbnails on the Playing screen, or lock to Square in Settings.
- **Play Next Queueing:** Queue any song right after the current track without editing saved playlists.
- **Audio Balancing (Stable Volume) & Smart Controls:** Gentle/Balanced/Strong loudness leveling, **Ignore Audio Focus** toggle (Android & iOS), **Sleep Mode**, **3-second Previous** rule, and native OS media controls (Lock Screen / Bluetooth / system media keys).

### Zero-Server Song & Playlist Sharing (`QPL` / `QTR`)
- **Tiny Text Share Codes:** Share a 50-song playlist in ~700 characters inside a single chat message, with optional author and note metadata.
- **Smart Local Matching:** Paste any `QTR1` / `QPL1` / `QPL2` code into the Library bar to match tracks already on your device.

### Optional External `yt-dlp` Frontend (Desktop Opt-In & Mobile Full Editions)
- Acts as a generic user-invoked frontend for [yt-dlp](https://github.com/yt-dlp/yt-dlp) to search or resolve user-provided media URLs and playlists (such as Creative Commons, public domain, or personal archived media), with built-in stream preview, background download survival, and self-updating `yt-dlp`.

### Built-In App Updates
- Checks [GitHub Releases](https://github.com/Hyouka-Oshibi/Quasar-Player/releases) (with automatic web-release fallback if GitHub API rate-limits shared IPs) and downloads matching edition updates on Android & Desktop.

---

## Tech Stack
- **Shared Core (KMP):** Kotlin Multiplatform (`:shared`), `kotlinx.serialization`, Ktor (`OkHttp` on JVM/Android, `Darwin` on iOS)
- **UI:** Jetpack Compose & Compose Multiplatform Material 3 (Android, Desktop, iOS/iPadOS)
- **Playback:** AndroidX Media3 / ExoPlayer (Android), FFmpeg + Java Sound (Desktop), AVPlayer + MediaPlayer (iOS)
- **Metadata & Tagging:** OkHttp, Moshi, JAudioTagger, and pure-Kotlin Ogg `OpusTags` parsing (plus optional external `yt-dlp` on Desktop / Full mobile builds)

## Installation

Download the latest release from [GitHub Releases](https://github.com/Hyouka-Oshibi/Quasar-Player/releases):

- **Android (8.0+):**
  - **Bare (local music player):** `QuasarPlayer-bare.<version>.apk`
  - **Full (includes optional yt-dlp frontend):** `QuasarPlayer.<version>.apk`
- **Windows (x64):** `QuasarPlayer-<version>-windows-x64.msi` *(If SmartScreen warns about an unrecognized publisher, click **More info → Run anyway**.)*
- **macOS (Apple Silicon / Intel):** Download the matching `.dmg`, drag **Quasar Player** into Applications, and if Gatekeeper blocks first launch run `xattr -cr "/Applications/Quasar Player.app"` once in Terminal.
- **Linux (x64):** `sudo apt install ./QuasarPlayer-<version>-linux-x64.deb`
- **iOS / iPadOS (16.0+, early preview):** Sideload `QuasarPlayer-<version>-ios-bare.ipa` (Bare) or `QuasarPlayer-<version>-ios.ipa` (Full) via **AltStore**, **SideStore**, **Sideloadly**, or **TrollStore**.

### Building from Source
Clone the repository (JDK 21+) and run:
```bash
./gradlew :shared:jvmTest :desktop:test :app:testBareDebugUnitTest :app:testFullDebugUnitTest
```

## Legal & Copyright Notice
Quasar Player is an independent, open-source local media player. It does **not** host, store, or distribute any copyrighted audio or media files, and does **not** circumvent DRM (such as Widevine or FairPlay). When using optional third-party tools such as `yt-dlp` with user-provided URLs, you are solely responsible for ensuring that your use complies with applicable copyright laws and the terms of service of any third-party websites you access.

## License
Licensed under the GNU General Public License v3.0 (GPLv3). See [LICENSE](LICENSE) for details.
