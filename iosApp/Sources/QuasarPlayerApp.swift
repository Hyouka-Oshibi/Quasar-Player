import SwiftUI
import QuasarShared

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

    @State private var selectedTab = 0

    var body: some View {
        let colors = QuasarColors.forScheme(scheme)

        TabView(selection: $selectedTab) {
            LibraryView()
                .tabItem {
                    Label("Library", systemImage: "folder.fill")
                }
                .tag(0)

            SearchView()
                .tabItem {
                    Label("Search", systemImage: "magnifyingglass")
                }
                .tag(1)

            PlayingView()
                .tabItem {
                    Label(player.isPlaying ? "Playing" : "Pausing", systemImage: player.isPlaying ? "play.circle.fill" : "pause.circle.fill")
                }
                .tag(2)

            SyncView()
                .tabItem {
                    Label("Sync", systemImage: "wifi")
                }
                .badge(sync.incomingInvites.count)
                .tag(3)

            SettingsView()
                .tabItem {
                    Label("Settings", systemImage: "gearshape.fill")
                }
                .tag(4)
        }
        .tint(colors.primary)
    }
}
