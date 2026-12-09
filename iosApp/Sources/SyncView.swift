import SwiftUI
import QuasarShared

struct SyncView: View {
    @EnvironmentObject var sync: IosSyncController
    @EnvironmentObject var downloader: IosDownloader
    @Environment(\.colorScheme) private var scheme

    @State private var showRenameDevice = false
    @State private var deviceNameDraft = ""
    @State private var showCreateGroup = false
    @State private var groupNameDraft = ""
    @State private var showManualIp = false
    @State private var manualIpDraft = ""
    @State private var browsingLibrary: SyncRemoteLibrary? = nil
    @State private var isLoadingPeerLib = false

    var body: some View {
        let colors = QuasarColors.forScheme(scheme)
        let myGroup = sync.identity.groupId
        let groupPeers = sync.peers.filter { myGroup != nil && !myGroup!.isEmpty && $0.groupId == myGroup }
        let otherPeers = sync.peers.filter { myGroup == nil || myGroup!.isEmpty || $0.groupId != myGroup }

        NavigationStack {
            List {
                // This Device & Group Card
                Section("This Device") {
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(sync.identity.deviceName).font(.headline)
                            Text("IP: \(sync.localIp) • iOS").font(.caption).foregroundColor(colors.onSurfaceVariant)
                        }
                        Spacer()
                        Button("Rename") {
                            deviceNameDraft = sync.identity.deviceName
                            showRenameDevice = true
                        }
                        .font(.caption.weight(.semibold))
                    }

                    if let gName = sync.identity.groupName, !gName.isEmpty {
                        HStack {
                            Label(gName, systemImage: "person.2.fill")
                                .foregroundColor(colors.primary)
                            Spacer()
                            Button("Leave", role: .destructive) { sync.leaveGroup() }
                                .font(.caption.weight(.semibold))
                        }
                    } else {
                        Button {
                            groupNameDraft = "\(sync.identity.deviceName)'s Group"
                            showCreateGroup = true
                        } label: {
                            Label("Create Sync Group", systemImage: "plus.circle.fill")
                                .foregroundColor(colors.primary)
                        }
                    }

                    if let msg = sync.statusMessage {
                        Text(msg)
                            .font(.caption)
                            .foregroundColor(colors.primary)
                    }
                }

                // Incoming Invites
                if !sync.incomingInvites.isEmpty {
                    Section("Incoming Invites") {
                        ForEach(sync.incomingInvites, id: \.groupId) { invite in
                            VStack(alignment: .leading, spacing: 8) {
                                Text("\(invite.fromDeviceName) invited you to '\(invite.groupName)'")
                                    .font(.subheadline.weight(.medium))
                                HStack {
                                    Button("Accept") { sync.acceptInvite(invite) }
                                        .buttonStyle(.borderedProminent)
                                        .tint(colors.primary)
                                    Button("Decline", role: .destructive) { sync.declineInvite(invite) }
                                        .buttonStyle(.bordered)
                                }
                            }
                            .padding(.vertical, 4)
                        }
                    }
                }

                // Group Devices (5-button remote control + Browse Library)
                if !groupPeers.isEmpty {
                    Section("Group Devices") {
                        ForEach(groupPeers, id: \.deviceId) { peer in
                            VStack(alignment: .leading, spacing: 10) {
                                HStack {
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(peer.deviceName).font(.subheadline.weight(.semibold))
                                        Text("\(peer.platform) • \(peer.host)")
                                            .font(.caption2)
                                            .foregroundColor(colors.onSurfaceVariant)
                                    }
                                    Spacer()
                                    Button {
                                        isLoadingPeerLib = true
                                        sync.fetchPeerLibrary(peer) { lib, err in
                                            isLoadingPeerLib = false
                                            if let lib { browsingLibrary = lib }
                                            else if let err { sync.statusMessage = err }
                                        }
                                    } label: {
                                        Label("Library", systemImage: "music.note.list")
                                            .font(.caption.weight(.semibold))
                                    }
                                    .buttonStyle(.bordered)
                                }

                                if let title = peer.playback.trackTitle, !title.isEmpty {
                                    Text("\(peer.playback.isPlaying ? "Playing" : "Paused"): \(title)")
                                        .font(.caption)
                                        .foregroundColor(colors.primary)
                                        .lineLimit(1)
                                }

                                HStack(spacing: 18) {
                                    Button { sync.sendCommand(to: peer, action: .shuffle) } label: {
                                        Image(systemName: "shuffle")
                                            .foregroundColor(peer.playback.shuffleEnabled ? colors.primary : colors.onSurfaceVariant)
                                    }
                                    Button { sync.sendCommand(to: peer, action: .previous) } label: {
                                        Image(systemName: "backward.end.fill")
                                    }
                                    Button { sync.sendCommand(to: peer, action: .playPause) } label: {
                                        Image(systemName: peer.playback.isPlaying ? "pause.circle.fill" : "play.circle.fill")
                                            .font(.title2)
                                            .foregroundColor(colors.primary)
                                    }
                                    Button { sync.sendCommand(to: peer, action: .next) } label: {
                                        Image(systemName: "forward.end.fill")
                                    }
                                    Button { sync.sendCommand(to: peer, action: .`repeat`) } label: {
                                        Image(systemName: peer.playback.repeatMode == 1 ? "repeat.1" : "repeat")
                                            .foregroundColor(peer.playback.repeatMode > 0 ? colors.primary : colors.onSurfaceVariant)
                                    }
                                }
                                .buttonStyle(.borderless)
                                .frame(maxWidth: .infinity)
                            }
                            .padding(.vertical, 4)
                        }
                    }
                }

                // Nearby Devices
                Section("Nearby Devices on Wi-Fi") {
                    if otherPeers.isEmpty {
                        Text("No other devices discovered yet. Make sure both devices are on the same Wi-Fi, or tap + to add by IP.")
                            .font(.caption)
                            .foregroundColor(colors.onSurfaceVariant)
                    } else {
                        ForEach(otherPeers, id: \.deviceId) { peer in
                            HStack {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(peer.deviceName).font(.subheadline.weight(.medium))
                                    Text("\(peer.platform) • \(peer.host):\(peer.port)")
                                        .font(.caption2)
                                        .foregroundColor(colors.onSurfaceVariant)
                                }
                                Spacer()
                                Button("Invite") { sync.invitePeer(peer) }
                                    .buttonStyle(.borderedProminent)
                                    .tint(colors.primary)
                                    .controlSize(.small)
                            }
                        }
                    }
                }
            }
            .navigationTitle("Sync")
            .toolbar {
                ToolbarItemGroup(placement: .navigationBarTrailing) {
                    Button { showManualIp = true } label: {
                        Image(systemName: "plus")
                    }
                    Button { sync.scanNow() } label: {
                        Image(systemName: "arrow.clockwise")
                    }
                }
            }
            .alert("Rename Device", isPresented: $showRenameDevice) {
                TextField("Device name", text: $deviceNameDraft)
                Button("Save") { sync.updateDeviceName(deviceNameDraft) }
                Button("Cancel", role: .cancel) {}
            }
            .alert("Create Sync Group", isPresented: $showCreateGroup) {
                TextField("Group name", text: $groupNameDraft)
                Button("Create") { sync.createGroup(groupNameDraft) }
                Button("Cancel", role: .cancel) {}
            }
            .alert("Add Device by IP", isPresented: $showManualIp) {
                TextField("e.g. 192.168.1.42", text: $manualIpDraft)
                Button("Connect") { sync.addManualPeer(manualIpDraft) }
                Button("Cancel", role: .cancel) {}
            }
            .sheet(item: Binding(
                get: { browsingLibrary.map { PeerLibBox(lib: $0) } },
                set: { browsingLibrary = $0?.lib }
            )) { box in
                PeerLibraryBrowserSheet(remoteLibrary: box.lib)
            }
        }
    }
}

private struct PeerLibBox: Identifiable {
    let lib: SyncRemoteLibrary
    var id: String { lib.deviceId }
}

private struct PeerLibraryBrowserSheet: View {
    let remoteLibrary: SyncRemoteLibrary
    @EnvironmentObject var downloader: IosDownloader
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List {
                if !remoteLibrary.playlists.isEmpty {
                    Section("Playlists (\(remoteLibrary.playlists.count))") {
                        ForEach(remoteLibrary.playlists, id: \.name) { pl in
                            HStack {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(pl.name).font(.subheadline.weight(.semibold))
                                    Text("\(pl.trackCount) songs").font(.caption).foregroundColor(.secondary)
                                }
                                Spacer()
                                Button("Import") {
                                    if let decoded = PlaylistShareCodec.shared.decode(rawInput: pl.shareCode) {
                                        dismiss()
                                        Task { await downloader.importSharedPlaylist(decoded) }
                                    }
                                }
                                .buttonStyle(.borderedProminent)
                                .controlSize(.small)
                            }
                        }
                    }
                }
                Section("Songs (\(remoteLibrary.tracks.count))") {
                    ForEach(remoteLibrary.tracks, id: \.id) { track in
                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(track.title).font(.subheadline).lineLimit(1)
                                Text(track.artist ?? "Unknown Artist").font(.caption).foregroundColor(.secondary).lineLimit(1)
                            }
                            Spacer()
                            if track.isDownloadable {
                                Button("Get") {
                                    if let decoded = PlaylistShareCodec.shared.decodeTrack(rawInput: track.shareCode) {
                                        Task { _ = await downloader.importSingleSharedTrack(decoded) }
                                    }
                                }
                                .buttonStyle(.bordered)
                                .controlSize(.small)
                            }
                        }
                    }
                }
            }
            .navigationTitle("\(remoteLibrary.deviceName)'s Library")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Close") { dismiss() }
                }
            }
        }
    }
}
