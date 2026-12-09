import SwiftUI
import QuasarShared

struct LibraryView: View {
    var onJumpToPlaying: () -> Void = {}

    @EnvironmentObject var library: IosLibraryStore
    @EnvironmentObject var player: IosAudioPlayer
    @EnvironmentObject var downloader: IosDownloader
    @Environment(\.colorScheme) private var scheme

    @State private var segment = 0 // 0 = Tracks, 1 = Playlists
    @State private var query = ""
    @State private var selectedPlaylist: Playlist? = nil
    @State private var showCreatePlaylist = false
    @State private var newPlaylistName = ""
    @State private var showImportCodeSheet = false
    @State private var importCodeText = ""
    @State private var shareText: String? = nil
    @State private var actionTrack: Track? = nil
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

        if let openPl = selectedPlaylist {
            PlaylistDetailView(
                playlist: openPl,
                onBack: { selectedPlaylist = nil },
                onJumpToPlaying: onJumpToPlaying
            )
        } else {
            ZStack(alignment: .bottomTrailing) {
                colors.background.ignoresSafeArea()

                VStack(spacing: 12) {
                    // Header row matching Android LibraryScreen
                    HStack {
                        Text("Library")
                            .font(.title2.weight(.bold))
                            .foregroundColor(colors.onSurface)
                        Spacer()
                        Button { showImportCodeSheet = true } label: {
                            Image(systemName: "square.and.arrow.down")
                                .font(.system(size: 16, weight: .semibold))
                                .foregroundColor(colors.primary)
                                .frame(width: 36, height: 36)
                                .background(colors.surfaceContainer)
                                .clipShape(RoundedRectangle(cornerRadius: 10))
                        }
                        Button {
                            Task { await library.rescan() }
                        } label: {
                            Image(systemName: "arrow.clockwise")
                                .font(.system(size: 15, weight: .semibold))
                                .foregroundColor(colors.onSurfaceVariant)
                                .frame(width: 36, height: 36)
                                .background(colors.surfaceContainer)
                                .clipShape(RoundedRectangle(cornerRadius: 10))
                        }
                    }
                    .padding(.horizontal, 16)
                    .padding(.top, 10)

                    // Inline rounded Quasar search bar
                    QuasarSearchField(
                        colors: colors,
                        placeholder: "Search tracks or paste QPL / QTR code...",
                        text: $query
                    )
                    .padding(.horizontal, 16)

                    // Segmented pill tabs matching Android Material3
                    HStack(spacing: 10) {
                        QuasarChipButton(
                            colors: colors,
                            title: "Tracks (\(library.tracks.count))",
                            icon: "music.note",
                            selected: segment == 0,
                            fullWidth: true
                        ) { segment = 0 }

                        QuasarChipButton(
                            colors: colors,
                            title: "Playlists (\(library.playlists.count))",
                            icon: "music.note.list",
                            selected: segment == 1,
                            fullWidth: true
                        ) { segment = 1 }
                    }
                    .padding(.horizontal, 16)

                    // Import status banner
                    if downloader.importState.isImporting {
                        QuasarCard(colors: colors, padding: 12, cornerRadius: 12, fill: colors.primaryContainer.opacity(0.65)) {
                            HStack(spacing: 10) {
                                ProgressView().tint(colors.primary)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text("Importing '\(downloader.importState.playlistName)'")
                                        .font(.caption.weight(.semibold))
                                        .foregroundColor(colors.onPrimaryContainer)
                                    Text("\(downloader.importState.completedCount)/\(downloader.importState.totalCount) • \(downloader.importState.currentTitle)")
                                        .font(.caption2)
                                        .foregroundColor(colors.onPrimaryContainer.opacity(0.85))
                                        .lineLimit(1)
                                }
                                Spacer()
                            }
                        }
                        .padding(.horizontal, 16)
                    } else if let summary = downloader.importState.summaryMessage {
                        QuasarCard(colors: colors, padding: 12, cornerRadius: 12) {
                            HStack {
                                Text(summary).font(.caption).foregroundColor(colors.onSurface)
                                Spacer()
                                Button("Dismiss") { downloader.importState.summaryMessage = nil }
                                    .font(.caption.weight(.semibold))
                                    .foregroundColor(colors.primary)
                            }
                        }
                        .padding(.horizontal, 16)
                    }

                    // Smart QPL / QTR code card
                    if let sharedPl = detectedPlaylistCode {
                        QuasarCard(colors: colors, padding: 14, cornerRadius: 14) {
                            HStack {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text("Shared Playlist: \(sharedPl.name)")
                                        .font(.subheadline.weight(.semibold))
                                        .foregroundColor(colors.onSurface)
                                    Text("\(sharedPl.items.count) tracks")
                                        .font(.caption)
                                        .foregroundColor(colors.onSurfaceVariant)
                                }
                                Spacer()
                                Button("Import") {
                                    query = ""
                                    Task { await downloader.importSharedPlaylist(sharedPl) }
                                }
                                .font(.caption.weight(.bold))
                                .foregroundColor(colors.onPrimary)
                                .padding(.horizontal, 14)
                                .padding(.vertical, 8)
                                .background(colors.primary)
                                .clipShape(RoundedRectangle(cornerRadius: 10))
                            }
                        }
                        .padding(.horizontal, 16)
                    } else if let sharedTr = detectedTrackCode {
                        QuasarCard(colors: colors, padding: 14, cornerRadius: 14) {
                            HStack {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text("Shared Song: \(sharedTr.title)")
                                        .font(.subheadline.weight(.semibold))
                                        .foregroundColor(colors.onSurface)
                                    Text("Tap to download or play")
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
                                .font(.caption.weight(.bold))
                                .foregroundColor(colors.onPrimary)
                                .padding(.horizontal, 14)
                                .padding(.vertical, 8)
                                .background(colors.primary)
                                .clipShape(RoundedRectangle(cornerRadius: 10))
                            }
                        }
                        .padding(.horizontal, 16)
                    }

                    // Content list (custom ScrollView + LazyVStack, zero Apple grey List chrome!)
                    ScrollView {
                        LazyVStack(spacing: 8) {
                            if segment == 0 {
                                if filteredTracks.isEmpty {
                                    emptyLibraryState(
                                        colors: colors,
                                        icon: "music.note.list",
                                        title: library.tracks.isEmpty ? "No tracks yet" : "No matching tracks",
                                        subtitle: library.tracks.isEmpty
                                            ? "Search & download songs or add audio files in Files -> On My iPhone -> Quasar Player."
                                            : "Try another search term."
                                    )
                                } else {
                                    ForEach(Array(filteredTracks.enumerated()), id: \.element.id) { idx, track in
                                        let isCurrent = player.currentTrack?.id == track.id
                                        trackRow(track: track, isCurrent: isCurrent, colors: colors) {
                                            if isCurrent {
                                                onJumpToPlaying()
                                            } else {
                                                player.playTracks(filteredTracks, startIndex: idx, playlistName: nil)
                                            }
                                        }
                                    }
                                }
                            } else {
                                if library.playlists.isEmpty {
                                    emptyLibraryState(
                                        colors: colors,
                                        icon: "music.note.list",
                                        title: "No playlists yet",
                                        subtitle: "Tap + to create a playlist or import a QPL code."
                                    )
                                } else {
                                    ForEach(library.playlists, id: \.name) { playlist in
                                        let plTracks = library.tracksInPlaylist(playlist)
                                        let totalMs = plTracks.reduce(Int64(0)) { $0 + $1.durationMs }
                                        Button {
                                            selectedPlaylist = playlist
                                        } label: {
                                            HStack(spacing: 12) {
                                                CompactTrackArtView(artworkPath: plTracks.first?.artworkPath, size: 54, cornerRadius: 10)
                                                VStack(alignment: .leading, spacing: 3) {
                                                    Text(playlist.name)
                                                        .font(.subheadline.weight(.semibold))
                                                        .foregroundColor(colors.onSurface)
                                                        .lineLimit(1)
                                                    Text("\(plTracks.count) songs • \(formatTotalDurationMs(totalMs))")
                                                        .font(.caption)
                                                        .foregroundColor(colors.onSurfaceVariant)
                                                    if let author = playlist.author, !author.isEmpty {
                                                        Text("by \(author)")
                                                            .font(.caption2)
                                                            .foregroundColor(colors.primary)
                                                    }
                                                }
                                                Spacer()
                                                Image(systemName: "chevron.right")
                                                    .font(.caption.weight(.semibold))
                                                    .foregroundColor(colors.onSurfaceVariant)
                                            }
                                            .padding(12)
                                            .background(colors.surfaceContainer)
                                            .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                                            .overlay(
                                                RoundedRectangle(cornerRadius: 14, style: .continuous)
                                                    .stroke(colors.outlineVariant.opacity(0.55), lineWidth: 1)
                                            )
                                        }
                                        .buttonStyle(.plain)
                                    }
                                }
                            }
                        }
                        .padding(.horizontal, 16)
                        .padding(.bottom, 84)
                    }
                }

                // Floating Mauve FAB on Playlists tab (matches Android)
                if segment == 1 {
                    Button {
                        showCreatePlaylist = true
                    } label: {
                        Image(systemName: "plus")
                            .font(.title3.weight(.bold))
                            .foregroundColor(colors.onPrimary)
                            .frame(width: 56, height: 56)
                            .background(colors.primary)
                            .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                            .shadow(color: colors.primary.opacity(0.35), radius: 10, y: 4)
                    }
                    .padding(.trailing, 20)
                    .padding(.bottom, 18)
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
                            .foregroundColor(colors.onSurface)
                            .frame(maxWidth: .infinity, alignment: .leading)
                        TextEditor(text: $importCodeText)
                            .frame(minHeight: 140)
                            .padding(8)
                            .scrollContentBackground(.hidden)
                            .background(colors.surfaceLow)
                            .clipShape(RoundedRectangle(cornerRadius: 12))
                            .overlay(RoundedRectangle(cornerRadius: 12).stroke(colors.outlineVariant))
                        QuasarPrimaryButton(
                            colors: colors,
                            title: "Import",
                            icon: "square.and.arrow.down",
                            disabled: importCodeText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                        ) {
                            let raw = importCodeText
                            importCodeText = ""
                            showImportCodeSheet = false
                            if let pl = PlaylistShareCodec.shared.decode(rawInput: raw) {
                                Task { await downloader.importSharedPlaylist(pl) }
                            } else if let tr = PlaylistShareCodec.shared.decodeTrack(rawInput: raw) {
                                Task { _ = await downloader.importSingleSharedTrack(tr) }
                            }
                        }
                        Spacer()
                    }
                    .padding(18)
                    .background(colors.background.ignoresSafeArea())
                    .navigationTitle("Import Code")
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbar {
                        ToolbarItem(placement: .cancellationAction) {
                            Button("Close") { showImportCodeSheet = false }
                        }
                    }
                }
            }
            .sheet(item: Binding(
                get: { actionTrack.map { TrackBox(track: $0) } },
                set: { actionTrack = $0?.track }
            )) { box in
                TrackActionSheetView(
                    track: box.track,
                    colors: colors,
                    onShare: {
                        let t = box.track
                        actionTrack = nil
                        let res = PlaylistShareCodec.shared.encodeTrack(track: t, readPurl: { $0.sourceUrl })
                        shareText = PlaylistShareCodec.shared.formatTrackShareMessage(track: t, code: res.code)
                    },
                    onAddToPlaylist: {
                        let t = box.track
                        actionTrack = nil
                        trackForPlaylist = t
                    },
                    onDelete: {
                        let t = box.track
                        actionTrack = nil
                        library.deleteTrack(t)
                    }
                )
                .presentationDetents([.medium])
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

    private func trackRow(track: Track, isCurrent: Bool, colors: QuasarColors, onTap: @escaping () -> Void) -> some View {
        Button(action: onTap) {
            HStack(spacing: 12) {
                if isCurrent {
                    RoundedRectangle(cornerRadius: 2)
                        .fill(colors.primary)
                        .frame(width: 3.5, height: 34)
                }
                CompactTrackArtView(artworkPath: track.artworkPath, size: 48, cornerRadius: 8)
                VStack(alignment: .leading, spacing: 3) {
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
                Button {
                    actionTrack = track
                } label: {
                    Image(systemName: "ellipsis")
                        .font(.system(size: 14, weight: .semibold))
                        .foregroundColor(colors.onSurfaceVariant)
                        .frame(width: 30, height: 36)
                }
                .buttonStyle(.plain)
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 9)
            .background(isCurrent ? colors.primaryContainer.opacity(0.38) : colors.surfaceLow)
            .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .stroke(isCurrent ? colors.primary.opacity(0.45) : colors.outlineVariant.opacity(0.4), lineWidth: 1)
            )
        }
        .buttonStyle(.plain)
    }

    private func emptyLibraryState(colors: QuasarColors, icon: String, title: String, subtitle: String) -> some View {
        VStack(spacing: 10) {
            Image(systemName: icon)
                .font(.system(size: 38))
                .foregroundColor(colors.onSurfaceVariant.opacity(0.7))
            Text(title)
                .font(.headline)
                .foregroundColor(colors.onSurface)
            Text(subtitle)
                .font(.caption)
                .foregroundColor(colors.onSurfaceVariant)
                .multilineTextAlignment(.center)
                .padding(.horizontal, 24)
        }
        .padding(.top, 70)
    }
}

private struct TrackBox: Identifiable {
    let track: Track
    var id: String { track.id }
}

struct PlaylistDetailView: View {
    let playlist: Playlist
    let onBack: () -> Void
    var onJumpToPlaying: () -> Void = {}

    @EnvironmentObject var library: IosLibraryStore
    @EnvironmentObject var player: IosAudioPlayer
    @Environment(\.colorScheme) private var scheme
    @State private var shareText: String? = nil

    var body: some View {
        let colors = QuasarColors.forScheme(scheme)
        let currentPl = library.playlists.first(where: { $0.name == playlist.name }) ?? playlist
        let plTracks = library.tracksInPlaylist(currentPl)

        ZStack {
            colors.background.ignoresSafeArea()
            VStack(spacing: 12) {
                HStack(spacing: 10) {
                    Button(action: onBack) {
                        Image(systemName: "chevron.left")
                            .font(.system(size: 16, weight: .bold))
                            .foregroundColor(colors.onSurface)
                            .frame(width: 36, height: 36)
                            .background(colors.surfaceContainer)
                            .clipShape(RoundedRectangle(cornerRadius: 10))
                    }
                    Text(currentPl.name)
                        .font(.title3.weight(.bold))
                        .foregroundColor(colors.onSurface)
                        .lineLimit(1)
                    Spacer()
                }
                .padding(.horizontal, 16)
                .padding(.top, 10)

                ScrollView {
                    VStack(spacing: 12) {
                        QuasarCard(colors: colors) {
                            HStack(spacing: 14) {
                                CompactTrackArtView(artworkPath: plTracks.first?.artworkPath, size: 74, cornerRadius: 12)
                                VStack(alignment: .leading, spacing: 4) {
                                    Text(currentPl.name).font(.headline).foregroundColor(colors.onSurface)
                                    if let author = currentPl.author, !author.isEmpty {
                                        Text("by \(author)").font(.caption).foregroundColor(colors.primary)
                                    }
                                    Text("\(plTracks.count) songs • \(formatTotalDurationMs(plTracks.reduce(0) { $0 + $1.durationMs }))")
                                        .font(.caption)
                                        .foregroundColor(colors.onSurfaceVariant)
                                }
                                Spacer()
                            }

                            HStack(spacing: 10) {
                                QuasarPrimaryButton(colors: colors, title: "Play", icon: "play.fill", disabled: plTracks.isEmpty) {
                                    player.playTracks(plTracks, startIndex: 0, playlistName: currentPl.name)
                                }
                                QuasarTonalButton(colors: colors, title: "Share", icon: "square.and.arrow.up", disabled: plTracks.isEmpty) {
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
                                }
                            }
                        }

                        LazyVStack(spacing: 8) {
                            ForEach(Array(plTracks.enumerated()), id: \.element.id) { idx, track in
                                let isCurrent = player.currentTrack?.id == track.id
                                Button {
                                    if isCurrent {
                                        onJumpToPlaying()
                                    } else {
                                        player.playTracks(plTracks, startIndex: idx, playlistName: currentPl.name)
                                    }
                                } label: {
                                    HStack(spacing: 12) {
                                        CompactTrackArtView(artworkPath: track.artworkPath, size: 46, cornerRadius: 8)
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
                                    .padding(10)
                                    .background(isCurrent ? colors.primaryContainer.opacity(0.35) : colors.surfaceLow)
                                    .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                                }
                                .buttonStyle(.plain)
                            }
                        }
                    }
                    .padding(.horizontal, 16)
                    .padding(.bottom, 24)
                }
            }
        }
        .sheet(isPresented: Binding(get: { shareText != nil }, set: { if !$0 { shareText = nil } })) {
            if let text = shareText { ShareSheet(items: [text]) }
        }
    }
}
