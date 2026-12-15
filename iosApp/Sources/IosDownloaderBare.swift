import Foundation
import QuasarIosUI

struct IosDownloadTask: Identifiable {
    let id: String
    let title: String
    var progress: Double
    var status: String
    var isFailed: Bool = false
    var fromPlaylistImport: Bool = false
}

struct IosQueueTrackRecord {
    var title: String
    var status: String
    var detail: String = ""
}

struct IosQueuedPlaylistRecord {
    let id: String
    let playlistName: String
    let trackCount: Int
    let previewTitles: [String]
}

struct IosCompletedReportRecord {
    let id: String
    let playlistName: String
    let summaryMessage: String
    let failedCount: Int
}

struct IosImportState {
    var isImporting: Bool = false
    var playlistName: String = ""
    var completedCount: Int = 0
    var totalCount: Int = 0
    var currentTitle: String = ""
    var summaryMessage: String? = nil
    var failedItems: [(title: String, item: SharedTrackItem, reason: String)] = []
    var activeQueueTracks: [IosQueueTrackRecord] = []
    var queuedPlaylists: [IosQueuedPlaylistRecord] = []
    var completedReports: [IosCompletedReportRecord] = []
}

/// Bare iOS edition stub: pure offline local music player with zero ytdlp-apple or Python runtime.
@MainActor
final class IosDownloader: ObservableObject {
    let isDownloaderEnabled: Bool = false
    @Published var activeDownloads: [IosDownloadTask] = []
    @Published var importState = IosImportState()
    @Published var ytdlpVersion: String = "Not installed (Bare edition)"

    private let library: IosLibraryStore

    init(
        library: IosLibraryStore,
        isMusicPlaying: @escaping () -> Bool = { false },
        restoreAudioSession: @escaping () -> Void = {}
    ) {
        self.library = library
    }

    func handleMusicPlaybackChanged(isPlaying: Bool) {}

    func updateYtdlp() async -> String {
        return "Downloader is not included in the Bare edition."
    }

    func refreshVersion() async {}

    func search(query: String, source: SourceType) async throws -> [SearchResult] {
        return []
    }

    func download(result: SearchResult, fromPlaylistImport: Bool = false) async -> Track? {
        return nil
    }

    func cancelDownload(id: String) {}

    func enqueueSharedPlaylists(_ list: [SharedPlaylist]) {
        Task { @MainActor [weak self] in
            guard let self else { return }
            for shared in list {
                await self.importSharedPlaylist(shared)
            }
        }
    }

    func removeQueuedPlaylist(id: String) {}

    func cancelImportQueue() {}

    func dismissImportSummary() {
        importState.completedReports = []
        importState.summaryMessage = nil
    }

    func importSharedPlaylist(_ shared: SharedPlaylist) async {
        let plan = PlaylistShareCodec.shared.buildImportPlan(
            shared: shared,
            libraryTracks: library.tracks,
            readPurl: { _ in nil }
        )
        let slots = plan.slots as [ImportTrackSlot]
        let matchedIds = slots.compactMap { ($0 as? ImportTrackSlot.Matched)?.existingTrack.id }
        if !matchedIds.isEmpty {
            library.createPlaylist(
                name: shared.name,
                trackIds: matchedIds,
                author: shared.author,
                note: shared.note
            )
        }
        let skipped = max(0, slots.count - matchedIds.count)
        let msg = skipped > 0
            ? "Imported '\(shared.name)': \(matchedIds.count) local tracks (\(skipped) missing — requires Full IPA with yt-dlp)"
            : "Imported '\(shared.name)': \(matchedIds.count) local tracks"
        importState.isImporting = false
        importState.playlistName = shared.name
        importState.completedCount = matchedIds.count
        importState.totalCount = slots.count
        importState.currentTitle = ""
        importState.summaryMessage = msg
        importState.completedReports.append(
            IosCompletedReportRecord(
                id: UUID().uuidString,
                playlistName: shared.name,
                summaryMessage: msg,
                failedCount: skipped
            )
        )
    }

    func importSingleSharedTrack(_ shared: SharedTrack) async -> Track? {
        let slot = PlaylistShareCodec.shared.matchSingleTrack(
            shared: shared,
            libraryTracks: library.tracks,
            readPurl: { _ in nil }
        )
        return (slot as? ImportTrackSlot.Matched)?.existingTrack
    }

    func fetchExternalPlaylist(url rawUrl: String) async -> (SharedPlaylist?, String?) {
        return (nil, "Missing yt-dlp (Bare edition): playlist links require the Full IPA from Settings → Online Downloader.")
    }
}
