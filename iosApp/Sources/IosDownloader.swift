import Foundation
import AVFoundation
import UIKit
import QuasarIosUI
import YTDLP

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

@MainActor
final class IosDownloader: ObservableObject {
    let isDownloaderEnabled: Bool = true
    @Published var activeDownloads: [IosDownloadTask] = []
    @Published var importState = IosImportState()
    @Published var ytdlpVersion: String = "Loading..."

    private let library: IosLibraryStore
    private let isMusicPlaying: () -> Bool
    private let restoreAudioSession: () -> Void
    private var backgroundJobCount: Int = 0
    private var backgroundTaskId: UIBackgroundTaskIdentifier = .invalid
    private var silentKeepAlivePlayer: AVAudioPlayer? = nil
    private var cancelledTaskIds: Set<String> = []
    private var pendingPlaylistQueue: [(id: String, shared: SharedPlaylist)] = []
    private var importWorkerTask: Task<Void, Never>? = nil
    private var downloadedTrackCache: [String: Track] = [:]

    init(
        library: IosLibraryStore,
        isMusicPlaying: @escaping () -> Bool = { false },
        restoreAudioSession: @escaping () -> Void = {}
    ) {
        self.library = library
        self.isMusicPlaying = isMusicPlaying
        self.restoreAudioSession = restoreAudioSession
        Self.configureCustomPackagesIfInstalled()
        Task { await refreshVersion() }
    }

    func handleMusicPlaybackChanged(isPlaying: Bool) {
        guard backgroundJobCount > 0 else { return }
        if isPlaying {
            // Music playback already keeps the app alive in the background with Lock Screen controls.
            stopSilentKeepAlive(restoreSession: false)
        } else {
            // User paused music while downloads are still running; resume silent keep-alive.
            startSilentKeepAliveIfNeeded()
        }
    }

    private func beginBackgroundWork() {
        backgroundJobCount += 1
        if backgroundTaskId == .invalid {
            backgroundTaskId = UIApplication.shared.beginBackgroundTask(withName: "QuasarDownload") { [weak self] in
                Task { @MainActor in
                    guard let self else { return }
                    if self.backgroundTaskId != .invalid {
                        UIApplication.shared.endBackgroundTask(self.backgroundTaskId)
                        self.backgroundTaskId = .invalid
                    }
                }
            }
        }
        startSilentKeepAliveIfNeeded()
    }

    private func endBackgroundWork() {
        backgroundJobCount = max(0, backgroundJobCount - 1)
        if backgroundJobCount == 0 {
            stopSilentKeepAlive(restoreSession: true)
            if backgroundTaskId != .invalid {
                UIApplication.shared.endBackgroundTask(backgroundTaskId)
                backgroundTaskId = .invalid
            }
        }
    }

    private func startSilentKeepAliveIfNeeded() {
        guard backgroundJobCount > 0, !isMusicPlaying() else { return }
        if silentKeepAlivePlayer?.isPlaying == true { return }
        do {
            let session = AVAudioSession.sharedInstance()
            // Mix with other apps so background downloads never pause podcasts/videos/other music.
            try session.setCategory(.playback, mode: .default, options: [.mixWithOthers])
            try session.setActive(true)
            let player = try AVAudioPlayer(data: Self.silentWavData)
            player.numberOfLoops = -1
            player.volume = 0.0
            player.prepareToPlay()
            player.play()
            silentKeepAlivePlayer = player
        } catch {
            print("Silent background keep-alive error: \(error)")
        }
    }

    private func stopSilentKeepAlive(restoreSession: Bool) {
        silentKeepAlivePlayer?.stop()
        silentKeepAlivePlayer = nil
        if restoreSession {
            restoreAudioSession()
        }
    }

    /// 1-second 8 kHz 16-bit mono silent PCM WAV generated in memory for background audio keep-alive.
    private static let silentWavData: Data = {
        let sampleRate: UInt32 = 8000
        let channels: UInt16 = 1
        let bitsPerSample: UInt16 = 16
        let dataSize: UInt32 = sampleRate * UInt32(channels) * UInt32(bitsPerSample / 8)
        let chunkSize: UInt32 = 36 + dataSize
        let subchunk1Size: UInt32 = 16
        let audioFormat: UInt16 = 1
        let byteRate: UInt32 = sampleRate * UInt32(channels) * UInt32(bitsPerSample / 8)
        let blockAlign: UInt16 = channels * (bitsPerSample / 8)

        var data = Data(capacity: 44 + Int(dataSize))
        data.append("RIFF".data(using: .ascii)!)
        withUnsafeBytes(of: chunkSize.littleEndian) { data.append(contentsOf: $0) }
        data.append("WAVE".data(using: .ascii)!)
        data.append("fmt ".data(using: .ascii)!)
        withUnsafeBytes(of: subchunk1Size.littleEndian) { data.append(contentsOf: $0) }
        withUnsafeBytes(of: audioFormat.littleEndian) { data.append(contentsOf: $0) }
        withUnsafeBytes(of: channels.littleEndian) { data.append(contentsOf: $0) }
        withUnsafeBytes(of: sampleRate.littleEndian) { data.append(contentsOf: $0) }
        withUnsafeBytes(of: byteRate.littleEndian) { data.append(contentsOf: $0) }
        withUnsafeBytes(of: blockAlign.littleEndian) { data.append(contentsOf: $0) }
        withUnsafeBytes(of: bitsPerSample.littleEndian) { data.append(contentsOf: $0) }
        data.append("data".data(using: .ascii)!)
        withUnsafeBytes(of: dataSize.littleEndian) { data.append(contentsOf: $0) }
        data.append(Data(count: Int(dataSize)))
        return data
    }()

    private static var writablePackagesDir: URL {
        let fm = FileManager.default
        let appSupport = fm.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        return appSupport
            .appendingPathComponent("QuasarPlayer", isDirectory: true)
            .appendingPathComponent("ytdlp-packages", isDirectory: true)
    }

    /// Points ytdlp-apple at our writable pure-Python overlay if an updated yt-dlp wheel was installed.
    static func configureCustomPackagesIfInstalled() {
        let dir = writablePackagesDir
        let fm = FileManager.default
        let hasShim = fm.fileExists(atPath: dir.appendingPathComponent("ytdlp_apple/__init__.py").path)
        let hasYtdlp = fm.fileExists(atPath: dir.appendingPathComponent("yt_dlp/__init__.py").path)
        if hasShim && hasYtdlp {
            setenv("YTDLP_APPLE_PACKAGES", dir.path, 1)
        }
    }

    private static func findBundledPackagesDir() -> URL? {
        let fm = FileManager.default
        let bundleName = "ytdlp-apple_YTDLP.bundle"
        let roots: [URL?] = [Bundle.main.resourceURL, Bundle.main.bundleURL, Bundle.main.executableURL?.deletingLastPathComponent()]
        for root in roots.compactMap({ $0 }) {
            let b = root.appendingPathComponent(bundleName)
            for sub in ["python-packages", "Contents/Resources/python-packages"] {
                let candidate = b.appendingPathComponent(sub)
                if fm.fileExists(atPath: candidate.appendingPathComponent("ytdlp_apple/__init__.py").path) {
                    return candidate
                }
            }
        }
        return nil
    }

    /// Downloads the latest pure-Python yt-dlp wheel from PyPI and installs it into our writable
    /// `YTDLP_APPLE_PACKAGES` overlay so the next app launch runs the updated extractors.
    func updateYtdlp() async -> String {
        let currentInstalled = ytdlpVersion
        let destDir = Self.writablePackagesDir
        let bundledDir = Self.findBundledPackagesDir()

        return await Task.detached(priority: .userInitiated) {
            do {
                let metaUrl = URL(string: "https://pypi.org/pypi/yt-dlp/json")!
                var metaReq = URLRequest(url: metaUrl)
                metaReq.timeoutInterval = 20
                metaReq.setValue("QuasarPlayer-iOS", forHTTPHeaderField: "User-Agent")
                let (metaData, metaResp) = try await URLSession.shared.data(for: metaReq)
                let code = (metaResp as? HTTPURLResponse)?.statusCode ?? 0
                guard (200...299).contains(code),
                      let root = try JSONSerialization.jsonObject(with: metaData) as? [String: Any],
                      let info = root["info"] as? [String: Any],
                      let latestVersion = info["version"] as? String,
                      let urls = root["urls"] as? [[String: Any]] else {
                    return "Failed to fetch yt-dlp release info (HTTP \(code))"
                }

                let installedShort = currentInstalled.components(separatedBy: " ").first ?? currentInstalled
                if !installedShort.isEmpty &&
                    installedShort != "Loading..." &&
                    !IosUpdateChecker.isRemoteNewer(local: installedShort, remote: latestVersion) {
                    return "Already up to date (\(installedShort))"
                }

                guard let wheelUrlStr = urls.first(where: { ($0["packagetype"] as? String) == "bdist_wheel" })?["url"] as? String,
                      let wheelUrl = URL(string: wheelUrlStr) else {
                    return "Could not find pure-Python yt-dlp wheel"
                }

                var wheelReq = URLRequest(url: wheelUrl)
                wheelReq.timeoutInterval = 60
                wheelReq.setValue("QuasarPlayer-iOS", forHTTPHeaderField: "User-Agent")
                let (wheelData, wheelResp) = try await URLSession.shared.data(for: wheelReq)
                let wCode = (wheelResp as? HTTPURLResponse)?.statusCode ?? 0
                guard (200...299).contains(wCode), !wheelData.isEmpty else {
                    return "Wheel download failed (HTTP \(wCode))"
                }

                let fm = FileManager.default
                let stagingDir = destDir.deletingLastPathComponent().appendingPathComponent("ytdlp-packages-staging", isDirectory: true)
                if fm.fileExists(atPath: stagingDir.path) {
                    try fm.removeItem(at: stagingDir)
                }
                if let src = bundledDir {
                    try fm.createDirectory(at: stagingDir.deletingLastPathComponent(), withIntermediateDirectories: true)
                    try fm.copyItem(at: src, to: stagingDir)
                } else if fm.fileExists(atPath: destDir.path) {
                    try fm.copyItem(at: destDir, to: stagingDir)
                } else {
                    return "Bundled yt-dlp runtime not found"
                }

                // Replace yt_dlp/ inside staging with freshly extracted wheel
                let stagedYtdlp = stagingDir.appendingPathComponent("yt_dlp", isDirectory: true)
                if fm.fileExists(atPath: stagedYtdlp.path) {
                    try fm.removeItem(at: stagedYtdlp)
                }
                let count = try MinimalWheelExtractor.extractPrefix("yt_dlp/", from: wheelData, to: stagingDir)
                guard count > 10 else {
                    try? fm.removeItem(at: stagingDir)
                    return "Downloaded wheel appeared incomplete"
                }

                if fm.fileExists(atPath: destDir.path) {
                    try fm.removeItem(at: destDir)
                }
                try fm.moveItem(at: stagingDir, to: destDir)
                setenv("YTDLP_APPLE_PACKAGES", destDir.path, 1)
                return "Updated yt-dlp to \(latestVersion) — restart app to apply"
            } catch {
                return "Update failed: \(error.localizedDescription)"
            }
        }.value
    }

    func refreshVersion() async {
        let ver: String = await Task.detached(priority: .utility) {
            do {
                let info = try YTDLP.shared.versions()
                let y = info["yt_dlp"] ?? "unknown"
                let p = info["python"] ?? ""
                return p.isEmpty ? y : "\(y) (Python \(p))"
            } catch {
                return "Unavailable: \(error.localizedDescription)"
            }
        }.value
        self.ytdlpVersion = ver
    }

    func search(query: String, source: SourceType) async throws -> [SearchResult] {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return [] }

        let target: String
        if trimmed.hasPrefix("http://") || trimmed.hasPrefix("https://") {
            target = trimmed
        } else {
            target = "ytsearch15:\(trimmed)"
        }

        return try await Task.detached(priority: .userInitiated) {
            let out = try YTDLP.shared.run([
                "--flat-playlist",
                "--no-warnings",
                "-J",
                target
            ])
            guard out.code == 0 else {
                throw NSError(domain: "YTDLP", code: Int(out.code), userInfo: [
                    NSLocalizedDescriptionKey: out.errorMessage ?? "Search failed"
                ])
            }
            guard let data = out.stdout.data(using: .utf8),
                  let root = try JSONSerialization.jsonObject(with: data) as? [String: Any] else {
                return []
            }

            let rawEntries: [[String: Any]]
            if let entries = root["entries"] as? [[String: Any]] {
                rawEntries = entries
            } else {
                rawEntries = [root]
            }

            return rawEntries.compactMap { entry -> SearchResult? in
                guard let id = entry["id"] as? String, !id.isEmpty else { return nil }
                let rawTitle = (entry["title"] as? String) ?? "Untitled"
                let rawUploader = (entry["artist"] as? String)
                    ?? (entry["creator"] as? String)
                    ?? (entry["uploader"] as? String)
                    ?? (entry["channel"] as? String)
                let durSec = (entry["duration"] as? Double) ?? Double((entry["duration"] as? Int) ?? 0)
                let thumb = (entry["thumbnail"] as? String)
                    ?? ((entry["thumbnails"] as? [[String: Any]])?.last?["url"] as? String)
                    ?? (source == .youtube ? "https://i.ytimg.com/vi/\(id)/hqdefault.jpg" : nil)
                let webpage = (entry["webpage_url"] as? String)
                    ?? (entry["url"] as? String)
                    ?? (source == .youtube ? "https://www.youtube.com/watch?v=\(id)" : "")
                guard !webpage.isEmpty else { return nil }

                return SearchResult(
                    id: id,
                    title: MetadataCleaner.shared.cleanTitle(rawTitle: rawTitle),
                    uploader: MetadataCleaner.shared.cleanChannelName(rawChannel: rawUploader),
                    durationMs: Int64(max(0, durSec) * 1000.0),
                    thumbnailUrl: thumb,
                    source: source,
                    webpageUrl: webpage
                )
            }
        }.value
    }

    func download(result: SearchResult, fromPlaylistImport: Bool = false) async -> Track? {
        // Duplicate check before downloading: reuse local track if same source ID already exists
        let cleanId = result.id.trimmingCharacters(in: .whitespacesAndNewlines)
        if !cleanId.isEmpty {
            if let existing = library.tracks.first(where: { track in
                (track.sourceId?.caseInsensitiveCompare(cleanId) == .orderedSame) ||
                track.uri.localizedCaseInsensitiveContains("[\(cleanId)]")
            }) {
                return existing
            }
        }

        beginBackgroundWork()
        defer { endBackgroundWork() }

        let taskId = UUID().uuidString
        let task = IosDownloadTask(
            id: taskId,
            title: result.title,
            progress: -1.0,
            status: "Resolving...",
            isFailed: false,
            fromPlaylistImport: fromPlaylistImport
        )
        activeDownloads.append(task)
        defer { cancelledTaskIds.remove(taskId) }

        let musicDir = library.musicDirectory
        let safeTitle = result.title
            .components(separatedBy: CharacterSet(charactersIn: "/\\:*?\"<>|"))
            .joined(separator: "_")
            .prefix(80)
        let baseName = "\(safeTitle) [\(result.id)]"
        let template = musicDir.appendingPathComponent("\(baseName).%(ext)s").path

        let uploaderTrimmed = result.uploader?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let needsMetaFetch = uploaderTrimmed.isEmpty || uploaderTrimmed.caseInsensitiveCompare("Unknown Artist") == .orderedSame

        func runSingleAttempt() async -> Result<(URL, String?, String?), Error> {
            await Task.detached(priority: .userInitiated) {
                do {
                    let progressRegex = try? NSRegularExpression(pattern: #"\[download\]\s+(\d+(?:\.\d+)?)%"#)
                    var args: [String] = [
                        "--newline",
                        "--progress",
                        "--no-playlist",
                        "--no-warnings",
                        "--force-ipv4",
                        "--socket-timeout", "20",
                        "--retries", "3",
                        "--fragment-retries", "3",
                        "--concurrent-fragments", "4",
                        "-f", "bestaudio[ext=m4a]/bestaudio[ext=mp3]/bestaudio[ext=aac]/bestaudio",
                        "-o", template
                    ]
                    if needsMetaFetch {
                        args.append(contentsOf: [
                            "--no-simulate",
                            "--print", "before_dl:QUASAR_META:%(title)s|||%(artist,uploader,channel)s"
                        ])
                    }
                    args.append(result.webpageUrl)

                    var maxFrac: Double = -1.0
                    let out = try YTDLP.shared.run(args, id: taskId) { line, _ in
                        let trimmed = line.trimmingCharacters(in: .whitespacesAndNewlines)
                        if let regex = progressRegex,
                           let match = regex.firstMatch(in: trimmed, range: NSRange(trimmed.startIndex..., in: trimmed)),
                           let range = Range(match.range(at: 1), in: trimmed),
                           let pct = Double(trimmed[range]) {
                            let clampedPct = min(100.0, max(0.0, pct))
                            let frac = (clampedPct / 100.0) * 0.94
                            if frac >= maxFrac {
                                maxFrac = frac
                                Task { @MainActor [weak self] in
                                    self?.updateTask(id: taskId, progress: frac, status: "\(Int(clampedPct))%")
                                }
                            }
                        } else if trimmed.localizedCaseInsensitiveContains("Retrying") {
                            let current = maxFrac
                            Task { @MainActor [weak self] in
                                self?.updateTask(id: taskId, progress: current, status: "Retrying...")
                            }
                        } else if trimmed.hasPrefix("[download] Destination:") && maxFrac < 0.0 {
                            maxFrac = 0.0
                            Task { @MainActor [weak self] in
                                self?.updateTask(id: taskId, progress: 0.0, status: "0%")
                            }
                        }
                    }
                    guard out.code == 0 else {
                        throw NSError(domain: "YTDLP", code: Int(out.code), userInfo: [
                            NSLocalizedDescriptionKey: out.errorMessage ?? "Download failed (code \(out.code))"
                        ])
                    }

                    var fetchedTitle: String? = nil
                    var fetchedArtist: String? = nil
                    for line in out.stdout.components(separatedBy: .newlines) {
                        if line.hasPrefix("QUASAR_META:") {
                            let payload = String(line.dropFirst("QUASAR_META:".count))
                            let parts = payload.components(separatedBy: "|||")
                            if let t = parts.first?.trimmingCharacters(in: .whitespacesAndNewlines),
                               !t.isEmpty, t != "NA", t != "None" {
                                fetchedTitle = t
                            }
                            if parts.count > 1 {
                                let a = parts[1].trimmingCharacters(in: .whitespacesAndNewlines)
                                if !a.isEmpty, a != "NA", a != "None" {
                                    fetchedArtist = a
                                }
                            }
                        }
                    }

                    let fm = FileManager.default
                    let files = (try? fm.contentsOfDirectory(at: musicDir, includingPropertiesForKeys: [.contentModificationDateKey])) ?? []
                    if let downloaded = files
                        .filter({ $0.lastPathComponent.hasPrefix(baseName) && !$0.pathExtension.lowercased().hasSuffix("part") })
                        .sorted(by: { $0.lastPathComponent < $1.lastPathComponent })
                        .first {
                        return .success((downloaded, fetchedTitle, fetchedArtist))
                    }
                    throw NSError(domain: "YTDLP", code: -1, userInfo: [NSLocalizedDescriptionKey: "Downloaded file not found"])
                } catch {
                    return .failure(error)
                }
            }.value
        }

        var downloadResult = await runSingleAttempt()
        if case .failure = downloadResult, !cancelledTaskIds.contains(taskId) {
            // Remove partial files and automatically retry once after brief backoff
            let fm = FileManager.default
            if let files = try? fm.contentsOfDirectory(at: musicDir, includingPropertiesForKeys: nil) {
                for f in files where f.lastPathComponent.hasPrefix(baseName) && f.pathExtension.lowercased().hasSuffix("part") {
                    try? fm.removeItem(at: f)
                }
            }
            updateTask(id: taskId, progress: -1.0, status: "Retrying...")
            try? await Task.sleep(nanoseconds: 2_000_000_000)
            if !cancelledTaskIds.contains(taskId) {
                downloadResult = await runSingleAttempt()
            }
        }

        if cancelledTaskIds.contains(taskId) {
            activeDownloads.removeAll { $0.id == taskId }
            return nil
        }

        switch downloadResult {
        case .success(let (fileURL, fetchedTitle, fetchedArtist)):
            updateTask(id: taskId, progress: 0.97, status: "Saving artwork...")
            let resolvedTitle = MetadataCleaner.shared.cleanTitle(
                rawTitle: (needsMetaFetch ? fetchedTitle : nil) ?? result.title
            )
            let rawArtistCandidate: String? = needsMetaFetch ? fetchedArtist : result.uploader
            let resolvedArtist = MetadataCleaner.shared.cleanChannelName(rawChannel: rawArtistCandidate)
            library.saveTrackMetadata(
                forFileURL: fileURL,
                title: resolvedTitle,
                artist: resolvedArtist,
                sourceType: result.source.name,
                sourceId: result.id,
                sourceUrl: result.webpageUrl
            )
            if let thumbStr = result.thumbnailUrl, let thumbURL = URL(string: thumbStr) {
                if let (data, _) = try? await URLSession.shared.data(from: thumbURL), !data.isEmpty {
                    _ = library.saveArtwork(data: data, forFileURL: fileURL)
                }
            }
            await library.rescan()
            activeDownloads.removeAll { $0.id == taskId }
            return library.tracks.first(where: { $0.uri == fileURL.path })

        case .failure(let err):
            updateTask(id: taskId, progress: 0, status: err.localizedDescription, failed: true)
            try? await Task.sleep(nanoseconds: 3_000_000_000)
            activeDownloads.removeAll { $0.id == taskId }
            return nil
        }
    }

    func cancelDownload(id: String) {
        cancelledTaskIds.insert(id)
        Task.detached {
            YTDLP.shared.cancel(id: id)
        }
        activeDownloads.removeAll { $0.id == id }
    }

    func importSharedPlaylist(_ shared: SharedPlaylist) async {
        enqueueSharedPlaylists([shared])
    }

    func enqueueSharedPlaylists(_ list: [SharedPlaylist]) {
        guard !list.isEmpty else { return }
        for shared in list {
            pendingPlaylistQueue.append((id: UUID().uuidString, shared: shared))
        }
        publishQueuedPlaylistsSnapshot()
        ensureImportWorkerRunning()
    }

    func removeQueuedPlaylist(id: String) {
        pendingPlaylistQueue.removeAll { $0.id == id }
        publishQueuedPlaylistsSnapshot()
    }

    func cancelImportQueue() {
        pendingPlaylistQueue.removeAll()
        importWorkerTask?.cancel()
        importWorkerTask = nil
        importState.isImporting = false
        importState.currentTitle = ""
        importState.activeQueueTracks = []
        importState.queuedPlaylists = []
    }

    func dismissImportSummary() {
        importState.completedReports = []
        importState.summaryMessage = nil
        if !importState.isImporting {
            importState.failedItems = []
        }
    }

    private func publishQueuedPlaylistsSnapshot() {
        importState.queuedPlaylists = pendingPlaylistQueue.map { entry in
            let items = entry.shared.items as [SharedTrackItem]
            let preview = items.prefix(4).map { resolveDisplayLabel(for: $0) }
            return IosQueuedPlaylistRecord(
                id: entry.id,
                playlistName: entry.shared.name,
                trackCount: items.count,
                previewTitles: preview
            )
        }
    }

    private func ensureImportWorkerRunning() {
        if let existing = importWorkerTask, !existing.isCancelled {
            return
        }
        importWorkerTask = Task { @MainActor [weak self] in
            guard let self else { return }
            while !Task.isCancelled {
                guard !self.pendingPlaylistQueue.isEmpty else { break }
                let next = self.pendingPlaylistQueue.removeFirst()
                self.publishQueuedPlaylistsSnapshot()
                await self.processSinglePlaylistImport(next.shared)
            }
            self.importWorkerTask = nil
            self.importState.isImporting = false
            self.importState.currentTitle = ""
            self.importState.activeQueueTracks = []
        }
    }

    private func canonicalItemKey(for item: SharedTrackItem) -> String {
        if let yt = item as? SharedTrackItem.YouTube {
            return "yt:\(yt.videoId.trimmingCharacters(in: .whitespacesAndNewlines).lowercased())"
        }
        if let sc = item as? SharedTrackItem.SoundCloudId {
            return "sc:\(sc.trackId.trimmingCharacters(in: .whitespacesAndNewlines).lowercased())"
        }
        if let direct = item as? SharedTrackItem.DirectUrl {
            var u = direct.url.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            while u.hasSuffix("/") { u.removeLast() }
            return "url:\(u)"
        }
        if let sq = item as? SharedTrackItem.SearchQuery {
            let t = sq.title.lowercased().trimmingCharacters(in: .whitespacesAndNewlines)
            let a = (sq.artist ?? "").lowercased().trimmingCharacters(in: .whitespacesAndNewlines)
            return "q:\(t)|\(a)"
        }
        if let local = item as? SharedTrackItem.LocalFallback {
            let t = local.title.lowercased().trimmingCharacters(in: .whitespacesAndNewlines)
            let a = (local.artist ?? "").lowercased().trimmingCharacters(in: .whitespacesAndNewlines)
            return "local:\(t)|\(a)"
        }
        return "other:\(UUID().uuidString)"
    }

    private func findExistingTrack(for item: SharedTrackItem) -> Track? {
        let key = canonicalItemKey(for: item)
        if let cached = downloadedTrackCache[key] {
            return cached
        }
        let sharedTrack = SharedTrack(title: resolveDisplayLabel(for: item), item: item)
        let slot = PlaylistShareCodec.shared.matchSingleTrack(
            shared: sharedTrack,
            libraryTracks: library.tracks,
            readPurl: { _ in nil }
        )
        if let matched = slot as? ImportTrackSlot.Matched {
            downloadedTrackCache[key] = matched.existingTrack
            return matched.existingTrack
        }
        return nil
    }

    private func processSinglePlaylistImport(_ shared: SharedPlaylist) async {
        beginBackgroundWork()
        defer { endBackgroundWork() }

        let plan = PlaylistShareCodec.shared.buildImportPlan(
            shared: shared,
            libraryTracks: library.tracks,
            readPurl: { _ in nil }
        )
        let slots = plan.slots as [ImportTrackSlot]
        let existingReports = importState.completedReports
        let existingQueued = importState.queuedPlaylists

        var queueRecords: [IosQueueTrackRecord] = slots.map { slot in
            if let matched = slot as? ImportTrackSlot.Matched {
                return IosQueueTrackRecord(
                    title: matched.existingTrack.title,
                    status: "ALREADY_LOCAL",
                    detail: "Already in library"
                )
            } else if let missing = slot as? ImportTrackSlot.MissingDownloadable {
                return IosQueueTrackRecord(
                    title: resolveDisplayLabel(for: missing.item),
                    status: "WAITING",
                    detail: "Waiting in queue"
                )
            } else if let localOnly = slot as? ImportTrackSlot.MissingLocalOnly {
                return IosQueueTrackRecord(
                    title: localOnly.item.title,
                    status: "ALREADY_LOCAL",
                    detail: "Local-only (skipped)"
                )
            }
            return IosQueueTrackRecord(title: "Track", status: "WAITING", detail: "")
        }

        importState = IosImportState(
            isImporting: true,
            playlistName: shared.name,
            completedCount: 0,
            totalCount: slots.count,
            currentTitle: "Preparing...",
            summaryMessage: existingReports.last?.summaryMessage,
            failedItems: [],
            activeQueueTracks: queueRecords,
            queuedPlaylists: existingQueued,
            completedReports: existingReports
        )

        var orderedTrackIds: [String] = []
        var failed: [(String, SharedTrackItem, String)] = []

        for (index, slot) in slots.enumerated() {
            if Task.isCancelled { break }
            if let matched = slot as? ImportTrackSlot.Matched {
                orderedTrackIds.append(matched.existingTrack.id)
                downloadedTrackCache[canonicalItemKey(for: matched.item)] = matched.existingTrack
            } else if let missing = slot as? ImportTrackSlot.MissingDownloadable {
                let label = resolveDisplayLabel(for: missing.item)
                let itemKey = canonicalItemKey(for: missing.item)

                // Pre-resolve duplicate check against session cache & live library
                if let preExisting = findExistingTrack(for: missing.item) {
                    orderedTrackIds.append(preExisting.id)
                    queueRecords[index] = IosQueueTrackRecord(
                        title: preExisting.title,
                        status: "ALREADY_LOCAL",
                        detail: "Already in library (skipped)"
                    )
                    importState.activeQueueTracks = queueRecords
                    importState.currentTitle = "Skipped duplicate: \(preExisting.title)"
                    importState.completedCount = index + 1
                    continue
                }

                queueRecords[index] = IosQueueTrackRecord(title: label, status: "DOWNLOADING", detail: "Resolving...")
                importState.activeQueueTracks = queueRecords
                importState.currentTitle = label

                if let queryItem = missing.item as? SharedTrackItem.SearchQuery {
                    let q = ExternalPlaylistParser.shared.buildSearchQueryString(
                        title: queryItem.title,
                        artist: queryItem.artist
                    )
                    if let candidates = try? await search(query: q, source: .youtube),
                       let picked = ExternalPlaylistParser.shared.pickBestYouTubeMatch(
                           candidates: candidates,
                           title: queryItem.title,
                           artist: queryItem.artist,
                           durationSec: queryItem.durationSec
                       ) {
                        let resolvedKey = "res:\(picked.source.name):\(picked.id.lowercased())"
                        let postExisting = downloadedTrackCache[resolvedKey]
                            ?? library.tracks.first(where: { track in
                                (track.sourceId?.caseInsensitiveCompare(picked.id) == .orderedSame) ||
                                track.uri.localizedCaseInsensitiveContains("[\(picked.id)]")
                            })
                        if let postExisting {
                            downloadedTrackCache[itemKey] = postExisting
                            downloadedTrackCache[resolvedKey] = postExisting
                            orderedTrackIds.append(postExisting.id)
                            queueRecords[index] = IosQueueTrackRecord(
                                title: postExisting.title,
                                status: "ALREADY_LOCAL",
                                detail: "Already in library (skipped)"
                            )
                            importState.activeQueueTracks = queueRecords
                        } else {
                            queueRecords[index] = IosQueueTrackRecord(title: picked.title, status: "DOWNLOADING", detail: "Downloading...")
                            importState.activeQueueTracks = queueRecords
                            importState.currentTitle = picked.title
                            if let downloaded = await download(result: picked, fromPlaylistImport: true) {
                                downloadedTrackCache[itemKey] = downloaded
                                downloadedTrackCache[resolvedKey] = downloaded
                                orderedTrackIds.append(downloaded.id)
                                queueRecords[index] = IosQueueTrackRecord(title: downloaded.title, status: "COMPLETED", detail: "Downloaded")
                                importState.activeQueueTracks = queueRecords
                                library.createPlaylist(
                                    name: shared.name,
                                    trackIds: orderedTrackIds,
                                    author: shared.author,
                                    note: shared.note
                                )
                            } else {
                                failed.append((picked.title, missing.item, "Download failed"))
                                queueRecords[index] = IosQueueTrackRecord(title: picked.title, status: "FAILED", detail: "Download failed")
                                importState.activeQueueTracks = queueRecords
                            }
                        }
                    } else {
                        failed.append((label, missing.item, "No matching track found"))
                        queueRecords[index] = IosQueueTrackRecord(title: label, status: "FAILED", detail: "No matching track found")
                        importState.activeQueueTracks = queueRecords
                    }
                } else if let url = resolveDownloadUrl(for: missing.item) {
                    let res = SearchResult(
                        id: resolveSourceId(for: missing.item),
                        title: label,
                        uploader: nil,
                        durationMs: 0,
                        thumbnailUrl: resolveThumbnailUrl(for: missing.item),
                        source: missing.item is SharedTrackItem.SoundCloudId ? .soundcloud : .youtube,
                        webpageUrl: url
                    )
                    queueRecords[index] = IosQueueTrackRecord(title: label, status: "DOWNLOADING", detail: "Downloading...")
                    importState.activeQueueTracks = queueRecords
                    if let downloaded = await download(result: res, fromPlaylistImport: true) {
                        downloadedTrackCache[itemKey] = downloaded
                        downloadedTrackCache["res:\(res.source.name):\(res.id.lowercased())"] = downloaded
                        orderedTrackIds.append(downloaded.id)
                        queueRecords[index] = IosQueueTrackRecord(title: downloaded.title, status: "COMPLETED", detail: "Downloaded")
                        importState.activeQueueTracks = queueRecords
                        library.createPlaylist(
                            name: shared.name,
                            trackIds: orderedTrackIds,
                            author: shared.author,
                            note: shared.note
                        )
                    } else {
                        failed.append((label, missing.item, "Download failed"))
                        queueRecords[index] = IosQueueTrackRecord(title: label, status: "FAILED", detail: "Download failed")
                        importState.activeQueueTracks = queueRecords
                    }
                } else {
                    failed.append((label, missing.item, "Unsupported source"))
                    queueRecords[index] = IosQueueTrackRecord(title: label, status: "FAILED", detail: "Unsupported source")
                    importState.activeQueueTracks = queueRecords
                }
                if index + 1 < slots.count {
                    try? await Task.sleep(nanoseconds: 300_000_000)
                }
            }
            importState.completedCount = index + 1
        }

        if !orderedTrackIds.isEmpty {
            library.createPlaylist(
                name: shared.name,
                trackIds: orderedTrackIds,
                author: shared.author,
                note: shared.note
            )
        }

        let summary = "Imported '\(shared.name)': \(orderedTrackIds.count)/\(slots.count) songs" +
            (failed.isEmpty ? "" : " (\(failed.count) failed)")
        let report = IosCompletedReportRecord(
            id: UUID().uuidString,
            playlistName: shared.name,
            summaryMessage: summary,
            failedCount: failed.count
        )
        importState.failedItems = failed
        importState.summaryMessage = summary
        importState.completedReports.append(report)
    }

    func importSingleSharedTrack(_ shared: SharedTrack) async -> Track? {
        let slot = PlaylistShareCodec.shared.matchSingleTrack(
            shared: shared,
            libraryTracks: library.tracks,
            readPurl: { _ in nil }
        )
        if let matched = slot as? ImportTrackSlot.Matched {
            return matched.existingTrack
        }
        guard let url = resolveDownloadUrl(for: shared.item) else { return nil }
        let res = SearchResult(
            id: resolveSourceId(for: shared.item),
            title: shared.title,
            uploader: nil,
            durationMs: 0,
            thumbnailUrl: resolveThumbnailUrl(for: shared.item),
            source: shared.item is SharedTrackItem.SoundCloudId ? .soundcloud : .youtube,
            webpageUrl: url
        )
        return await download(result: res)
    }

    private func resolveDownloadUrl(for item: SharedTrackItem) -> String? {
        if let yt = item as? SharedTrackItem.YouTube {
            return "https://www.youtube.com/watch?v=\(yt.videoId)"
        }
        if let sc = item as? SharedTrackItem.SoundCloudId {
            return "https://api.soundcloud.com/tracks/\(sc.trackId)"
        }
        if let direct = item as? SharedTrackItem.DirectUrl {
            return direct.url
        }
        return nil
    }

    private func resolveSourceId(for item: SharedTrackItem) -> String {
        if let yt = item as? SharedTrackItem.YouTube { return yt.videoId }
        if let sc = item as? SharedTrackItem.SoundCloudId { return sc.trackId }
        return String(UUID().uuidString.prefix(11))
    }

    private func resolveDisplayLabel(for item: SharedTrackItem) -> String {
        if let yt = item as? SharedTrackItem.YouTube { return "YouTube \(yt.videoId)" }
        if let sc = item as? SharedTrackItem.SoundCloudId { return "SoundCloud \(sc.trackId)" }
        if let direct = item as? SharedTrackItem.DirectUrl { return direct.url }
        if let sq = item as? SharedTrackItem.SearchQuery {
            if let a = sq.artist, !a.isEmpty { return "\(sq.title) — \(a)" }
            return sq.title
        }
        if let local = item as? SharedTrackItem.LocalFallback { return local.title }
        return "Track"
    }

    func fetchExternalPlaylist(url rawUrl: String) async -> (SharedPlaylist?, String?) {
        guard let link = ExternalPlaylistParser.shared.detectPlaylistUrl(rawInput: rawUrl) else {
            return (nil, "Unsupported playlist URL")
        }
        if link.platform == .spotify {
            let type = link.spotifyType ?? "playlist"
            guard let id = link.spotifyId,
                  let embedURL = URL(string: "https://open.spotify.com/embed/\(type)/\(id)") else {
                return (nil, "Invalid Spotify link")
            }
            do {
                var req = URLRequest(url: embedURL)
                req.timeoutInterval = 20
                req.setValue("Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X)", forHTTPHeaderField: "User-Agent")
                let (data, resp) = try await URLSession.shared.data(for: req)
                let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
                guard (200...299).contains(code),
                      let html = String(data: data, encoding: .utf8) else {
                    return (nil, "Spotify returned HTTP \(code)")
                }
                if let parsed = ExternalPlaylistParser.shared.parseSpotifyEmbedHtml(html: html) {
                    return (parsed, nil)
                }
                return (nil, "Could not read Spotify playlist (it may be private or empty)")
            } catch {
                return (nil, error.localizedDescription)
            }
        }

        let targetUrl = link.url
        let isSoundCloud = (link.platform == .soundcloud)
        return await Task.detached(priority: .userInitiated) {
            do {
                let out = try YTDLP.shared.run([
                    "--flat-playlist",
                    "--no-warnings",
                    "-J",
                    targetUrl
                ])
                guard out.code == 0,
                      let data = out.stdout.data(using: .utf8),
                      let root = try JSONSerialization.jsonObject(with: data) as? [String: Any] else {
                    return (nil, out.errorMessage ?? "Could not extract playlist")
                }
                let name = ((root["title"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines)).flatMap { $0.isEmpty ? nil : $0 }
                    ?? (isSoundCloud ? "SoundCloud Playlist" : "YouTube Playlist")
                let author = ((root["uploader"] as? String) ?? (root["channel"] as? String))?.trimmingCharacters(in: .whitespacesAndNewlines)
                let entries = (root["entries"] as? [[String: Any]]) ?? []

                var items: [SharedTrackItem] = []
                var totalDurationSec: Int64 = 0
                for entry in entries {
                    let id = (entry["id"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
                    let webpage = ((entry["webpage_url"] as? String) ?? (entry["url"] as? String))?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
                    let dur = Int64(max(0.0, (entry["duration"] as? Double) ?? Double((entry["duration"] as? Int) ?? 0)))
                    totalDurationSec += dur

                    if !isSoundCloud {
                        let ytId: String? = (id.count == 11 && !id.contains("/"))
                            ? id
                            : PlaylistShareCodec.shared.extractYouTubeIdFromUrl(url: webpage)
                        if let ytId, !ytId.isEmpty {
                            items.append(SharedTrackItem.YouTube(videoId: ytId))
                        }
                    } else {
                        let cleanNum = id.components(separatedBy: ".").first ?? ""
                        if cleanNum.count >= 5 && cleanNum.allSatisfy({ $0.isNumber }) {
                            items.append(SharedTrackItem.SoundCloudId(trackId: cleanNum))
                        } else if webpage.hasPrefix("http://") || webpage.hasPrefix("https://") {
                            items.append(SharedTrackItem.DirectUrl(url: webpage))
                        }
                    }
                }
                guard !items.isEmpty else {
                    return (nil, "Playlist is empty or private")
                }
                let shared = SharedPlaylist(
                    name: name,
                    items: items,
                    author: author,
                    note: nil,
                    totalDurationSec: totalDurationSec > 0 ? KotlinLong(value: totalDurationSec) : nil
                )
                return (shared, nil)
            } catch {
                return (nil, error.localizedDescription)
            }
        }.value
    }

    private func resolveThumbnailUrl(for item: SharedTrackItem) -> String? {
        if let yt = item as? SharedTrackItem.YouTube {
            return "https://i.ytimg.com/vi/\(yt.videoId)/hqdefault.jpg"
        }
        return nil
    }

    private func updateTask(id: String, progress: Double, status: String, failed: Bool = false) {
        if let idx = activeDownloads.firstIndex(where: { $0.id == id }) {
            activeDownloads[idx].progress = progress
            activeDownloads[idx].status = status
            activeDownloads[idx].isFailed = failed
        }
    }
}
