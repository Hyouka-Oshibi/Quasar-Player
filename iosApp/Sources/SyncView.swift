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

    var body: some View {
        let colors = QuasarColors.forScheme(scheme)
        let myGroup = sync.identity.groupId
        let groupPeers = sync.peers.filter { myGroup != nil && !myGroup!.isEmpty && $0.groupId == myGroup }
        let otherPeers = sync.peers.filter { myGroup == nil || myGroup!.isEmpty || $0.groupId != myGroup }

        ZStack {
            colors.background.ignoresSafeArea()
            VStack(spacing: 0) {
                HStack {
                    Text("Sync")
                        .font(.title2.weight(.bold))
                        .foregroundColor(colors.onSurface)
                    Spacer()
                    Button { showManualIp = true } label: {
                        Image(systemName: "plus")
                            .font(.system(size: 16, weight: .semibold))
                            .foregroundColor(colors.primary)
                            .frame(width: 36, height: 36)
                            .background(colors.surfaceContainer)
                            .clipShape(RoundedRectangle(cornerRadius: 10))
                    }
                    Button { sync.scanNow() } label: {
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
                .padding(.bottom, 10)

                ScrollView {
                    VStack(spacing: 14) {
                        // This Device + Group Card
                        QuasarCard(colors: colors) {
                            HStack {
                                VStack(alignment: .leading, spacing: 3) {
                                    Text(sync.identity.deviceName)
                                        .font(.headline)
                                        .foregroundColor(colors.onSurface)
                                    Text("IP: \(sync.localIp) • iOS")
                                        .font(.caption.monospaced())
                                        .foregroundColor(colors.onSurfaceVariant)
                                }
                                Spacer()
                                Button("Rename") {
                                    deviceNameDraft = sync.identity.deviceName
                                    showRenameDevice = true
                                }
                                .font(.caption.weight(.semibold))
                                .foregroundColor(colors.primary)
                                .padding(.horizontal, 12)
                                .padding(.vertical, 6)
                                .background(colors.primaryContainer.opacity(0.6))
                                .clipShape(RoundedRectangle(cornerRadius: 8))
                            }

                            Divider().overlay(colors.outlineVariant.opacity(0.5))

                            if let gName = sync.identity.groupName, !gName.isEmpty {
                                HStack {
                                    Label(gName, systemImage: "person.2.fill")
                                        .font(.subheadline.weight(.semibold))
                                        .foregroundColor(colors.primary)
                                    Spacer()
                                    Button("Leave") { sync.leaveGroup() }
                                        .font(.caption.weight(.semibold))
                                        .foregroundColor(colors.error)
                                        .padding(.horizontal, 12)
                                        .padding(.vertical, 6)
                                        .background(colors.errorContainer.opacity(0.75))
                                        .clipShape(RoundedRectangle(cornerRadius: 8))
                                }
                            } else {
                                QuasarPrimaryButton(colors: colors, title: "Create Sync Group", icon: "plus.circle.fill") {
                                    groupNameDraft = "\(sync.identity.deviceName)'s Group"
                                    showCreateGroup = true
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
                            QuasarCard(colors: colors, fill: colors.primaryContainer.opacity(0.35)) {
                                Text("Incoming Invites")
                                    .font(.subheadline.weight(.bold))
                                    .foregroundColor(colors.primary)
                                ForEach(sync.incomingInvites, id: \.groupId) { invite in
                                    VStack(alignment: .leading, spacing: 8) {
                                        Text("\(invite.fromDeviceName) invited you to '\(invite.groupName)'")
                                            .font(.subheadline.weight(.medium))
                                            .foregroundColor(colors.onSurface)
                                        HStack(spacing: 10) {
                                            QuasarPrimaryButton(colors: colors, title: "Accept", icon: "checkmark") {
                                                sync.acceptInvite(invite)
                                            }
                                            QuasarTonalButton(colors: colors, title: "Decline", icon: "xmark") {
                                                sync.declineInvite(invite)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Group Devices
                        if !groupPeers.isEmpty {
                            Text("Group Devices")
                                .font(.caption.weight(.bold))
                                .foregroundColor(colors.onSurfaceVariant)
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .padding(.horizontal, 4)

                            ForEach(groupPeers, id: \.deviceId) { peer in
                                QuasarCard(colors: colors) {
                                    HStack {
                                        VStack(alignment: .leading, spacing: 2) {
                                            Text(peer.deviceName)
                                                .font(.subheadline.weight(.bold))
                                                .foregroundColor(colors.onSurface)
                                            Text("\(peer.platform) • \(peer.host)")
                                                .font(.caption2)
                                                .foregroundColor(colors.onSurfaceVariant)
                                        }
                                        Spacer()
                                        Button {
                                            sync.fetchPeerLibrary(peer) { lib, err in
                                                if let lib { browsingLibrary = lib }
                                                else if let err { sync.statusMessage = err }
                                            }
                                        } label: {
                                            Label("Library", systemImage: "music.note.list")
                                                .font(.caption.weight(.semibold))
                                                .foregroundColor(colors.onPrimaryContainer)
                                                .padding(.horizontal, 10)
                                                .padding(.vertical, 6)
                                                .background(colors.primaryContainer)
                                                .clipShape(RoundedRectangle(cornerRadius: 8))
                                        }
                                    }

                                    if let title = peer.playback.trackTitle, !title.isEmpty {
                                        Text("\(peer.playback.isPlaying ? "Playing" : "Paused"): \(title)")
                                            .font(.caption)
                                            .foregroundColor(colors.primary)
                                            .lineLimit(1)
                                    }

                                    HStack {
                                        remoteBtn(icon: "shuffle", active: peer.playback.shuffleEnabled, colors: colors) {
                                            sync.sendCommand(to: peer, action: .shuffle)
                                        }
                                        remoteBtn(icon: "backward.end.fill", active: false, colors: colors) {
                                            sync.sendCommand(to: peer, action: .previous)
                                        }
                                        Button { sync.sendCommand(to: peer, action: .playPause) } label: {
                                            Image(systemName: peer.playback.isPlaying ? "pause.fill" : "play.fill")
                                                .font(.system(size: 16, weight: .bold))
                                                .foregroundColor(colors.onPrimary)
                                                .frame(width: 42, height: 42)
                                                .background(colors.primary)
                                                .clipShape(Circle())
                                        }
                                        .frame(maxWidth: .infinity)
                                        remoteBtn(icon: "forward.end.fill", active: false, colors: colors) {
                                            sync.sendCommand(to: peer, action: .next)
                                        }
                                        remoteBtn(
                                            icon: peer.playback.repeatMode == 1 ? "repeat.1" : "repeat",
                                            active: peer.playback.repeatMode > 0,
                                            colors: colors
                                        ) {
                                            sync.sendCommand(to: peer, action: .`repeat`)
                                        }
                                    }
                                    .padding(.top, 4)
                                }
                            }
                        }

                        // Nearby Devices on Wi-Fi
                        Text("Nearby Devices on Wi-Fi")
                            .font(.caption.weight(.bold))
                            .foregroundColor(colors.onSurfaceVariant)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(.horizontal, 4)

                        if otherPeers.isEmpty {
                            QuasarCard(colors: colors) {
                                Text("No other devices discovered yet. Make sure both devices are on the same Wi-Fi, or tap + to add a device by IP.")
                                    .font(.caption)
                                    .foregroundColor(colors.onSurfaceVariant)
                            }
                        } else {
                            ForEach(otherPeers, id: \.deviceId) { peer in
                                QuasarCard(colors: colors, padding: 14, cornerRadius: 14) {
                                    HStack {
                                        VStack(alignment: .leading, spacing: 2) {
                                            Text(peer.deviceName)
                                                .font(.subheadline.weight(.semibold))
                                                .foregroundColor(colors.onSurface)
                                            Text("\(peer.platform) • \(peer.host):\(peer.port)")
                                                .font(.caption2)
                                                .foregroundColor(colors.onSurfaceVariant)
                                        }
                                        Spacer()
                                        Button("Invite") { sync.invitePeer(peer) }
                                            .font(.caption.weight(.bold))
                                            .foregroundColor(colors.onPrimary)
                                            .padding(.horizontal, 14)
                                            .padding(.vertical, 8)
                                            .background(colors.primary)
                                            .clipShape(RoundedRectangle(cornerRadius: 10))
                                    }
                                }
                            }
                        }
                    }
                    .padding(.horizontal, 16)
                    .padding(.bottom, 24)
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

    private func remoteBtn(icon: String, active: Bool, colors: QuasarColors, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: icon)
                .font(.system(size: 17, weight: .semibold))
                .foregroundColor(active ? colors.primary : colors.onSurfaceVariant)
                .frame(width: 40, height: 40)
        }
        .frame(maxWidth: .infinity)
    }
}

private struct PeerLibBox: Identifiable {
    let lib: SyncRemoteLibrary
    var id: String { lib.deviceId }
}

private struct PeerLibraryBrowserSheet: View {
    let remoteLibrary: SyncRemoteLibrary
    @EnvironmentObject var downloader: IosDownloader
    @Environment(\.colorScheme) private var scheme
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        let colors = QuasarColors.forScheme(scheme)
        NavigationStack {
            ScrollView {
                VStack(spacing: 12) {
                    if !remoteLibrary.playlists.isEmpty {
                        QuasarCard(colors: colors) {
                            Text("Playlists (\(remoteLibrary.playlists.count))")
                                .font(.subheadline.weight(.bold))
                                .foregroundColor(colors.onSurface)
                            ForEach(remoteLibrary.playlists, id: \.name) { pl in
                                HStack {
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(pl.name).font(.subheadline.weight(.medium)).foregroundColor(colors.onSurface)
                                        Text("\(pl.trackCount) songs").font(.caption).foregroundColor(colors.onSurfaceVariant)
                                    }
                                    Spacer()
                                    Button("Import") {
                                        if let decoded = PlaylistShareCodec.shared.decode(rawInput: pl.shareCode) {
                                            dismiss()
                                            Task { await downloader.importSharedPlaylist(decoded) }
                                        }
                                    }
                                    .font(.caption.weight(.bold))
                                    .foregroundColor(colors.onPrimary)
                                    .padding(.horizontal, 12)
                                    .padding(.vertical, 6)
                                    .background(colors.primary)
                                    .clipShape(RoundedRectangle(cornerRadius: 8))
                                }
                            }
                        }
                    }

                    QuasarCard(colors: colors) {
                        Text("Songs (\(remoteLibrary.tracks.count))")
                            .font(.subheadline.weight(.bold))
                            .foregroundColor(colors.onSurface)
                        ForEach(remoteLibrary.tracks, id: \.id) { track in
                            HStack {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(track.title).font(.subheadline).foregroundColor(colors.onSurface).lineLimit(1)
                                    Text(track.artist ?? "Unknown Artist").font(.caption).foregroundColor(colors.onSurfaceVariant).lineLimit(1)
                                }
                                Spacer()
                                if track.isDownloadable {
                                    Button("Get") {
                                        if let decoded = PlaylistShareCodec.shared.decodeTrack(rawInput: track.shareCode) {
                                            Task { _ = await downloader.importSingleSharedTrack(decoded) }
                                        }
                                    }
                                    .font(.caption.weight(.semibold))
                                    .foregroundColor(colors.onSecondaryContainer)
                                    .padding(.horizontal, 10)
                                    .padding(.vertical, 6)
                                    .background(colors.secondaryContainer)
                                    .clipShape(RoundedRectangle(cornerRadius: 8))
                                }
                            }
                        }
                    }
                }
                .padding(16)
            }
            .background(colors.background.ignoresSafeArea())
            .navigationTitle("\(remoteLibrary.deviceName)'s Library")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Close") { dismiss() }
                }
            }
        }
    }
}
