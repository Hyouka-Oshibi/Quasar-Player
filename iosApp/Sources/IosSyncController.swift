import Foundation
import QuasarIosUI

@MainActor
final class IosSyncController: ObservableObject {
    @Published var identity: SyncIdentity
    @Published var peers: [SyncPeer] = []
    @Published var incomingInvites: [SyncGroupInvite] = []
    @Published var localIp: String = "127.0.0.1"
    @Published var isRunning: Bool = false
    @Published var statusMessage: String? = nil

    private var facade: IosSyncFacade?
    private let settings: IosSettingsStore
    private let player: IosAudioPlayer
    private let library: IosLibraryStore

    init(settings: IosSettingsStore, player: IosAudioPlayer, library: IosLibraryStore) {
        self.settings = settings
        self.player = player
        self.library = library
        let initial = settings.loadOrCreateSyncIdentity()
        self.identity = initial

        let bridge = BridgeImpl(settings: settings, player: player, library: library)
        let syncFacade = IosSyncFacade(initialIdentity: initial, bridge: bridge)
        self.facade = syncFacade
        syncFacade.start(
            onIdentity: { [weak self] id in Task { @MainActor in self?.identity = id } },
            onPeers: { [weak self] list in Task { @MainActor in self?.peers = list } },
            onInvites: { [weak self] list in Task { @MainActor in self?.incomingInvites = list } },
            onLocalIp: { [weak self] ip in Task { @MainActor in self?.localIp = ip } },
            onRunning: { [weak self] run in Task { @MainActor in self?.isRunning = run.boolValue } }
        )
    }

    func scanNow() { facade?.scanNow() }
    func updateDeviceName(_ name: String) { facade?.updateDeviceName(name: name) }
    func createGroup(_ name: String) { facade?.createGroup(name: name) }
    func renameGroup(_ name: String) { facade?.renameGroup(name: name) }
    func leaveGroup() { facade?.leaveGroup() }
    func declineInvite(_ invite: SyncGroupInvite) { facade?.declineInvite(invite: invite) }
    func notifyLocalSleepModeChanged(enabled: Bool, endTimestampMs: Int64) {
        facade?.notifyLocalSleepModeChanged(enabled: enabled, endTimestampMs: endTimestampMs)
    }

    func invitePeer(_ peer: SyncPeer) {
        facade?.invitePeer(peer: peer) { [weak self] err in
            Task { @MainActor in
                self?.statusMessage = err == nil ? "Invite sent to \(peer.deviceName)" : err
            }
        }
    }

    func acceptInvite(_ invite: SyncGroupInvite) {
        facade?.acceptInvite(invite: invite) { [weak self] err in
            Task { @MainActor in
                self?.statusMessage = err == nil ? "Joined '\(invite.groupName)'" : err
            }
        }
    }

    func addManualPeer(_ address: String) {
        facade?.addManualPeer(rawAddress: address) { [weak self] peer, err in
            Task { @MainActor in
                if let peer {
                    self?.statusMessage = "Connected to \(peer.deviceName)"
                } else {
                    self?.statusMessage = err ?? "Could not reach peer"
                }
            }
        }
    }

    func sendCommand(to peer: SyncPeer, action: SyncCommandAction) {
        facade?.sendCommand(peer: peer, action: action) { [weak self] err in
            if let err {
                Task { @MainActor in self?.statusMessage = err }
            }
        }
    }

    func fetchPeerLibrary(_ peer: SyncPeer, completion: @escaping (SyncRemoteLibrary?, String?) -> Void) {
        facade?.fetchPeerLibrary(peer: peer) { lib, err in
            Task { @MainActor in completion(lib, err) }
        }
    }

    private final class BridgeImpl: NSObject, SyncHostBridge {
        private let settings: IosSettingsStore
        private let player: IosAudioPlayer
        private let library: IosLibraryStore

        init(settings: IosSettingsStore, player: IosAudioPlayer, library: IosLibraryStore) {
            self.settings = settings
            self.player = player
            self.library = library
        }

        func getPlaybackSnapshot() -> SyncPlaybackSnapshot {
            if Thread.isMainThread {
                return MainActor.assumeIsolated { player.snapshotForSync() }
            }
            return DispatchQueue.main.sync {
                MainActor.assumeIsolated { player.snapshotForSync() }
            }
        }

        func executeCommand(action: SyncCommandAction) {
            Task { @MainActor in
                switch action {
                case .shuffle: player.toggleShuffle()
                case .previous: player.skipToPrevious()
                case .playPause: player.togglePlayPause()
                case .next: player.skipToNext()
                case .`repeat`: player.cycleRepeatMode()
                case .pause: player.pause()
                default: break
                }
            }
        }

        func getLocalTracks() -> [Track] {
            if Thread.isMainThread {
                return MainActor.assumeIsolated { library.tracks }
            }
            return DispatchQueue.main.sync {
                MainActor.assumeIsolated { library.tracks }
            }
        }

        func getLocalPlaylists() -> [Playlist] {
            if Thread.isMainThread {
                return MainActor.assumeIsolated { library.playlists }
            }
            return DispatchQueue.main.sync {
                MainActor.assumeIsolated { library.playlists }
            }
        }

        func readTrackPurl(track: Track) -> String? {
            track.sourceUrl
        }

        func onIdentityChanged(identity: SyncIdentity) {
            Task { @MainActor in
                settings.saveSyncIdentity(identity)
            }
        }

        func getSleepEnabled() -> Bool {
            if Thread.isMainThread {
                return MainActor.assumeIsolated { settings.sleepModeEnabled }
            }
            return DispatchQueue.main.sync {
                MainActor.assumeIsolated { settings.sleepModeEnabled }
            }
        }

        func getSleepEndTimestampMs() -> Int64 {
            if Thread.isMainThread {
                return MainActor.assumeIsolated { settings.sleepModeEndTimestamp }
            }
            return DispatchQueue.main.sync {
                MainActor.assumeIsolated { settings.sleepModeEndTimestamp }
            }
        }

        func applySyncedSleepState(enabled: Bool, endTimestampMs: Int64) {
            Task { @MainActor in
                settings.applySyncedSleep(enabled: enabled, endTimestampMs: endTimestampMs)
            }
        }
    }
}
