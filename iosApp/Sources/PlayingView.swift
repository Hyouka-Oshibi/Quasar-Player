import SwiftUI
import QuasarShared

struct PlayingView: View {
    var onJumpToLibrary: () -> Void = {}

    @EnvironmentObject var player: IosAudioPlayer
    @EnvironmentObject var library: IosLibraryStore
    @EnvironmentObject var settings: IosSettingsStore
    @Environment(\.colorScheme) private var scheme

    @State private var isSeeking = false
    @State private var seekValue: Double = 0
    @State private var showTrackSheet = false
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
            let maxArtH = min(340, max(180, geo.size.height * 0.44))
            let maxArtW = settings.artworkAspectMode == .adaptive
                ? min(geo.size.width - 36, 460)
                : min(geo.size.width - 48, maxArtH)

            ZStack {
                colors.background.ignoresSafeArea()
                RadialGradient(
                    colors: [
                        colors.primary.opacity(player.isPlaying ? (colors.isDark ? 0.22 : 0.12) : (colors.isDark ? 0.12 : 0.06)),
                        colors.primary.opacity(player.isPlaying ? (colors.isDark ? 0.07 : 0.04) : 0.02),
                        Color.clear
                    ],
                    center: UnitPoint(x: 0.5, y: 0.36),
                    startRadius: 16,
                    endRadius: max(geo.size.width, geo.size.height) * 0.65
                )
                .ignoresSafeArea()

                VStack(spacing: 0) {
                    // Header matching Android PlayingScreen
                    ZStack {
                        VStack(spacing: 4) {
                            Text("Now Playing")
                                .font(.subheadline.weight(.semibold))
                                .foregroundColor(colors.onSurfaceVariant)
                            if let plName = player.activePlaylistName, !plName.isEmpty {
                                Text("(\(plName))")
                                    .font(.caption.weight(.semibold))
                                    .foregroundColor(colors.primary)
                                    .lineLimit(1)
                            }
                        }
                        if track != nil {
                            HStack {
                                Spacer()
                                Button { showTrackSheet = true } label: {
                                    Image(systemName: "ellipsis")
                                        .font(.system(size: 16, weight: .semibold))
                                        .foregroundColor(colors.onSurfaceVariant)
                                        .frame(width: 36, height: 36)
                                }
                            }
                        }
                    }
                    .padding(.horizontal, 20)
                    .padding(.top, 12)

                    Spacer(minLength: 10)

                    // Adaptive Hero Artwork (vertical / square / horizontal + foreground-only gated)
                    AdaptiveHeroArtView(
                        artworkPath: track?.artworkPath,
                        aspectMode: settings.artworkAspectMode,
                        maxWidth: maxArtW,
                        maxHeight: maxArtH
                    )
                    .onLongPressGesture {
                        if track != nil { showTrackSheet = true }
                    }

                    Spacer(minLength: 14)

                    // Title & Artist
                    VStack(spacing: 5) {
                        Text(track?.title ?? "No Track Selected")
                            .font(.title3.weight(.bold))
                            .foregroundColor(colors.onSurface)
                            .lineLimit(2)
                            .multilineTextAlignment(.center)
                        Text(track?.artist ?? "Unknown Artist")
                            .font(.subheadline)
                            .foregroundColor(colors.onSurfaceVariant)
                            .lineLimit(1)
                    }
                    .padding(.horizontal, 24)
                    .onLongPressGesture {
                        if track != nil { showTrackSheet = true }
                    }

                    Spacer(minLength: 12)

                    // Seekbar + Timestamps + 5-button Transport Row (matches Android PlayingScreen)
                    VStack(spacing: 14) {
                        VStack(spacing: 2) {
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

                        HStack(spacing: 0) {
                            Button { player.toggleShuffle() } label: {
                                Image(systemName: "shuffle")
                                    .font(.system(size: 19, weight: .semibold))
                                    .foregroundColor(player.shuffleEnabled ? colors.primary : colors.onSurfaceVariant)
                                    .frame(width: 44, height: 44)
                            }
                            .frame(maxWidth: .infinity)

                            Button { player.skipToPrevious() } label: {
                                Image(systemName: "backward.end.fill")
                                    .font(.system(size: 24))
                                    .foregroundColor(colors.onSurface)
                                    .frame(width: 48, height: 48)
                            }
                            .frame(maxWidth: .infinity)

                            Button { player.togglePlayPause() } label: {
                                Image(systemName: player.isPlaying ? "pause.fill" : "play.fill")
                                    .font(.system(size: 26, weight: .semibold))
                                    .foregroundColor(colors.onPrimary)
                                    .frame(width: 64, height: 64)
                                    .background(colors.primary)
                                    .clipShape(Circle())
                                    .shadow(color: colors.primary.opacity(0.35), radius: 12, y: 4)
                            }
                            .frame(maxWidth: .infinity)

                            Button { player.skipToNext() } label: {
                                Image(systemName: "forward.end.fill")
                                    .font(.system(size: 24))
                                    .foregroundColor(colors.onSurface)
                                    .frame(width: 48, height: 48)
                            }
                            .frame(maxWidth: .infinity)

                            Button { player.cycleRepeatMode() } label: {
                                Image(systemName: player.repeatMode == 1 ? "repeat.1" : "repeat")
                                    .font(.system(size: 19, weight: .semibold))
                                    .foregroundColor(player.repeatMode > 0 ? colors.primary : colors.onSurfaceVariant)
                                    .frame(width: 44, height: 44)
                            }
                            .frame(maxWidth: .infinity)
                        }
                    }
                    .padding(.horizontal, 22)
                    .padding(.bottom, 18)
                }
            }
        }
        .sheet(isPresented: $showTrackSheet) {
            if let t = player.currentTrack {
                TrackActionSheetView(
                    track: t,
                    colors: colors,
                    onShowInLibrary: {
                        showTrackSheet = false
                        onJumpToLibrary()
                    },
                    onShare: {
                        showTrackSheet = false
                        let res = PlaylistShareCodec.shared.encodeTrack(track: t, readPurl: { $0.sourceUrl })
                        shareText = PlaylistShareCodec.shared.formatTrackShareMessage(track: t, code: res.code)
                        showShareSheet = true
                    },
                    onAddToPlaylist: {
                        showTrackSheet = false
                        showAddToPlaylist = true
                    },
                    onDelete: {
                        showTrackSheet = false
                        library.deleteTrack(t)
                        player.skipToNext()
                    }
                )
                .presentationDetents([.medium])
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

struct TrackActionSheetView: View {
    let track: Track
    let colors: QuasarColors
    var onShowInLibrary: (() -> Void)? = nil
    let onShare: () -> Void
    let onAddToPlaylist: () -> Void
    let onDelete: () -> Void

    @Environment(\.dismiss) private var dismiss

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 12) {
                CompactTrackArtView(artworkPath: track.artworkPath, size: 46, cornerRadius: 10)
                VStack(alignment: .leading, spacing: 2) {
                    Text(track.title).font(.headline).foregroundColor(colors.onSurface).lineLimit(1)
                    Text(track.artist ?? "Unknown Artist").font(.caption).foregroundColor(colors.onSurfaceVariant).lineLimit(1)
                }
                Spacer()
            }
            .padding(.bottom, 10)

            if let onShowInLibrary {
                sheetRow(icon: "folder.fill", title: "Show in Library", tint: colors.primary, action: onShowInLibrary)
            }
            sheetRow(icon: "square.and.arrow.up", title: "Share Song", tint: colors.onSurface, action: onShare)
            sheetRow(icon: "doc.on.doc", title: "Copy Name", tint: colors.onSurface) {
                UIPasteboard.general.string = track.title
                dismiss()
            }
            sheetRow(icon: "text.badge.plus", title: "Add to Playlist", tint: colors.onSurface, action: onAddToPlaylist)
            sheetRow(icon: "trash.fill", title: "Delete Track", tint: colors.error, action: onDelete)

            Spacer()
        }
        .padding(20)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .background(colors.surfaceLow.ignoresSafeArea())
    }

    private func sheetRow(icon: String, title: String, tint: Color, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 14) {
                Image(systemName: icon)
                    .font(.system(size: 16, weight: .semibold))
                    .foregroundColor(tint)
                    .frame(width: 24)
                Text(title)
                    .font(.subheadline.weight(.medium))
                    .foregroundColor(tint)
                Spacer()
            }
            .padding(.vertical, 12)
            .padding(.horizontal, 12)
            .background(colors.surfaceContainer.opacity(0.7))
            .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
        }
        .buttonStyle(.plain)
    }
}

struct AddTrackToPlaylistSheet: View {
    let track: Track
    @EnvironmentObject var library: IosLibraryStore
    @Environment(\.colorScheme) private var scheme
    @Environment(\.dismiss) private var dismiss
    @State private var newName = ""

    var body: some View {
        let colors = QuasarColors.forScheme(scheme)
        NavigationStack {
            ScrollView {
                VStack(spacing: 14) {
                    QuasarCard(colors: colors) {
                        Text("New Playlist").font(.subheadline.weight(.semibold)).foregroundColor(colors.onSurface)
                        HStack(spacing: 10) {
                            TextField("Playlist name", text: $newName)
                                .padding(10)
                                .background(colors.surfaceLow)
                                .clipShape(RoundedRectangle(cornerRadius: 10))
                            Button("Create") {
                                let clean = newName.trimmingCharacters(in: .whitespacesAndNewlines)
                                guard !clean.isEmpty else { return }
                                library.createPlaylist(name: clean, trackIds: [track.id])
                                dismiss()
                            }
                            .font(.subheadline.weight(.semibold))
                            .foregroundColor(colors.onPrimary)
                            .padding(.horizontal, 14)
                            .frame(height: 38)
                            .background(colors.primary)
                            .clipShape(RoundedRectangle(cornerRadius: 10))
                            .disabled(newName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                        }
                    }

                    if !library.playlists.isEmpty {
                        QuasarCard(colors: colors) {
                            Text("Existing Playlists").font(.subheadline.weight(.semibold)).foregroundColor(colors.onSurface)
                            ForEach(library.playlists, id: \.name) { pl in
                                Button {
                                    library.addTracks([track], toPlaylist: pl)
                                    dismiss()
                                } label: {
                                    HStack {
                                        Text(pl.name).foregroundColor(colors.onSurface)
                                        Spacer()
                                        Text("\(library.playlistTrackIds(pl).count) songs")
                                            .font(.caption)
                                            .foregroundColor(colors.onSurfaceVariant)
                                    }
                                    .padding(.vertical, 8)
                                }
                                .buttonStyle(.plain)
                            }
                        }
                    }
                }
                .padding(16)
            }
            .background(colors.background.ignoresSafeArea())
            .navigationTitle("Add to Playlist")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Close") { dismiss() }
                }
            }
        }
    }
}
