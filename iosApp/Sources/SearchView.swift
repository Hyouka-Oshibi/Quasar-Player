import SwiftUI
import QuasarShared

struct SearchView: View {
    var onJumpToPlaying: () -> Void = {}

    @EnvironmentObject var downloader: IosDownloader
    @EnvironmentObject var player: IosAudioPlayer
    @Environment(\.colorScheme) private var scheme

    @State private var query = ""
    @State private var selectedSource: SourceType = .youtube
    @State private var results: [SearchResult] = []
    @State private var isSearching = false
    @State private var errorMessage: String? = nil

    var body: some View {
        let colors = QuasarColors.forScheme(scheme)

        ZStack {
            colors.background.ignoresSafeArea()
            VStack(spacing: 12) {
                HStack {
                    Text("Search")
                        .font(.title2.weight(.bold))
                        .foregroundColor(colors.onSurface)
                    Spacer()
                }
                .padding(.horizontal, 16)
                .padding(.top, 10)

                QuasarSearchField(
                    colors: colors,
                    placeholder: "Search song, paste URL, or QPL/QTR code...",
                    text: $query,
                    onSubmit: runSearch
                )
                .padding(.horizontal, 16)

                HStack(spacing: 10) {
                    QuasarChipButton(
                        colors: colors,
                        title: "YouTube",
                        icon: "play.rectangle.fill",
                        selected: selectedSource == .youtube,
                        fullWidth: true
                    ) { selectedSource = .youtube }

                    QuasarChipButton(
                        colors: colors,
                        title: "SoundCloud",
                        icon: "cloud.fill",
                        selected: selectedSource == .soundcloud,
                        fullWidth: true
                    ) { selectedSource = .soundcloud }
                }
                .padding(.horizontal, 16)

                if !downloader.activeDownloads.isEmpty {
                    VStack(spacing: 8) {
                        ForEach(downloader.activeDownloads) { task in
                            QuasarCard(colors: colors, padding: 12, cornerRadius: 12) {
                                HStack(spacing: 10) {
                                    VStack(alignment: .leading, spacing: 4) {
                                        Text(task.title)
                                            .font(.caption.weight(.semibold))
                                            .foregroundColor(colors.onSurface)
                                            .lineLimit(1)
                                        ProgressView(value: task.progress)
                                            .tint(task.isFailed ? colors.error : colors.primary)
                                        Text(task.status)
                                            .font(.caption2)
                                            .foregroundColor(task.isFailed ? colors.error : colors.onSurfaceVariant)
                                    }
                                    Button {
                                        downloader.cancelDownload(id: task.id)
                                    } label: {
                                        Image(systemName: "xmark.circle.fill")
                                            .foregroundColor(colors.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                    .padding(.horizontal, 16)
                }

                if let err = errorMessage {
                    QuasarCard(colors: colors, padding: 12, cornerRadius: 12, fill: colors.errorContainer) {
                        Text(err).font(.caption).foregroundColor(colors.onErrorContainer)
                    }
                    .padding(.horizontal, 16)
                }

                if isSearching {
                    Spacer()
                    ProgressView("Searching via yt-dlp...")
                        .tint(colors.primary)
                        .foregroundColor(colors.onSurfaceVariant)
                    Spacer()
                } else if results.isEmpty {
                    Spacer()
                    VStack(spacing: 10) {
                        Image(systemName: "magnifyingglass")
                            .font(.system(size: 38))
                            .foregroundColor(colors.onSurfaceVariant.opacity(0.7))
                        Text("Search Online")
                            .font(.headline)
                            .foregroundColor(colors.onSurface)
                        Text("Find tracks on YouTube or SoundCloud, or paste a direct link / Quasar share code.")
                            .font(.caption)
                            .foregroundColor(colors.onSurfaceVariant)
                            .multilineTextAlignment(.center)
                            .padding(.horizontal, 36)
                    }
                    Spacer()
                } else {
                    ScrollView {
                        LazyVStack(spacing: 8) {
                            ForEach(results, id: \.id) { res in
                                HStack(spacing: 12) {
                                    AsyncImage(url: res.thumbnailUrl.flatMap(URL.init)) { phase in
                                        if let img = phase.image {
                                            img.resizable().scaledToFill()
                                        } else {
                                            colors.surfaceVariant
                                        }
                                    }
                                    .frame(width: 52, height: 52)
                                    .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))

                                    VStack(alignment: .leading, spacing: 3) {
                                        Text(res.title)
                                            .font(.subheadline.weight(.medium))
                                            .foregroundColor(colors.onSurface)
                                            .lineLimit(2)
                                        HStack(spacing: 5) {
                                            Text(res.uploader ?? "Unknown")
                                            if res.durationMs > 0 {
                                                Text("• \(formatDurationMs(res.durationMs))")
                                            }
                                        }
                                        .font(.caption)
                                        .foregroundColor(colors.onSurfaceVariant)
                                        .lineLimit(1)
                                    }

                                    Spacer()

                                    Button {
                                        Task { _ = await downloader.download(result: res) }
                                    } label: {
                                        Image(systemName: "arrow.down.circle.fill")
                                            .font(.system(size: 26))
                                            .foregroundColor(colors.primary)
                                    }
                                    .buttonStyle(.plain)
                                }
                                .padding(10)
                                .background(colors.surfaceLow)
                                .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                                .overlay(
                                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                                        .stroke(colors.outlineVariant.opacity(0.45), lineWidth: 1)
                                )
                            }
                        }
                        .padding(.horizontal, 16)
                        .padding(.bottom, 20)
                    }
                }
            }
        }
    }

    private func runSearch() {
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !q.isEmpty else { return }

        if let pl = PlaylistShareCodec.shared.decode(rawInput: q) {
            query = ""
            Task { await downloader.importSharedPlaylist(pl) }
            return
        }
        if let tr = PlaylistShareCodec.shared.decodeTrack(rawInput: q) {
            query = ""
            Task {
                if let track = await downloader.importSingleSharedTrack(tr) {
                    player.playTracks([track], startIndex: 0)
                    onJumpToPlaying()
                }
            }
            return
        }

        isSearching = true
        errorMessage = nil
        Task {
            do {
                let found = try await downloader.search(query: q, source: selectedSource)
                results = found
            } catch {
                errorMessage = error.localizedDescription
            }
            isSearching = false
        }
    }
}
