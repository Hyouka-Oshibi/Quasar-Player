import SwiftUI
import UIKit
import UniformTypeIdentifiers
import Combine
import QuasarIosUI

@main
struct QuasarPlayerApp: App {
    @StateObject private var bridge = IosComposeBridge()
    @Environment(\.scenePhase) private var scenePhase

    var body: some Scene {
        WindowGroup {
            ZStack {
                rootBackdropColor
                    .ignoresSafeArea(.all)
                QuasarComposeContainer(bridge: bridge)
                    .ignoresSafeArea(.all)
            }
            .preferredColorScheme(bridge.settings.preferredColorScheme)
            .onChange(of: scenePhase) { newPhase in
                bridge.setForeground(newPhase == .active)
            }
        }
    }

    private var rootBackdropColor: Color {
        switch bridge.settings.theme {
        case .dark:
            return Color(red: 11.0 / 255.0, green: 10.0 / 255.0, blue: 20.0 / 255.0)
        case .light:
            return Color(red: 251.0 / 255.0, green: 248.0 / 255.0, blue: 255.0 / 255.0)
        default:
            return Color(uiColor: .systemBackground)
        }
    }
}

private struct QuasarComposeContainer: UIViewControllerRepresentable {
    let bridge: IosComposeBridge

    func makeUIViewController(context: Context) -> UIViewController {
        QuasarIosEntryKt.MainViewController(
            stateHolder: bridge.stateHolder,
            actions: bridge
        )
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}

@MainActor
final class IosComposeBridge: NSObject, ObservableObject, IosPlatformActions {
    let settings: IosSettingsStore
    let library: IosLibraryStore
    let player: IosAudioPlayer
    let downloader: IosDownloader
    let sync: IosSyncController
    let stateHolder = IosUiStateHolder()

    private var cancellables = Set<AnyCancellable>()
    private var isForeground: Bool = true
    private var activeFolderPickerDelegate: FolderPickerDelegate? = nil

    override init() {
        let s = IosSettingsStore()
        let l = IosLibraryStore(settings: s)
        let p = IosAudioPlayer(settings: s)
        let d = IosDownloader(
            library: l,
            isMusicPlaying: { [weak p] in p?.isPlaying ?? false },
            restoreAudioSession: { [weak p] in p?.applyAudioSessionOptions() }
        )
        p.onPlaybackStateChanged = { [weak d] playing in
            d?.handleMusicPlaybackChanged(isPlaying: playing)
        }
        let sy = IosSyncController(settings: s, player: p, library: l)
        self.settings = s
        self.library = l
        self.player = p
        self.downloader = d
        self.sync = sy
        super.init()

        let push: () -> Void = { [weak self] in
            Task { @MainActor in self?.pushSnapshot() }
        }
        s.objectWillChange.sink { _ in push() }.store(in: &cancellables)
        l.objectWillChange.sink { _ in push() }.store(in: &cancellables)
        p.objectWillChange.sink { _ in push() }.store(in: &cancellables)
        d.objectWillChange.sink { _ in push() }.store(in: &cancellables)
        sy.objectWillChange.sink { _ in push() }.store(in: &cancellables)

        pushSnapshot()
        Task {
            await l.rescan()
            self.pushSnapshot()
        }
    }

    func setForeground(_ active: Bool) {
        isForeground = active
        player.isForeground = active
        if active {
            player.syncPositionNow()
        }
        pushSnapshot()
    }

    private func pushSnapshot() {
        let downloads = downloader.activeDownloads.map { item in
            IosDownloadItem(
                id: item.id,
                title: item.title,
                progress: Float(item.progress),
                status: item.status,
                isFailed: item.isFailed,
                fromPlaylistImport: item.fromPlaylistImport
            )
        }
        let imp = downloader.importState
        let importBanner = IosImportBannerState(
            isImporting: imp.isImporting,
            playlistName: imp.playlistName,
            completedCount: Int32(imp.completedCount),
            totalCount: Int32(imp.totalCount),
            currentTitle: imp.currentTitle,
            summaryMessage: imp.summaryMessage,
            activeQueueTracks: imp.activeQueueTracks.map {
                IosQueueTrackItem(title: $0.title, status: $0.status, detail: $0.detail)
            },
            queuedPlaylists: imp.queuedPlaylists.map {
                IosQueuedPlaylistItem(
                    id: $0.id,
                    playlistName: $0.playlistName,
                    trackCount: Int32($0.trackCount),
                    previewTitles: $0.previewTitles
                )
            },
            completedReports: imp.completedReports.map {
                IosCompletedImportSummary(
                    id: $0.id,
                    playlistName: $0.playlistName,
                    summaryMessage: $0.summaryMessage,
                    failedCount: Int32($0.failedCount)
                )
            }
        )
        let snap = IosUiSnapshot(
            isForeground: isForeground,
            downloaderEnabled: downloader.isDownloaderEnabled,
            theme: settings.theme,
            artworkAspectMode: settings.artworkAspectMode,
            ignoreAudioFocus: settings.ignoreAudioFocus,
            musicFolderDisplay: settings.musicFolderDisplay,
            sleepModeEnabled: settings.sleepModeEnabled,
            sleepModeEndTimestamp: settings.sleepModeEndTimestamp,
            tracks: library.tracks,
            playlists: library.playlists,
            isScanning: library.isScanning,
            currentTrack: player.currentTrack,
            previousTrack: nil,
            nextTrack: nil,
            isPlaying: player.isPlaying,
            currentPositionMs: player.currentPositionMs,
            durationMs: player.durationMs,
            shuffleEnabled: player.shuffleEnabled,
            repeatMode: Int32(player.repeatMode),
            activePlaylistName: player.activePlaylistName,
            activeDownloads: downloads,
            importBanner: importBanner,
            ytdlpVersion: downloader.ytdlpVersion,
            syncIdentity: sync.identity,
            syncPeers: sync.peers,
            syncInvites: sync.incomingInvites,
            syncLocalIp: sync.localIp,
            syncStatusMessage: sync.statusMessage
        )
        stateHolder.update(snapshot: snap)
    }

    // MARK: - IosPlatformActions

    nonisolated func playTracks(tracks: [Track], startIndex: Int32, playlistName: String?) {
        Task { @MainActor in
            player.playTracks(tracks, startIndex: Int(startIndex), playlistName: playlistName)
        }
    }

    nonisolated func togglePlayPause() {
        Task { @MainActor in player.togglePlayPause() }
    }

    nonisolated func skipToNext() {
        Task { @MainActor in player.skipToNext() }
    }

    nonisolated func skipToPrevious() {
        Task { @MainActor in player.skipToPrevious() }
    }

    nonisolated func toggleShuffle() {
        Task { @MainActor in player.toggleShuffle() }
    }

    nonisolated func cycleRepeatMode() {
        Task { @MainActor in player.cycleRepeatMode() }
    }

    nonisolated func seekTo(ms: Int64) {
        Task { @MainActor in player.seekTo(ms: ms) }
    }

    nonisolated func rescanLibrary() {
        Task { @MainActor in await library.rescan() }
    }

    nonisolated func createPlaylist(name: String, trackIds: [String]) {
        Task { @MainActor in library.createPlaylist(name: name, trackIds: trackIds) }
    }

    nonisolated func addTrackToPlaylist(track: Track, playlistName: String) {
        Task { @MainActor in
            if let pl = library.playlists.first(where: { $0.name == playlistName }) {
                library.addTracks([track], toPlaylist: pl)
            }
        }
    }

    nonisolated func deleteTrack(track: Track) {
        Task { @MainActor in library.deleteTrack(track) }
    }

    nonisolated func deletePlaylist(playlistName: String) {
        Task { @MainActor in
            if let pl = library.playlists.first(where: { $0.name == playlistName }) {
                library.deletePlaylist(pl)
            }
        }
    }

    nonisolated func updatePlaylistTrackOrder(playlistName: String, trackIds: [String]) {
        Task { @MainActor in
            if let pl = library.playlists.first(where: { $0.name == playlistName }) {
                library.updatePlaylistTrackOrder(pl, newTrackIds: trackIds)
            }
        }
    }

    nonisolated func searchOnline(query: String, source: SourceType, onResult: @escaping ([SearchResult], String?) -> Void) {
        Task { @MainActor in
            do {
                let found = try await downloader.search(query: query, source: source)
                onResult(found, nil)
            } catch {
                onResult([], error.localizedDescription)
            }
        }
    }

    nonisolated func downloadResult(result: SearchResult) {
        Task { @MainActor in _ = await downloader.download(result: result) }
    }

    nonisolated func cancelDownload(taskId: String) {
        Task { @MainActor in downloader.cancelDownload(id: taskId) }
    }

    nonisolated func importSharedPlaylist(shared: SharedPlaylist) {
        Task { @MainActor in await downloader.importSharedPlaylist(shared) }
    }

    nonisolated func importSingleSharedTrack(shared: SharedTrack) {
        Task { @MainActor in
            if let t = await downloader.importSingleSharedTrack(shared) {
                player.playTracks([t], startIndex: 0)
            }
        }
    }

    nonisolated func importExternalPlaylistUrl(url: String, onDone: @escaping (SharedPlaylist?, String?) -> Void) {
        Task { @MainActor in
            let (shared, err) = await downloader.fetchExternalPlaylist(url: url)
            onDone(shared, err)
        }
    }

    nonisolated func pickCsvPlaylist(onDone: @escaping (SharedPlaylist?, String?) -> Void) {
        Task { @MainActor in
            guard let scene = UIApplication.shared.connectedScenes.first as? UIWindowScene,
                  let root = scene.windows.first(where: { $0.isKeyWindow })?.rootViewController else {
                onDone(nil, "Unable to present file picker")
                return
            }
            let picker = UIDocumentPickerViewController(
                forOpeningContentTypes: [.commaSeparatedText, .plainText],
                asCopy: true
            )
            picker.allowsMultipleSelection = true
            let delegate = FolderPickerDelegate { [weak self] urls in
                self?.activeFolderPickerDelegate = nil
                guard !urls.isEmpty else {
                    onDone(nil, nil)
                    return
                }
                var parsedList: [SharedPlaylist] = []
                var failedNames: [String] = []
                for url in urls {
                    do {
                        let content = try String(contentsOf: url, encoding: .utf8)
                        if let parsed = ExternalPlaylistParser.shared.parseCsvPlaylist(
                            csvContent: content,
                            fallbackName: url.lastPathComponent
                        ) {
                            parsedList.append(parsed)
                        } else {
                            failedNames.append(url.lastPathComponent)
                        }
                    } catch {
                        failedNames.append(url.lastPathComponent)
                    }
                }
                if parsedList.isEmpty {
                    onDone(nil, "Could not find track columns in \(failedNames.joined(separator: ", "))")
                } else if parsedList.count == 1 {
                    onDone(parsedList[0], nil)
                } else {
                    self?.downloader.enqueueSharedPlaylists(parsedList)
                    onDone(nil, nil)
                }
            }
            self.activeFolderPickerDelegate = delegate
            picker.delegate = delegate
            var top = root
            while let presented = top.presentedViewController { top = presented }
            top.present(picker, animated: true)
        }
    }

    nonisolated func removeQueuedPlaylist(queueId: String) {
        Task { @MainActor in downloader.removeQueuedPlaylist(id: queueId) }
    }

    nonisolated func cancelImportQueue() {
        Task { @MainActor in downloader.cancelImportQueue() }
    }

    nonisolated func dismissImportSummary() {
        Task { @MainActor in downloader.dismissImportSummary() }
    }

    nonisolated func setTheme(theme: AppTheme) {
        Task { @MainActor in
            settings.theme = theme
            objectWillChange.send()
        }
    }

    nonisolated func setArtworkAspectMode(mode: ArtworkAspectMode) {
        Task { @MainActor in settings.artworkAspectMode = mode }
    }

    nonisolated func setIgnoreAudioFocus(enabled: Bool) {
        Task { @MainActor in
            settings.ignoreAudioFocus = enabled
            player.applyAudioSessionOptions()
        }
    }

    nonisolated func pickMusicFolder() {
        Task { @MainActor in
            guard let scene = UIApplication.shared.connectedScenes.first as? UIWindowScene,
                  let root = scene.windows.first(where: { $0.isKeyWindow })?.rootViewController else { return }
            let picker = UIDocumentPickerViewController(forOpeningContentTypes: [.folder], asCopy: false)
            picker.allowsMultipleSelection = false
            let delegate = FolderPickerDelegate { [weak self] urls in
                guard let self else { return }
                self.activeFolderPickerDelegate = nil
                if let url = urls.first {
                    self.settings.setCustomMusicFolder(url: url)
                    Task {
                        await self.library.rescan()
                        self.pushSnapshot()
                    }
                }
            }
            self.activeFolderPickerDelegate = delegate
            picker.delegate = delegate
            var top = root
            while let presented = top.presentedViewController { top = presented }
            top.present(picker, animated: true)
        }
    }

    nonisolated func setSleepTimerMinutes(minutes: Int32) {
        Task { @MainActor in
            settings.setSleepTimer(minutes: Int(minutes))
            sync.notifyLocalSleepModeChanged(
                enabled: settings.sleepModeEnabled,
                endTimestampMs: settings.sleepModeEndTimestamp
            )
        }
    }

    nonisolated func clearSleepTimer() {
        Task { @MainActor in
            settings.clearSleepTimer()
            sync.notifyLocalSleepModeChanged(enabled: false, endTimestampMs: 0)
        }
    }

    nonisolated func syncScanNow() {
        Task { @MainActor in sync.scanNow() }
    }

    nonisolated func syncUpdateDeviceName(name: String) {
        Task { @MainActor in sync.updateDeviceName(name) }
    }

    nonisolated func syncCreateGroup(name: String) {
        Task { @MainActor in sync.createGroup(name) }
    }

    nonisolated func syncLeaveGroup() {
        Task { @MainActor in sync.leaveGroup() }
    }

    nonisolated func syncInvitePeer(peer: SyncPeer) {
        Task { @MainActor in sync.invitePeer(peer) }
    }

    nonisolated func syncAcceptInvite(invite: SyncGroupInvite) {
        Task { @MainActor in sync.acceptInvite(invite) }
    }

    nonisolated func syncDeclineInvite(invite: SyncGroupInvite) {
        Task { @MainActor in sync.declineInvite(invite) }
    }

    nonisolated func syncAddManualPeer(address: String) {
        Task { @MainActor in sync.addManualPeer(address) }
    }

    nonisolated func syncSendCommand(peer: SyncPeer, action: SyncCommandAction) {
        Task { @MainActor in sync.sendCommand(to: peer, action: action) }
    }

    nonisolated func syncFetchPeerLibrary(peer: SyncPeer, onResult: @escaping (SyncRemoteLibrary?, String?) -> Void) {
        Task { @MainActor in
            sync.fetchPeerLibrary(peer) { lib, err in
                onResult(lib, err)
            }
        }
    }

    nonisolated func shareText(text: String) {
        Task { @MainActor in
            guard let scene = UIApplication.shared.connectedScenes.first as? UIWindowScene,
                  let root = scene.windows.first(where: { $0.isKeyWindow })?.rootViewController else { return }
            let vc = UIActivityViewController(activityItems: [text], applicationActivities: nil)
            if let pop = vc.popoverPresentationController {
                pop.sourceView = root.view
                pop.sourceRect = CGRect(x: root.view.bounds.midX, y: root.view.bounds.midY, width: 0, height: 0)
            }
            var top = root
            while let presented = top.presentedViewController { top = presented }
            top.present(vc, animated: true)
        }
    }

    nonisolated func doCopyToClipboard(text: String) {
        Task { @MainActor in
            UIPasteboard.general.string = text
        }
    }

    nonisolated func updateYtdlp(onDone: @escaping (String) -> Void) {
        Task { @MainActor in
            let msg = await downloader.updateYtdlp()
            onDone(msg)
        }
    }

    nonisolated func checkAppUpdate(onResult: @escaping (IosAppReleaseInfo?, String) -> Void) {
        Task { @MainActor in
            let (release, status) = await IosUpdateChecker.checkLatestRelease()
            onResult(release, status)
        }
    }

    nonisolated func openExternalUrl(url: String) {
        Task { @MainActor in
            if let parsed = URL(string: url) {
                await UIApplication.shared.open(parsed)
            }
        }
    }
}

private final class FolderPickerDelegate: NSObject, UIDocumentPickerDelegate {
    private let onComplete: ([URL]) -> Void

    init(onComplete: @escaping ([URL]) -> Void) {
        self.onComplete = onComplete
    }

    func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) {
        onComplete(urls)
    }

    func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) {
        onComplete([])
    }
}
