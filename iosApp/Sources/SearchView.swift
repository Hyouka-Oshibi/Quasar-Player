import SwiftUI
import QuasarShared

struct SearchView: View {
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

        NavigationStack {
            ZStack {
                colors.background.ignoresSafeArea()
                VStack(spacing: 10) {
                    Picker("Source", selection: $selectedSource) {
                        Text("YouTube").tag(SourceType.youtube)
                        Text("SoundCloud").tag(SourceType.soundcloud)
                    }
                    .pickerStyle(.segmented)
                    .padding(.horizontal, 16)

                    // Active downloads queue
                    if !downloader.activeDownloads.isEmpty {
                        VStack(spacing: 8) {
                            ForEach(downloader.activeDownloads) { task in
                                HStack(spacing: 10) {
                                    VStack(alignment: .leading, spacing: 4) {
                                        Text(task.title).font(.caption.weight(.semibold)).lineLimit(1)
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
                                .padding(10)
                                .background(colors.surfaceContainer)
                                .clipShape(RoundedRectangle(cornerRadius: 12))
                            }
                        }
                        .padding(.horizontal, 16)
                    }

                    if let err = errorMessage {
                        Text(err)
                            .font(.caption)
                            .foregroundColor(colors.error)
                            .padding(.horizontal, 16)
                    }

                    if isSearching {
                        Spacer()
                        ProgressView("Searching via yt-dlp...")
                        Spacer()
                    } else if results.isEmpty {
                        Spacer()
                        VStack(spacing: 8) {
                            Image(systemName: "magnifyingglass")
                                .font(.largeTitle)
                                .foregroundColor(colors.onSurfaceVariant)
                            Text("Search YouTube or SoundCloud, or paste a URL")
                                .font(.subheadline)
                                .foregroundColor(colors.onSurfaceVariant)
                                .multilineTextAlignment(.center)
                                .padding(.horizontal, 32)
                        }
                        Spacer()
                    } else {
                        List(results, id: \.id) { res in
                            HStack(spacing: 12) {
                                AsyncImage(url: res.thumbnailUrl.flatMap(URL.init)) { phase in
                                    if let img = phase.image {
                                        img.resizable().scaledToFill()
                                    } else {
                                        colors.surfaceVariant
                                    }
                                }
                                .frame(width: 50, height: 50)
                                .clipShape(RoundedRectangle(cornerRadius: 8))

                                VStack(alignment: .leading, spacing: 2) {
                                    Text(res.title)
                                        .font(.subheadline.weight(.medium))
                                        .foregroundColor(colors.onSurface)
                                        .lineLimit(2)
                                    HStack(spacing: 6) {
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
                                        .font(.title2)
                                        .foregroundColor(colors.primary)
                                }
                                .buttonStyle(.borderless)
                            }
                            .listRowBackground(colors.surfaceLow)
                        }
                        .listStyle(.plain)
                        .scrollContentBackground(.hidden)
                    }
                }
            }
            .navigationTitle("Search")
            .searchable(text: $query, prompt: "Song, artist, or YouTube/SoundCloud URL")
            .onSubmit(of: .search) {
                runSearch()
            }
        }
    }

    private func runSearch() {
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !q.isEmpty else { return }

        // Smart share-code paste detection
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
