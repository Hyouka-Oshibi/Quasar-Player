import SwiftUI
import QuasarShared

enum QuasarTab: Int, CaseIterable {
    case library = 0
    case search = 1
    case playing = 2
    case sync = 3
    case settings = 4
}

@main
struct QuasarPlayerApp: App {
    @StateObject private var settings: IosSettingsStore
    @StateObject private var library: IosLibraryStore
    @StateObject private var player: IosAudioPlayer
    @StateObject private var downloader: IosDownloader
    @StateObject private var sync: IosSyncController

    @Environment(\.scenePhase) private var scenePhase

    init() {
        let s = IosSettingsStore()
        let l = IosLibraryStore()
        let p = IosAudioPlayer(settings: s)
        let d = IosDownloader(library: l)
        let sy = IosSyncController(settings: s, player: p, library: l)
        _settings = StateObject(wrappedValue: s)
        _library = StateObject(wrappedValue: l)
        _player = StateObject(wrappedValue: p)
        _downloader = StateObject(wrappedValue: d)
        _sync = StateObject(wrappedValue: sy)
    }

    var body: some Scene {
        WindowGroup {
            QuasarRootView()
                .environmentObject(settings)
                .environmentObject(library)
                .environmentObject(player)
                .environmentObject(downloader)
                .environmentObject(sync)
                .preferredColorScheme(settings.preferredColorScheme)
                .task {
                    await library.rescan()
                }
                .onChange(of: scenePhase) { newPhase in
                    let active = (newPhase == .active)
                    player.isForeground = active
                    if active {
                        player.syncPositionNow()
                    }
                }
        }
    }
}

struct QuasarRootView: View {
    @EnvironmentObject var player: IosAudioPlayer
    @EnvironmentObject var sync: IosSyncController
    @Environment(\.colorScheme) private var scheme

    @State private var selectedTab: QuasarTab = .library

    var body: some View {
        let colors = QuasarColors.forScheme(scheme)

        VStack(spacing: 0) {
            ZStack {
                colors.background.ignoresSafeArea()
                switch selectedTab {
                case .library:
                    LibraryView(onJumpToPlaying: { selectedTab = .playing })
                case .search:
                    SearchView(onJumpToPlaying: { selectedTab = .playing })
                case .playing:
                    PlayingView(onJumpToLibrary: { selectedTab = .library })
                case .sync:
                    SyncView()
                case .settings:
                    SettingsView()
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)

            // Custom Material 3 Cosmic OLED / Starlight Bottom Navigation Bar (matches Android 1:1)
            QuasarBottomNavBar(
                colors: colors,
                selectedTab: $selectedTab,
                isPlaying: player.isPlaying,
                inviteCount: sync.incomingInvites.count
            )
        }
        .background(colors.background.ignoresSafeArea())
    }
}

private struct QuasarBottomNavBar: View {
    let colors: QuasarColors
    @Binding var selectedTab: QuasarTab
    let isPlaying: Bool
    let inviteCount: Int

    var body: some View {
        VStack(spacing: 0) {
            Rectangle()
                .fill(colors.outlineVariant.opacity(0.45))
                .frame(height: 0.75)

            HStack(spacing: 0) {
                navItem(tab: .library, label: "Library", icon: "folder.fill", badge: 0)
                navItem(tab: .search, label: "Search", icon: "magnifyingglass", badge: 0)
                navItem(
                    tab: .playing,
                    label: isPlaying ? "Playing" : "Pausing",
                    icon: isPlaying ? "play.fill" : "pause.fill",
                    badge: 0
                )
                navItem(tab: .sync, label: "Sync", icon: "wifi", badge: inviteCount)
                navItem(tab: .settings, label: "Settings", icon: "gearshape.fill", badge: 0)
            }
            .padding(.top, 8)
            .padding(.bottom, 6)
            .padding(.horizontal, 6)
            .background(colors.surfaceLow.ignoresSafeArea(edges: .bottom))
        }
    }

    @ViewBuilder
    private func navItem(tab: QuasarTab, label: String, icon: String, badge: Int) -> some View {
        let isSelected = selectedTab == tab
        Button {
            selectedTab = tab
        } label: {
            VStack(spacing: 4) {
                ZStack(alignment: .topTrailing) {
                    ZStack {
                        if isSelected {
                            Capsule()
                                .fill(colors.primaryContainer)
                                .frame(width: 56, height: 30)
                        }
                        Image(systemName: icon)
                            .font(.system(size: 16, weight: isSelected ? .bold : .medium))
                            .foregroundColor(isSelected ? colors.onPrimaryContainer : colors.onSurfaceVariant)
                    }
                    .frame(width: 56, height: 30)

                    if badge > 0 {
                        Text("\(min(badge, 9))")
                            .font(.system(size: 10, weight: .bold))
                            .foregroundColor(colors.onPrimary)
                            .frame(width: 16, height: 16)
                            .background(colors.primary)
                            .clipShape(Circle())
                            .offset(x: 2, y: -4)
                    }
                }
                Text(label)
                    .font(.system(size: 11, weight: isSelected ? .semibold : .medium))
                    .foregroundColor(isSelected ? colors.primary : colors.onSurfaceVariant)
                    .lineLimit(1)
            }
            .frame(maxWidth: .infinity)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }
}
