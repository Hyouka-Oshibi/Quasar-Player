import Foundation
import AVFoundation
import MediaPlayer
import UIKit
import QuasarIosUI

@MainActor
final class IosAudioPlayer: ObservableObject {
    @Published var currentTrack: Track? = nil
    @Published var isPlaying: Bool = false
    @Published var currentPositionMs: Int64 = 0
    @Published var durationMs: Int64 = 0
    @Published var shuffleEnabled: Bool = false
    @Published var repeatMode: Int = 0 // 0 = OFF, 1 = ONE, 2 = ALL
    @Published var activePlaylistName: String? = nil

    private let settings: IosSettingsStore
    private var player: AVPlayer?
    private var timeObserver: Any?
    private var endObserver: Any?
    private var sleepTimer: Timer?

    private var originalQueue: [Track] = []
    private var activeQueue: [Track] = []
    private var currentIndex: Int = -1
    var isForeground: Bool = true
    var onPlaybackStateChanged: ((Bool) -> Void)? = nil

    init(settings: IosSettingsStore) {
        self.settings = settings
        self.shuffleEnabled = settings.shuffleEnabled
        self.repeatMode = settings.repeatMode
        applyAudioSessionOptions()
        configureRemoteCommands()
        observeAudioInterruptions()
        startSleepWatcher()
    }

    func applyAudioSessionOptions() {
        let session = AVAudioSession.sharedInstance()
        let opts: AVAudioSession.CategoryOptions = settings.ignoreAudioFocus ? [.mixWithOthers] : []
        do {
            try session.setCategory(.playback, mode: .default, options: opts)
            try session.setActive(true)
        } catch {
            print("AVAudioSession setup error: \(error)")
        }
    }

    private func observeAudioInterruptions() {
        NotificationCenter.default.addObserver(
            forName: AVAudioSession.interruptionNotification,
            object: AVAudioSession.sharedInstance(),
            queue: .main
        ) { [weak self] note in
            guard let self else { return }
            let typeVal = note.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt
            let type = typeVal.flatMap { AVAudioSession.InterruptionType(rawValue: $0) }
            Task { @MainActor in
                if type == .began && self.settings.ignoreAudioFocus && self.isPlaying {
                    self.applyAudioSessionOptions()
                    self.player?.play()
                }
            }
        }
    }

    private func configureRemoteCommands() {
        let center = MPRemoteCommandCenter.shared()
        center.playCommand.isEnabled = true
        center.playCommand.addTarget { [weak self] _ in
            Task { @MainActor in self?.play() }
            return .success
        }
        center.pauseCommand.isEnabled = true
        center.pauseCommand.addTarget { [weak self] _ in
            Task { @MainActor in self?.pause() }
            return .success
        }
        center.togglePlayPauseCommand.isEnabled = true
        center.togglePlayPauseCommand.addTarget { [weak self] _ in
            Task { @MainActor in self?.togglePlayPause() }
            return .success
        }
        center.nextTrackCommand.isEnabled = true
        center.nextTrackCommand.addTarget { [weak self] _ in
            Task { @MainActor in self?.skipToNext() }
            return .success
        }
        center.previousTrackCommand.isEnabled = true
        center.previousTrackCommand.addTarget { [weak self] _ in
            Task { @MainActor in self?.skipToPrevious() }
            return .success
        }
        center.changePlaybackPositionCommand.isEnabled = true
        center.changePlaybackPositionCommand.addTarget { [weak self] event in
            guard let posEvent = event as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
            Task { @MainActor in self?.seekTo(ms: Int64(posEvent.positionTime * 1000.0)) }
            return .success
        }
    }

    func playTracks(_ tracks: [Track], startIndex: Int = 0, playlistName: String? = nil) {
        guard !tracks.isEmpty else { return }
        let safeIndex = max(0, min(startIndex, tracks.count - 1))
        originalQueue = tracks
        activePlaylistName = playlistName

        if shuffleEnabled {
            let chosen = tracks[safeIndex]
            var rest = tracks.filter { $0.id != chosen.id }
            rest.shuffle()
            activeQueue = [chosen] + rest
            currentIndex = 0
        } else {
            activeQueue = tracks
            currentIndex = safeIndex
        }
        loadAndPlay(index: currentIndex)
    }

    func togglePlayPause() {
        if isPlaying { pause() } else { play() }
    }

    func play() {
        guard player != nil else { return }
        applyAudioSessionOptions()
        player?.play()
        isPlaying = true
        onPlaybackStateChanged?(true)
        updateNowPlayingInfo()
    }

    func pause() {
        player?.pause()
        isPlaying = false
        onPlaybackStateChanged?(false)
        updateNowPlayingInfo()
    }

    func skipToNext() {
        guard !activeQueue.isEmpty else { return }
        if currentIndex + 1 < activeQueue.count {
            currentIndex += 1
            loadAndPlay(index: currentIndex)
        } else if repeatMode == 2 {
            currentIndex = 0
            loadAndPlay(index: currentIndex)
        } else {
            pause()
        }
    }

    func skipToPrevious() {
        guard !activeQueue.isEmpty else { return }
        if currentPositionMs > 3000 {
            seekTo(ms: 0)
            return
        }
        if currentIndex > 0 {
            currentIndex -= 1
            loadAndPlay(index: currentIndex)
        } else if repeatMode == 2 {
            currentIndex = activeQueue.count - 1
            loadAndPlay(index: currentIndex)
        } else {
            seekTo(ms: 0)
        }
    }

    func toggleShuffle() {
        shuffleEnabled.toggle()
        settings.shuffleEnabled = shuffleEnabled
        guard let cur = currentTrack, !originalQueue.isEmpty else { return }
        if shuffleEnabled {
            var rest = originalQueue.filter { $0.id != cur.id }
            rest.shuffle()
            activeQueue = [cur] + rest
            currentIndex = 0
        } else {
            activeQueue = originalQueue
            currentIndex = activeQueue.firstIndex(where: { $0.id == cur.id }) ?? 0
        }
    }

    func cycleRepeatMode() {
        repeatMode = (repeatMode + 1) % 3
        settings.repeatMode = repeatMode
    }

    func seekTo(ms: Int64) {
        let clamped = max(0, min(ms, max(durationMs, 1)))
        let cmTime = CMTime(seconds: Double(clamped) / 1000.0, preferredTimescale: 1000)
        player?.seek(to: cmTime)
        currentPositionMs = clamped
        updateNowPlayingInfo()
    }

    func syncPositionNow() {
        guard let player = player else { return }
        let sec = CMTimeGetSeconds(player.currentTime())
        if sec.isFinite && sec >= 0 {
            currentPositionMs = Int64(sec * 1000.0)
        }
    }

    func snapshotForSync() -> SyncPlaybackSnapshot {
        SyncPlaybackSnapshot(
            isPlaying: isPlaying,
            trackTitle: currentTrack?.title,
            trackArtist: currentTrack?.artist,
            positionMs: currentPositionMs,
            durationMs: durationMs,
            shuffleEnabled: shuffleEnabled,
            repeatMode: Int32(repeatMode),
            activePlaylistName: activePlaylistName
        )
    }

    private func loadAndPlay(index: Int) {
        guard index >= 0 && index < activeQueue.count else { return }
        let track = activeQueue[index]
        cleanupObservers()

        let url = URL(fileURLWithPath: track.uri)
        let item = AVPlayerItem(url: url)
        let newPlayer = AVPlayer(playerItem: item)
        self.player = newPlayer
        self.currentTrack = track
        self.currentPositionMs = 0
        self.durationMs = track.durationMs

        endObserver = NotificationCenter.default.addObserver(
            forName: .AVPlayerItemDidPlayToEndTime,
            object: item,
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor in
                guard let self else { return }
                if self.repeatMode == 1 {
                    self.seekTo(ms: 0)
                    self.play()
                } else {
                    self.skipToNext()
                }
            }
        }

        let interval = CMTime(seconds: 0.4, preferredTimescale: 1000)
        timeObserver = newPlayer.addPeriodicTimeObserver(forInterval: interval, queue: .main) { [weak self] time in
            Task { @MainActor in
                guard let self, self.isForeground else { return }
                let sec = CMTimeGetSeconds(time)
                if sec.isFinite && sec >= 0 {
                    self.currentPositionMs = Int64(sec * 1000.0)
                }
                if let dur = self.player?.currentItem?.duration {
                    let dSec = CMTimeGetSeconds(dur)
                    if dSec.isFinite && dSec > 0 {
                        self.durationMs = Int64(dSec * 1000.0)
                    }
                }
            }
        }

        applyAudioSessionOptions()
        newPlayer.play()
        isPlaying = true
        onPlaybackStateChanged?(true)
        updateNowPlayingInfo()
    }

    private func cleanupObservers() {
        if let obs = timeObserver {
            player?.removeTimeObserver(obs)
            timeObserver = nil
        }
        if let endObs = endObserver {
            NotificationCenter.default.removeObserver(endObs)
            endObserver = nil
        }
    }

    private func updateNowPlayingInfo() {
        guard let track = currentTrack else {
            MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
            return
        }
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: track.title,
            MPMediaItemPropertyArtist: track.artist ?? "Unknown Artist",
            MPMediaItemPropertyPlaybackDuration: Double(durationMs) / 1000.0,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: Double(currentPositionMs) / 1000.0,
            MPNowPlayingInfoPropertyPlaybackRate: isPlaying ? 1.0 : 0.0
        ]
        if let artPath = track.artworkPath, let image = UIImage(contentsOfFile: artPath) {
            info[MPMediaItemPropertyArtwork] = MPMediaItemArtwork(boundsSize: image.size) { _ in image }
        }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
    }

    private func startSleepWatcher() {
        sleepTimer = Timer.scheduledTimer(withTimeInterval: 5.0, repeats: true) { [weak self] _ in
            Task { @MainActor in
                guard let self, self.settings.sleepModeEnabled, self.settings.sleepModeEndTimestamp > 0 else { return }
                let nowMs = Int64(Date().timeIntervalSince1970 * 1000.0)
                if nowMs >= self.settings.sleepModeEndTimestamp {
                    self.pause()
                    self.settings.clearSleepTimer()
                }
            }
        }
    }
}
