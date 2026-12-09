import SwiftUI
import QuasarShared

struct PlayingView: View {
    @EnvironmentObject var player: IosAudioPlayer
    @EnvironmentObject var library: IosLibraryStore
    @EnvironmentObject var settings: IosSettingsStore
    @Environment(\.colorScheme) private var scheme

    @State private var isSeeking = false
    @State private var seekValue: Double = 0
    @State private var showShareSheet = false
    @State private var shareText: String = ""
    @State private var showAddToPlaylist = false

    var body: some View {
        let colors = QuasarColors.forScheme(scheme)
        let track = player.currentTrack
        let duration = Double(max(player.durationMs, track?.durationMs ?? 1))
        let livePos = Double(player.currentPositionMs)
        let displayedPos = isSeeking ? seekValue : livePos

        GeometryReader { geo in
            let maxArtH = min(340, max(170, geo.size.height * 0.42))
            let maxArtW = settings.artworkAspectMode == .adaptive
                ? min(geo.size.width - 36, 460)
                : min(geo.size.width - 48, maxArtH)

            ZStack {
                colors.background.ignoresSafeArea()
                RadialGradient(
                    colors: [
                        colors.primary.opacity(player.isPlaying ? (colors.isDark ? 0.22 : 0.12) : (colors.isDark ? 0.12 : 0.06)),
                        Color.clear
                    ],
                    center: UnitPoint(x: 0.5, y: 0.36),
                    startRadius: 20,
                    endRadius: max(geo.size.width, geo.size.height) * 0.65
                )
                .ignoresSafeArea()

                VStack(spacing: 16) {
                    // Header
                    VStack(spacing: 4) {
                        HStack(spacing: 6) {
                            Circle()
                                .fill(player.isPlaying ? colors.primary : colors.onSurfaceVariant.opacity(0.4))
                                .frame(width: 7, height: 7)
                            Text(player.isPlaying ? "NOW PLAYING" : "PAUSED")
                                .font(.caption2.weight(.semibold))
                                .foregroundColor(colors.onSurfaceVariant)
                        }
                        if let plName = player.activePlaylistName, !plName.isEmpty {
                            Text(plName)
                                .font(.caption.weight(.semibold))
                                .foregroundColor(colors.primary)
                                .padding(.horizontal, 12)
                                .padding(.vertical, 4)
                                .background(colors.primaryContainer.opacity(0.75))
                                .clipShape(Capsule())
                        }
                    }
                    .padding(.top, 8)

                    Spacer(minLength: 4)

                    // Adaptive vertical/square/horizontal artwork (foreground-only gated)
                    AdaptiveHeroArtView(
                        artworkPath: track?.artworkPath,
                        aspectMode: settings.artworkAspectMode,
                        maxWidth: maxArtW,
                        maxHeight: maxArtH
                    )
                    .contextMenu {
                        if let t = track {
                            Button {
                                let encoded = PlaylistShareCodec.shared.encodeTrack(track: t, readPurl: { $0.sourceUrl })
                                shareText = PlaylistShareCodec.shared.formatTrackShareMessage(track: t, code: encoded.code)
                                showShareSheet = true
                            } label: {
                                Label("Share Song", systemImage: "square.and.arrow.up")
                            }
                            Button {
                                UIPasteboard.general.string = t.title
                            } label: {
                                Label("Copy Name", systemImage: "doc.on.doc")
                            }
                            Button {
                                showAddToPlaylist = true
                            } label: {
                                Label("Add to Playlist", systemImage: "text.badge.plus")
                            }
                            Button(role: .destructive) {
                                library.deleteTrack(t)
                                player.skipToNext()
                            } label: {
                                Label("Delete Track", systemImage: "trash")
                            }
                        }
                    }

                    // Track info
                    VStack(spacing: 4) {
                        Text(track?.title ?? "Nothing Playing")
                            .font(.title3.weight(.bold))
                            .foregroundColor(colors.onSurface)
                            .lineLimit(2)
                            .multilineTextAlignment(.center)
                        Text(track?.artist ?? "Pick a song from Library or Search")
                            .font(.subheadline)
                            .foregroundColor(colors.onSurfaceVariant)
                            .lineLimit(1)
                    }
                    .padding(.horizontal, 24)

                    Spacer(minLength: 4)

                    // Scrubber & Transport Deck
                    VStack(spacing: 12) {
                        VStack(spacing: 4) {
                            Slider(
                                value: Binding(
                                    get: { min(max(0, displayedPos), max(duration, 1)) },
                                    set: { newVal in
                                        isSeeking = true
                                        seekValue = newVal
                                    }
                                ),
                                in: 0...max(duration, 1),
                                onEditingChanged: { editing in
                                    if !editing {
                                        player.seekTo(ms: Int64(seekValue))
                                        isSeeking = false
                                    }
                                }
                            )
                            .tint(colors.primary)
                            .disabled(track == nil)

                            HStack {
                                Text(formatDurationMs(Int64(displayedPos)))
                                Spacer()
                                Text(formatDurationMs(Int64(duration)))
                            }
                            .font(.caption.monospacedDigit())
                            .foregroundColor(colors.onSurfaceVariant)
                        }

                        HStack(spacing: 22) {
                            Button { player.toggleShuffle() } label: {
                                Image(systemName: "shuffle")
                                    .font(.title3)
                                    .foregroundColor(player.shuffleEnabled ? colors.primary : colors.onSurfaceVariant)
                            }

                            Button { player.skipToPrevious() } label: {
                                Image(systemName: "backward.end.fill")
                                    .font(.title2)
                                    .foregroundColor(colors.onSurface)
                            }

                            Button { player.togglePlayPause() } label: {
                                Image(systemName: player.isPlaying ? "pause.fill" : "play.fill")
                                    .font(.title.weight(.semibold))
                                    .foregroundColor(colors.onPrimary)
                                    .frame(width: 64, height: 64)
                                    .background(colors.primary)
                                    .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
                            }

                            Button { player.skipToNext() } label: {
                                Image(systemName: "forward.end.fill")
                                    .font(.title2)
                                    .foregroundColor(colors.onSurface)
                            }

                            Button { player.cycleRepeatMode() } label: {
                                Image(systemName: player.repeatMode == 1 ? "repeat.1" : "repeat")
                                    .font(.title3)
                                    .foregroundColor(player.repeatMode > 0 ? colors.primary : colors.onSurfaceVariant)
                            }
                        }
                    }
                    .padding(18)
                    .background(colors.surfaceLow.opacity(colors.isDark ? 0.80 : 0.95))
                    .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                    .overlay(
                        RoundedRectangle(cornerRadius: 16, style: .continuous)
                            .stroke(colors.outlineVariant.opacity(0.6), lineWidth: 1)
                    )
                    .padding(.horizontal, 18)
                    .padding(.bottom, 16)
                }
            }
        }
        .sheet(isPresented: $showShareSheet) {
            ShareSheet(items: [shareText])
        }
        .sheet(isPresented: $showAddToPlaylist) {
            if let track = player.currentTrack {
                AddTrackToPlaylistSheet(track: track)
            }
        }
    }
}

struct AddTrackToPlaylistSheet: View {
    let track: Track
    @EnvironmentObject var library: IosLibraryStore
    @Environment(\.dismiss) private var dismiss
    @State private var newName = ""

    var body: some View {
        NavigationStack {
            List {
                Section("New Playlist") {
                    HStack {
                        TextField("Playlist name", text: $newName)
                        Button("Create") {
                            let clean = newName.trimmingCharacters(in: .whitespacesAndNewlines)
                            guard !clean.isEmpty else { return }
                            library.createPlaylist(name: clean, trackIds: [track.id])
                            dismiss()
                        }
                        .disabled(newName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    }
                }
                Section("Existing Playlists") {
                    ForEach(library.playlists, id: \.name) { pl in
                        Button {
                            library.addTracks([track], toPlaylist: pl)
                            dismiss()
                        } label: {
                            HStack {
                                Text(pl.name)
                                Spacer()
                                Text("\(library.playlistTrackIds(pl).count) songs")
                                    .foregroundColor(.secondary)
                            }
                        }
                    }
                }
            }
            .navigationTitle("Add to Playlist")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Close") { dismiss() }
                }
            }
        }
    }
}
