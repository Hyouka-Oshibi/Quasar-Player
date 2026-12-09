import SwiftUI
import QuasarShared

struct LibraryView: View {
    @EnvironmentObject var library: IosLibraryStore
    @EnvironmentObject var player: IosAudioPlayer
    @EnvironmentObject var downloader: IosDownloader
    @EnvironmentObject var settings: IosSettingsStore
    @Environment(\.colorScheme) private var scheme

    @State private var segment = 0 // 0 = Tracks, 1 = Playlists
    @State private var query = ""
    @State private var showCreatePlaylist = false
    @State private var newPlaylistName = ""
    @State private var showImportCodeSheet = false
    @State private var importCodeText = ""
    @State private var shareText: String? = nil
    @State private var trackForPlaylist: Track? = nil

    private var filteredTracks: [Track] {
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !q.isEmpty else { return library.tracks }
        return library.tracks.filter {
            $0.title.localizedCaseInsensitiveContains(q) ||
            ($0.artist ?? "").localizedCaseInsensitiveContains(q)
        }
    }

    private var detectedPlaylistCode: SharedPlaylist? {
        PlaylistShareCodec.shared.decode(rawInput: query)
    }

    private var detectedTrackCode: SharedTrack? {
        PlaylistShareCodec.shared.decodeTrack(rawInput: query)
    }

    var body: some View {
        let colors = QuasarColors.forScheme(scheme)

        NavigationStack {
            ZStack {
                colors.background.ignoresSafeArea()
                VStack(spacing: 10) {
                    Picker("Library Section", selection: $segment) {
                        Text("Tracks (\(library.tracks.count))").tag(0)
                        Text("Playlists (\(library.playlists.count))").tag(1)
                    }
                    .pickerStyle(.segmented)
                    .padding(.horizontal, 16)

                    // Import status banner
                    if downloader.importState.isImporting {
                        HStack(spacing: 10) {
                            ProgressView()
                            VStack(alignment: .leading, spacing: 2) {
                                Text("Importing '\(downloader.importState.playlistName)'")
                                    .font(.caption.weight(.semibold))
                                Text("\(downloader.importState.completedCount)/\(downloader.importState.totalCount) • \(downloader.importState.currentTitle)")
                                    .font(.caption2)
                                    .foregroundColor(colors.onSurfaceVariant)
                                    .lineLimit(1)
                            }
                            Spacer()
                        }
                        .padding(12)
                        .background(colors.primaryContainer.opacity(0.6))
                        .clipShape(RoundedRectangle(cornerRadius: 12))
                        .padding(.horizontal, 16)
                    } else if let summary = downloader.importState.summaryMessage {
                        HStack {
                            Text(summary).font(.caption)
                            Spacer()
                            Button("Dismiss") { downloader.importState.summaryMessage = nil }
                                .font(.caption.weight(.semibold))
                        }
                        .padding(12)
                        .background(colors.surfaceContainer)
                        .clipShape(RoundedRectangle(cornerRadius: 12))
                        .padding(.horizontal, 16)
                    }

                    // Smart QPL / QTR share-code card when pasted into Search
                    if let sharedPl = detectedPlaylistCode {
                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                Text("Shared Playlist: \(sharedPl.name)")
                                    .font(.subheadline.weight(.semibold))
                                Text("\(sharedPl.items.count) tracks")
                                    .font(.caption)
                                    .foregroundColor(colors.onSurfaceVariant)
                            }
                            Spacer()
                            Button("Import") {
                                query = ""
                                Task { await downloader.importSharedPlaylist(sharedPl) }
                            }
                            .buttonStyle(.borderedProminent)
                            .tint(colors.primary)
                        }
                        .padding(12)
                        .background(colors.surfaceContainer)
                        .clipShape(RoundedRectangle(cornerRadius: 12))
                        .padding(.horizontal, 16)
                    } else if let sharedTr = detectedTrackCode {
                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                Text("Shared Track: \(sharedTr.title)")
                                    .font(.subheadline.weight(.semibold))
                                Text("Tap to download or locate")
                                    .font(.caption)
                                    .foregroundColor(colors.onSurfaceVariant)
                            }
                            Spacer()
                            Button("Get") {
                                query = ""
                                Task {
                                    if let t = await downloader.importSingleSharedTrack(sharedTr) {
                                        player.playTracks([t], startIndex: 0)
                                    }
                                }
                            }
                            .buttonStyle(.borderedProminent)
                            .tint(colors.primary)
                        }
                        .padding(12)
                        .background(colors.surfaceContainer)
                        .clipShape(RoundedRectangle(cornerRadius: 12))
                        .padding(.horizontal, 16)
                    }

                    if segment == 0 {
                        if filteredTracks.isEmpty {
                            Spacer()
                            VStack(spacing: 8) {
                                Image(systemName: "music.note.list")
                                    .font(.largeTitle)
                                    .foregroundColor(colors.onSurfaceVariant)
                                Text(library.tracks.isEmpty ? "No tracks yet" : "No matching tracks")
                                    .foregroundColor(colors.onSurfaceVariant)
                                if library.tracks.isEmpty {
                                    Text("Search and download songs, or drop audio files into Files -> Quasar Player.")
                                        .font(.caption)
                                        .foregroundColor(colors.onSurfaceVariant)
                                        .multilineTextAlignment(.center)
                                        .padding(.horizontal, 32)
                                }
                            }
                            Spacer()
                        } else {
                            List {
                                ForEach(Array(filteredTracks.enumerated()), id: \.element.id) { idx, track in
                                    let isCurrent = player.currentTrack?.id == track.id
                                    Button {
                                        player.playTracks(filteredTracks, startIndex: idx, playlistName: nil)
                                    } label: {
                                        HStack(spacing: 12) {
                                            CompactTrackArtView(artworkPath: track.artworkPath, size: 48)
                                            VStack(alignment: .leading, spacing: 2) {
                                                Text(track.title)
                                                    .font(.subheadline.weight(isCurrent ? .bold : .medium))
                                                    .foregroundColor(isCurrent ? colors.primary : colors.onSurface)
                                                    .lineLimit(1)
                                                Text(track.artist ?? "Unknown Artist")
                                                    .font(.caption)
                                                    .foregroundColor(colors.onSurfaceVariant)
                                                    .lineLimit(1)
                                            }
                                            Spacer()
                                            Text(formatDurationMs(track.durationMs))
                                                .font(.caption.monospacedDigit())
                                                .foregroundColor(colors.onSurfaceVariant)
                                        }
                                    }
                                    .listRowBackground(isCurrent ? colors.primaryContainer.opacity(0.35) : colors.surfaceLow)
                                    .contextMenu {
                                        Button {
                                            let res = PlaylistShareCodec.shared.encodeTrack(track: track, readPurl: { $0.sourceUrl })
                                            shareText = PlaylistShareCodec.shared.formatTrackShareMessage(track: track, code: res.code)
                                        } label: {
                                            Label("Share Song", systemImage: "square.and.arrow.up")
                                        }
                                        Button {
                                            trackForPlaylist = track
                                        } label: {
                                            Label("Add to Playlist", systemImage: "text.badge.plus")
                                        }
                                        Button(role: .destructive) {
                                            library.deleteTrack(track)
                                        } label: {
                                            Label("Delete", systemImage: "trash")
                                        }
                                    }
                                }
                            }
                            .listStyle(.plain)
                            .scrollContentBackground(.hidden)
                        }
                    } else {
                        List {
                            ForEach(library.playlists, id: \.name) { playlist in
                                let plTracks = library.tracksInPlaylist(playlist)
                                NavigationLink {
                                    PlaylistDetailView(playlist: playlist)
                                } label: {
                                    HStack(spacing: 12) {
                                        // First song cover thumbnail on playlist icon (matches Android & Desktop)
                                        CompactTrackArtView(artworkPath: plTracks.first?.artworkPath, size: 52, cornerRadius: 10)
                                        VStack(alignment: .leading, spacing: 2) {
                                            Text(playlist.name)
                                                .font(.subheadline.weight(.semibold))
                                                .foregroundColor(colors.onSurface)
                                            let totalMs = plTracks.reduce(Int64(0)) { $0 + $1.durationMs }
                                            Text("\(plTracks.count) songs • \(formatTotalDurationMs(totalMs))")
                                                .font(.caption)
                                                .foregroundColor(colors.onSurfaceVariant)
                                        }
                                    }
                                }
                                .listRowBackground(colors.surfaceLow)
                            }
                        }
                        .listStyle(.plain)
                        .scrollContentBackground(.hidden)
                    }
                }
            }
            .navigationTitle("Library")
            .searchable(text: $query, prompt: "Filter tracks or paste QPL/QTR code")
            .toolbar {
                ToolbarItemGroup(placement: .navigationBarTrailing) {
                    Button { showImportCodeSheet = true } label: {
                        Image(systemName: "square.and.arrow.down")
                    }
                    if segment == 1 {
                        Button { showCreatePlaylist = true } label: {
                            Image(systemName: "plus")
                        }
                    }
                    Button {
                        Task { await library.rescan() }
                    } label: {
                        Image(systemName: "arrow.clockwise")
                    }
                }
            }
            .alert("New Playlist", isPresented: $showCreatePlaylist) {
                TextField("Playlist name", text: $newPlaylistName)
                Button("Create") {
                    library.createPlaylist(name: newPlaylistName)
                    newPlaylistName = ""
                }
                Button("Cancel", role: .cancel) { newPlaylistName = "" }
            }
            .sheet(isPresented: $showImportCodeSheet) {
                NavigationStack {
                    VStack(spacing: 14) {
                        Text("Paste a Quasar playlist (QPL1/QPL2) or song code (QTR1):")
                            .font(.subheadline)
                            .frame(maxWidth: .infinity, alignment: .leading)
                        TextEditor(text: $importCodeText)
                            .frame(minHeight: 140)
                            .padding(8)
                            .overlay(RoundedRectangle(cornerRadius: 10).stroke(Color.secondary.opacity(0.3)))
                        Button("Import") {
                            let raw = importCodeText
                            importCodeText = ""
                            showImportCodeSheet = false
                            if let pl = PlaylistShareCodec.shared.decode(rawInput: raw) {
                                Task { await downloader.importSharedPlaylist(pl) }
                            } else if let tr = PlaylistShareCodec.shared.decodeTrack(rawInput: raw) {
                                Task { _ = await downloader.importSingleSharedTrack(tr) }
                            }
                        }
                        .buttonStyle(.borderedProminent)
                        .disabled(importCodeText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                        Spacer()
                    }
                    .padding()
                    .navigationTitle("Import Code")
                    .toolbar {
                        ToolbarItem(placement: .cancellationAction) {
                            Button("Close") { showImportCodeSheet = false }
                        }
                    }
                }
            }
            .sheet(isPresented: Binding(get: { shareText != nil }, set: { if !$0 { shareText = nil } })) {
                if let text = shareText { ShareSheet(items: [text]) }
            }
            .sheet(item: Binding(
                get: { trackForPlaylist.map { TrackBox(track: $0) } },
                set: { trackForPlaylist = $0?.track }
            )) { box in
                AddTrackToPlaylistSheet(track: box.track)
            }
        }
    }
}

private struct TrackBox: Identifiable {
    let track: Track
    var id: String { track.id }
}

struct PlaylistDetailView: View {
    let playlist: Playlist
    @EnvironmentObject var library: IosLibraryStore
    @EnvironmentObject var player: IosAudioPlayer
    @Environment(\.colorScheme) private var scheme
    @State private var shareText: String? = nil

    var body: some View {
        let colors = QuasarColors.forScheme(scheme)
        let currentPl = library.playlists.first(where: { $0.name == playlist.name }) ?? playlist
        let plTracks = library.tracksInPlaylist(currentPl)

        List {
            Section {
                HStack(spacing: 14) {
                    CompactTrackArtView(artworkPath: plTracks.first?.artworkPath, size: 72, cornerRadius: 12)
                    VStack(alignment: .leading, spacing: 4) {
                        Text(currentPl.name).font(.headline)
                        if let author = currentPl.author, !author.isEmpty {
                            Text("by \(author)").font(.caption).foregroundColor(colors.primary)
                        }
                        Text("\(plTracks.count) tracks • \(formatTotalDurationMs(plTracks.reduce(0) { $0 + $1.durationMs }))")
                            .font(.caption)
                            .foregroundColor(colors.onSurfaceVariant)
                    }
                    Spacer()
                }
                HStack(spacing: 12) {
                    Button {
                        player.playTracks(plTracks, startIndex: 0, playlistName: currentPl.name)
                    } label: {
                        Label("Play", systemImage: "play.fill").frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(colors.primary)
                    .disabled(plTracks.isEmpty)

                    Button {
                        let res = PlaylistShareCodec.shared.encode(
                            playlistName: currentPl.name,
                            tracks: plTracks,
                            author: currentPl.author,
                            note: currentPl.note,
                            readPurl: { $0.sourceUrl }
                        )
                        shareText = PlaylistShareCodec.shared.formatShareMessage(
                            playlistName: currentPl.name,
                            author: currentPl.author,
                            note: currentPl.note,
                            code: res.code
                        )
                    } label: {
                        Label("Share", systemImage: "square.and.arrow.up").frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.bordered)
                    .disabled(plTracks.isEmpty)
                }
            }

            Section("Songs") {
                ForEach(Array(plTracks.enumerated()), id: \.element.id) { idx, track in
                    Button {
                        player.playTracks(plTracks, startIndex: idx, playlistName: currentPl.name)
                    } label: {
                        HStack(spacing: 12) {
                            CompactTrackArtView(artworkPath: track.artworkPath, size: 44)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(track.title).font(.subheadline).foregroundColor(colors.onSurface).lineLimit(1)
                                Text(track.artist ?? "Unknown Artist").font(.caption).foregroundColor(colors.onSurfaceVariant).lineLimit(1)
                            }
                            Spacer()
                            Text(formatDurationMs(track.durationMs)).font(.caption).foregroundColor(colors.onSurfaceVariant)
                        }
                    }
                }
                .onMove { from, to in
                    var ids = plTracks.map { $0.id }
                    ids.move(fromOffsets: from, toOffset: to)
                    library.updatePlaylistTrackOrder(currentPl, newTrackIds: ids)
                }
                .onDelete { offsets in
                    var ids = plTracks.map { $0.id }
                    ids.remove(atOffsets: offsets)
                    library.updatePlaylistTrackOrder(currentPl, newTrackIds: ids)
                }
            }
        }
        .navigationTitle(currentPl.name)
        .toolbar { EditButton() }
        .sheet(isPresented: Binding(get: { shareText != nil }, set: { if !$0 { shareText = nil } })) {
            if let text = shareText { ShareSheet(items: [text]) }
        }
    }
}
