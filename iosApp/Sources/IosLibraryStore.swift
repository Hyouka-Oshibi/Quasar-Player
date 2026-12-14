import Foundation
import AVFoundation
import CryptoKit
import QuasarIosUI

struct IosSavedTrackMetadata: Codable {
    var title: String?
    var artist: String?
    var sourceType: String?
    var sourceId: String?
    var sourceUrl: String?
}

@MainActor
final class IosLibraryStore: ObservableObject {
    @Published var tracks: [Track] = []
    @Published var playlists: [Playlist] = []
    @Published var isScanning: Bool = false

    private let fm = FileManager.default
    private let settings: IosSettingsStore?
    private let supportedExtensions: Set<String> = ["m4a", "mp3", "aac", "wav", "flac", "alac", "caf", "mp4"]

    init(settings: IosSettingsStore? = nil) {
        self.settings = settings
    }

    var musicDirectory: URL {
        if let custom = settings?.resolveCustomMusicFolderURL() {
            return custom
        }
        let docs = fm.urls(for: .documentDirectory, in: .userDomainMask)[0]
        let dir = docs.appendingPathComponent("QuasarPlayer", isDirectory: true)
        try? fm.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }

    var playlistsDirectory: URL {
        let dir = musicDirectory.appendingPathComponent("Playlists", isDirectory: true)
        try? fm.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }

    var artworkCacheDirectory: URL {
        let caches = fm.urls(for: .cachesDirectory, in: .userDomainMask)[0]
        let dir = caches.appendingPathComponent("QuasarArtwork", isDirectory: true)
        try? fm.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }

    private var metadataFileURL: URL {
        let appSupport = fm.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        let dir = appSupport.appendingPathComponent("QuasarPlayer", isDirectory: true)
        try? fm.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir.appendingPathComponent("track_metadata.json")
    }

    private nonisolated static func loadMetadataMap(from url: URL) -> [String: IosSavedTrackMetadata] {
        guard let data = try? Data(contentsOf: url),
              let decoded = try? JSONDecoder().decode([String: IosSavedTrackMetadata].self, from: data) else {
            return [:]
        }
        return decoded
    }

    func saveTrackMetadata(
        forFileURL fileURL: URL,
        title: String?,
        artist: String?,
        sourceType: String?,
        sourceId: String?,
        sourceUrl: String?
    ) {
        let metaURL = metadataFileURL
        var map = Self.loadMetadataMap(from: metaURL)
        let cleanTitle = title?.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanArtist = artist?.trimmingCharacters(in: .whitespacesAndNewlines)
        let entry = IosSavedTrackMetadata(
            title: (cleanTitle?.isEmpty == false) ? cleanTitle : nil,
            artist: (cleanArtist?.isEmpty == false) ? cleanArtist : nil,
            sourceType: sourceType,
            sourceId: sourceId,
            sourceUrl: sourceUrl
        )
        map[fileURL.lastPathComponent] = entry
        if let data = try? JSONEncoder().encode(map) {
            try? data.write(to: metaURL, options: .atomic)
        }
    }

    func stableTrackId(for fileURL: URL) -> String {
        let name = fileURL.lastPathComponent
        let digest = SHA256.hash(data: Data(name.utf8))
        return digest.prefix(6).map { String(format: "%02x", $0) }.joined()
    }

    func rescan() async {
        isScanning = true
        defer { isScanning = false }

        let dir = musicDirectory
        let artDir = artworkCacheDirectory
        let metaURL = metadataFileURL
        let exts = supportedExtensions

        let scannedTracks: [Track] = await Task.detached(priority: .userInitiated) {
            let fileManager = FileManager.default
            let savedMeta = Self.loadMetadataMap(from: metaURL)
            guard let items = try? fileManager.contentsOfDirectory(
                at: dir,
                includingPropertiesForKeys: [.contentModificationDateKey, .isRegularFileKey],
                options: [.skipsHiddenFiles]
            ) else { return [] }

            var results: [Track] = []
            for url in items {
                let ext = url.pathExtension.lowercased()
                guard exts.contains(ext) else { continue }
                let id = Self.computeStableId(filename: url.lastPathComponent)
                let modDate = (try? url.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? Date()
                let modMs = Int64(modDate.timeIntervalSince1970 * 1000.0)

                let asset = AVURLAsset(url: url)
                let loadedDuration = (try? await asset.load(.duration)) ?? .zero
                let durationSec = CMTimeGetSeconds(loadedDuration)
                let durationMs = durationSec.isFinite && durationSec > 0 ? Int64(durationSec * 1000.0) : 0

                let meta = savedMeta[url.lastPathComponent]
                var title = meta?.title ?? url.deletingPathExtension().lastPathComponent
                var artist: String? = meta?.artist

                let commonMeta = (try? await asset.load(.commonMetadata)) ?? []
                if meta?.title == nil,
                   let titleItem = AVMetadataItem.metadataItems(from: commonMeta, filteredByIdentifier: .commonIdentifierTitle).first,
                   let t = try? await titleItem.load(.stringValue),
                   !t.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    title = t
                }
                if (artist == nil || artist?.isEmpty == true),
                   let artistItem = AVMetadataItem.metadataItems(from: commonMeta, filteredByIdentifier: .commonIdentifierArtist).first,
                   let a = try? await artistItem.load(.stringValue),
                   !a.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    artist = a
                }

                // Strip trailing [videoId] from display title if filename was used
                if let range = title.range(of: #"\s*\[[^\]]+\]$"#, options: .regularExpression) {
                    let stripped = String(title[..<range.lowerBound]).trimmingCharacters(in: .whitespacesAndNewlines)
                    if !stripped.isEmpty { title = stripped }
                }

                // Locate or extract artwork JPG
                let artFile = artDir.appendingPathComponent("\(id).jpg")
                var artworkPath: String? = fileManager.fileExists(atPath: artFile.path) ? artFile.path : nil
                if artworkPath == nil {
                    let sidecarJpg = url.deletingPathExtension().appendingPathExtension("jpg")
                    let sidecarWebp = url.deletingPathExtension().appendingPathExtension("webp")
                    if fileManager.fileExists(atPath: sidecarJpg.path) {
                        try? fileManager.copyItem(at: sidecarJpg, to: artFile)
                        artworkPath = artFile.path
                    } else if fileManager.fileExists(atPath: sidecarWebp.path) {
                        artworkPath = sidecarWebp.path
                    } else if let artItem = AVMetadataItem.metadataItems(
                        from: commonMeta,
                        filteredByIdentifier: .commonIdentifierArtwork
                    ).first,
                    let artData = try? await artItem.load(.dataValue) {
                        try? artData.write(to: artFile)
                        artworkPath = artFile.path
                    }
                }

                let extracted = PlaylistShareCodec.shared.extractSourceFromFilename(filename: url.lastPathComponent)
                let cleanedArtist: String = {
                    if let raw = artist?.trimmingCharacters(in: .whitespacesAndNewlines), !raw.isEmpty {
                        return MetadataCleaner.shared.cleanChannelName(rawChannel: raw)
                    }
                    return "Unknown Artist"
                }()
                let track = Track(
                    id: id,
                    uri: url.path,
                    title: MetadataCleaner.shared.cleanTitle(rawTitle: title),
                    artist: cleanedArtist,
                    durationMs: durationMs,
                    hasEmbeddedArt: artworkPath != nil,
                    artworkPath: artworkPath,
                    lastModified: modMs,
                    sourceType: meta?.sourceType ?? extracted.sourceType?.name,
                    sourceId: meta?.sourceId ?? extracted.sourceId,
                    sourceUrl: meta?.sourceUrl ?? extracted.sourceUrl
                )
                results.append(track)
            }
            return results.sorted { $0.lastModified > $1.lastModified }
        }.value

        self.tracks = scannedTracks
        self.playlists = loadPlaylists(tracks: scannedTracks)
    }

    private nonisolated static func computeStableId(filename: String) -> String {
        let digest = SHA256.hash(data: Data(filename.utf8))
        return digest.prefix(6).map { String(format: "%02x", $0) }.joined()
    }

    func saveArtwork(data: Data, forFileURL fileURL: URL) -> String? {
        let id = stableTrackId(for: fileURL)
        let dest = artworkCacheDirectory.appendingPathComponent("\(id).jpg")
        do {
            try data.write(to: dest)
            return dest.path
        } catch {
            return nil
        }
    }

    func deleteTrack(_ track: Track) {
        let fileURL = URL(fileURLWithPath: track.uri)
        try? fm.removeItem(atPath: track.uri)
        if let art = track.artworkPath {
            try? fm.removeItem(atPath: art)
        }
        let metaURL = metadataFileURL
        var map = Self.loadMetadataMap(from: metaURL)
        if map.removeValue(forKey: fileURL.lastPathComponent) != nil,
           let data = try? JSONEncoder().encode(map) {
            try? data.write(to: metaURL, options: .atomic)
        }
        tracks.removeAll { $0.id == track.id }
        for pl in playlists {
            let ids = playlistTrackIds(pl).filter { $0 != track.id }
            savePlaylist(name: pl.name, trackIds: ids, author: pl.author, note: pl.note, created: pl.created)
        }
        playlists = loadPlaylists(tracks: tracks)
    }

    func renameTrack(_ track: Track, newTitle: String) {
        let clean = newTitle.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { return }
        let fileURL = URL(fileURLWithPath: track.uri)
        saveTrackMetadata(
            forFileURL: fileURL,
            title: clean,
            artist: track.artist,
            sourceType: track.sourceType,
            sourceId: track.sourceId,
            sourceUrl: track.sourceUrl
        )
        if let idx = tracks.firstIndex(where: { $0.id == track.id }) {
            let t = tracks[idx]
            tracks[idx] = Track(
                id: t.id,
                uri: t.uri,
                title: clean,
                artist: t.artist,
                durationMs: t.durationMs,
                hasEmbeddedArt: t.hasEmbeddedArt,
                artworkPath: t.artworkPath,
                lastModified: t.lastModified,
                sourceType: t.sourceType,
                sourceId: t.sourceId,
                sourceUrl: t.sourceUrl
            )
        }
    }

    // MARK: - Playlists (.m3u compatible with Android & Desktop)

    func playlistTrackIds(_ playlist: Playlist) -> [String] {
        (playlist.trackIds as? [String]) ?? []
    }

    func tracksInPlaylist(_ playlist: Playlist) -> [Track] {
        let map = Dictionary(uniqueKeysWithValues: tracks.map { ($0.id, $0) })
        return playlistTrackIds(playlist).compactMap { map[$0] }
    }

    func createPlaylist(name: String, trackIds: [String] = [], author: String? = nil, note: String? = nil) {
        let clean = sanitizeFilename(name)
        guard !clean.isEmpty else { return }
        savePlaylist(
            name: clean,
            trackIds: trackIds,
            author: author,
            note: note,
            created: Int64(Date().timeIntervalSince1970 * 1000.0)
        )
        playlists = loadPlaylists(tracks: tracks)
    }

    func addTracks(_ newTracks: [Track], toPlaylist playlist: Playlist) {
        var ids = playlistTrackIds(playlist)
        for t in newTracks where !ids.contains(t.id) {
            ids.append(t.id)
        }
        savePlaylist(name: playlist.name, trackIds: ids, author: playlist.author, note: playlist.note, created: playlist.created)
        playlists = loadPlaylists(tracks: tracks)
    }

    func updatePlaylistTrackOrder(_ playlist: Playlist, newTrackIds: [String]) {
        savePlaylist(name: playlist.name, trackIds: newTrackIds, author: playlist.author, note: playlist.note, created: playlist.created)
        playlists = loadPlaylists(tracks: tracks)
    }

    func deletePlaylist(_ playlist: Playlist) {
        let file = playlistsDirectory.appendingPathComponent("\(sanitizeFilename(playlist.name)).m3u")
        try? fm.removeItem(at: file)
        playlists = loadPlaylists(tracks: tracks)
    }

    private func savePlaylist(name: String, trackIds: [String], author: String?, note: String?, created: Int64) {
        let map = Dictionary(uniqueKeysWithValues: tracks.map { ($0.id, $0) })
        var lines: [String] = ["#EXTM3U", "#EXT-QUASAR-CREATED:\(created)"]
        if let a = author?.trimmingCharacters(in: .whitespacesAndNewlines), !a.isEmpty {
            lines.append("#EXT-QUASAR-AUTHOR:\(a)")
        }
        if let n = note?.trimmingCharacters(in: .whitespacesAndNewlines), !n.isEmpty {
            lines.append("#EXT-QUASAR-NOTE:\(n)")
        }
        for id in trackIds {
            if let track = map[id] {
                lines.append("#EXT-QUASAR-ID:\(id)")
                lines.append(URL(fileURLWithPath: track.uri).lastPathComponent)
            }
        }
        let file = playlistsDirectory.appendingPathComponent("\(sanitizeFilename(name)).m3u")
        try? lines.joined(separator: "\n").write(to: file, atomically: true, encoding: .utf8)
    }

    private func loadPlaylists(tracks: [Track]) -> [Playlist] {
        guard let files = try? fm.contentsOfDirectory(at: playlistsDirectory, includingPropertiesForKeys: nil) else {
            return []
        }
        let byFilename = Dictionary(uniqueKeysWithValues: tracks.map { (URL(fileURLWithPath: $0.uri).lastPathComponent, $0.id) })
        let byId = Set(tracks.map { $0.id })

        var result: [Playlist] = []
        for file in files where file.pathExtension.lowercased() == "m3u" {
            guard let content = try? String(contentsOf: file, encoding: .utf8) else { continue }
            let name = file.deletingPathExtension().lastPathComponent
            var created: Int64 = 0
            var author: String? = nil
            var note: String? = nil
            var ids: [String] = []
            var pendingId: String? = nil

            for rawLine in content.components(separatedBy: .newlines) {
                let line = rawLine.trimmingCharacters(in: .whitespacesAndNewlines)
                if line.isEmpty { continue }
                if line.hasPrefix("#EXT-QUASAR-CREATED:") {
                    created = Int64(line.dropFirst("#EXT-QUASAR-CREATED:".count)) ?? 0
                } else if line.hasPrefix("#EXT-QUASAR-AUTHOR:") {
                    author = String(line.dropFirst("#EXT-QUASAR-AUTHOR:".count))
                } else if line.hasPrefix("#EXT-QUASAR-NOTE:") {
                    note = String(line.dropFirst("#EXT-QUASAR-NOTE:".count))
                } else if line.hasPrefix("#EXT-QUASAR-ID:") {
                    pendingId = String(line.dropFirst("#EXT-QUASAR-ID:".count))
                } else if !line.hasPrefix("#") {
                    if let pid = pendingId, byId.contains(pid) {
                        ids.append(pid)
                    } else if let matched = byFilename[URL(fileURLWithPath: line).lastPathComponent] {
                        ids.append(matched)
                    }
                    pendingId = nil
                }
            }

            let mutableIds = NSMutableArray(array: ids)
            result.append(
                Playlist(
                    name: name,
                    created: created,
                    trackIds: mutableIds,
                    uri: file.path,
                    isPinned: false,
                    author: author,
                    note: note
                )
            )
        }
        return result.sorted { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending }
    }

    private func sanitizeFilename(_ name: String) -> String {
        let bad = CharacterSet(charactersIn: "/\\:*?\"<>|")
        return name.components(separatedBy: bad).joined(separator: "_").trimmingCharacters(in: .whitespacesAndNewlines)
    }
}
