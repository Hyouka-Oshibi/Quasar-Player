# Quasar Player

An open-source, offline-first Android music player with built-in YouTube & SoundCloud search/downloading, zero-server playlist & song sharing, and low-overhead Media3 playback.

## Why Quasar Player?
- **100% Free & Offline-First:** No accounts, no subscriptions, no ads. Your tracks live directly on your phone (`Music/QuasarPlayer` or any folder you choose via SAF)—even without internet, your entire library and playlists stay playable.
- **High-Quality Opus Audio:** Uses embedded `yt-dlp` + `FFmpeg` to grab high-bitrate Opus audio from YouTube (along with embedded artwork and metadata), while also supporting local `.mp3`, `.m4a`, `.opus`, `.ogg`, and `.webm` files.
- **Battery-Conscious Playback:** Built on AndroidX Media3 (ExoPlayer) with hardware audio offload enabled whenever software DSP isn't active.
- **Zero-Server Sharing:** Share full playlists or individual songs as tiny text codes over Discord, WhatsApp, or any messaging app—no cloud accounts or servers required.

## Honest Drawbacks
- Downloads free audio from YouTube and SoundCloud, which goes against their platform ToS.
- Requires downloading songs you want to keep offline (though stream preview is built in, and imported shared playlists can auto-download missing tracks).
- SoundCloud limits free downloads to lower bitrates (~64 kbps Opus / 128 kbps MP3), so YouTube is strongly recommended for the best audio quality.

---

## Features

### Search & Download
- **Fast Native Search:** Direct Kotlin search integration for **YouTube** and **SoundCloud**, plus instant direct URL pasting (even for multi-hour mixes/videos).
- **Stream Preview:** Tap any search result to preview the audio before downloading.
- **Self-Updating `yt-dlp`:** Automatically checks for `yt-dlp` updates periodically, with a manual update button in Settings so extractor fixes don't require an app reinstall.

### Playback & Gestures
- **Hold Next / Previous to Peek:** Long-press Skip Next or Skip Previous on the playback screen to preview the upcoming or previous song (thumbnail, title, artist, duration)—**swipe up while holding** to immediately jump to it.
- **Play Next Queueing:** Long-press any song (in Library or inside a Playlist) while playing to queue it right after the current track—works seamlessly in both linear and shuffled queues without modifying your saved playlists.
- **Audio Balancing (Stable Volume):** Keeps loudness consistent across tracks with **Gentle**, **Balanced**, and **Strong** presets plus a transition gate that avoids boosting track lead-in silence.
- **Smart Audio Routing & Controls:** Automatic speaker mono downmix on built-in phone speakers (preserving stereo on headphones/Bluetooth), **Ignore Audio Focus** toggle (keep music playing while scrolling social feeds), **Sleep Timer**, **3-second Previous** rule, and full MediaSession support (lock screen, Bluetooth controls, KWGT widgets, and "Open With").
- **Live Playback Tab:** The bottom playback tab reflects live state—showing **Pausing** when idle/paused and switching to **Playing** when audio is running.

### Library & Playlists
- **Pinned Playlists & Custom Order:** Long-press any playlist to **Pin to Top**, **Edit** (name, optional author, and mixtape note), **Share**, or **Delete**. Drag pinned playlists to set a permanent custom order.
- **Smooth Reordering:** Root-coordinate drag-to-reorder for playlist songs with smooth placement animations, edge-safe drag handles, lively mauve auto-scroll edge fades, and a 1-tap **Move to Top of Playlist** shortcut.
- **In-Playlist Search & Find in Playlists:** Search inside any playlist, highlight the currently playing song across Library & Playlists, and use **Find in Playlists** on any song to see every playlist it belongs to (`Track #N of M`) and scroll straight to it.
- **Quick Navigation:** Tap the active playlist name on top of the playback screen to jump straight to that playlist, or long-press the album art / song title for full track actions plus **Show in Playlist** / **Show in Library**.
- **Library Tools:** Multi-select batch actions, custom SAF folder picker, library rescan, and a built-in broken-file integrity checker.

### Zero-Server Song & Playlist Sharing (`QPL` / `QTR`)
- **Tiny Text Share Codes:** Share a 50-song playlist in ~700 characters—fits comfortably inside a single Discord or chat message, with optional playlist author and note metadata.
- **Native Messaging Share Sheet:** Opens Android's Share Sheet directly with Copy and messaging apps front and center (filtering out file/cloud-storage apps like Google Drive).
- **Smart Code Detection & Overlap Matching:** Paste any shared song (`QTR1`) or playlist (`QPL1`/`QPL2`)—even wrapped inside a chat message—into the **Library** or **Online Search** bar (or **Create Playlist -> Import from Clipboard**):
  - Automatically matches tracks you already own (by source ID, filename / Opus `purl` tag, or metadata) so nothing gets re-downloaded.
  - Shows a rich preview (first song thumbnail, track count, total duration, author/note) and batch-downloads only the missing YouTube/SoundCloud tracks in the background while preserving original track order.

### Built-In App Updates
- Automatically checks [GitHub Releases](https://github.com/Hyouka-Oshibi/Quasar-Player/releases) on launch when connected to Wi-Fi (with a **Skip** option per version), plus manual checking in Settings.
- Downloads new release APKs in-app with a progress bar and launches Android's installer directly.

---

## Tech Stack
- **Language & UI:** Kotlin, Jetpack Compose, Material 3
- **Playback:** AndroidX Media3 (ExoPlayer + MediaSessionService) with hardware audio offload & custom PCM `AudioProcessor`
- **Extraction & Tagging:** Embedded `yt-dlp` + `FFmpeg` (`youtubedl-android`), OkHttp, Moshi, JAudioTagger, and native Opus `OpusTags` parsing
- **Storage & Settings:** Jetpack DataStore Preferences, JSON library index, portable `.m3u` playlists, and Android Storage Access Framework (SAF)

## Installation

### For Listeners
1. Download the latest `.apk` from [GitHub Releases](https://github.com/Hyouka-Oshibi/Quasar-Player/releases).
2. Tap the downloaded APK on your Android device (Android 8.0 / API 26+) to install. *(You may need to allow "Install unknown apps" in Android settings.)*
3. Future updates can be installed directly from inside the app via the built-in GitHub updater.

### For Developers
Clone the repository, open it in Android Studio (JDK 17+), and run or build with Gradle:
```bash
./gradlew testDebugUnitTest assembleDebug
```

## Contributing
Pull requests are welcome! Focus areas include extractor maintenance, Compose UI polish, playback efficiency, and playlist/sharing enhancements. Please keep modifications aligned with the existing Kotlin style and low-overhead playback design.

## License
Licensed under the GNU General Public License v3.0 (GPLv3). See [LICENSE](LICENSE) for details.
