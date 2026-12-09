import Foundation
import SwiftUI
import UIKit
import QuasarIosUI

@MainActor
final class IosSettingsStore: ObservableObject {
    private let defaults = UserDefaults.standard

    @Published var theme: AppTheme {
        didSet { defaults.set(theme.name, forKey: Keys.theme) }
    }
    @Published var artworkAspectMode: ArtworkAspectMode {
        didSet { defaults.set(artworkAspectMode.name, forKey: Keys.artworkAspectMode) }
    }
    @Published var ignoreAudioFocus: Bool {
        didSet { defaults.set(ignoreAudioFocus, forKey: Keys.ignoreAudioFocus) }
    }
    @Published var musicFolderDisplay: String {
        didSet { defaults.set(musicFolderDisplay, forKey: Keys.musicFolderDisplay) }
    }
    private var activeScopedFolderURL: URL? = nil
    @Published var shuffleEnabled: Bool {
        didSet { defaults.set(shuffleEnabled, forKey: Keys.shuffleEnabled) }
    }
    @Published var repeatMode: Int {
        didSet { defaults.set(repeatMode, forKey: Keys.repeatMode) }
    }
    @Published var sleepModeEnabled: Bool {
        didSet { defaults.set(sleepModeEnabled, forKey: Keys.sleepModeEnabled) }
    }
    @Published var sleepModeEndTimestamp: Int64 {
        didSet { defaults.set(sleepModeEndTimestamp, forKey: Keys.sleepModeEndTimestamp) }
    }
    @Published var savedLastAuthor: String {
        didSet { defaults.set(savedLastAuthor, forKey: Keys.savedLastAuthor) }
    }

    private enum Keys {
        static let theme = "quasar_theme"
        static let artworkAspectMode = "quasar_artwork_aspect_mode"
        static let ignoreAudioFocus = "quasar_ignore_audio_focus"
        static let musicFolderDisplay = "quasar_music_folder_display"
        static let musicFolderBookmark = "quasar_music_folder_bookmark"
        static let shuffleEnabled = "quasar_shuffle"
        static let repeatMode = "quasar_repeat"
        static let sleepModeEnabled = "quasar_sleep_enabled"
        static let sleepModeEndTimestamp = "quasar_sleep_end_ms"
        static let savedLastAuthor = "quasar_last_author"
        static let syncDeviceId = "quasar_sync_device_id"
        static let syncDeviceName = "quasar_sync_device_name"
        static let syncGroupId = "quasar_sync_group_id"
        static let syncGroupName = "quasar_sync_group_name"
        static let syncGroupJoinedAtMs = "quasar_sync_group_joined_ms"
    }

    init() {
        let savedTheme = defaults.string(forKey: Keys.theme) ?? "SYSTEM"
        switch savedTheme {
        case "LIGHT": self.theme = .light
        case "DARK": self.theme = .dark
        default: self.theme = .system
        }

        let savedAspect = defaults.string(forKey: Keys.artworkAspectMode)
        self.artworkAspectMode = ArtworkAspectMode.companion.fromString(value: savedAspect)
        self.ignoreAudioFocus = defaults.bool(forKey: Keys.ignoreAudioFocus)
        self.musicFolderDisplay = defaults.string(forKey: Keys.musicFolderDisplay)
            ?? "Files → On My iPhone → Quasar Player"
        self.shuffleEnabled = defaults.bool(forKey: Keys.shuffleEnabled)
        self.repeatMode = defaults.integer(forKey: Keys.repeatMode)
        self.sleepModeEnabled = defaults.bool(forKey: Keys.sleepModeEnabled)
        self.sleepModeEndTimestamp = defaults.object(forKey: Keys.sleepModeEndTimestamp) as? Int64 ?? 0
        self.savedLastAuthor = defaults.string(forKey: Keys.savedLastAuthor) ?? ""
    }

    var preferredColorScheme: ColorScheme? {
        switch theme {
        case .light: return .light
        case .dark: return .dark
        default: return nil
        }
    }

    func setSleepTimer(minutes: Int) {
        guard minutes > 0 else {
            clearSleepTimer()
            return
        }
        let endMs = Int64(Date().timeIntervalSince1970 * 1000.0) + Int64(minutes) * 60_000
        sleepModeEnabled = true
        sleepModeEndTimestamp = endMs
    }

    func clearSleepTimer() {
        sleepModeEnabled = false
        sleepModeEndTimestamp = 0
    }

    func applySyncedSleep(enabled: Bool, endTimestampMs: Int64) {
        sleepModeEnabled = enabled
        sleepModeEndTimestamp = enabled ? endTimestampMs : 0
    }

    func setCustomMusicFolder(url: URL) {
        if let prev = activeScopedFolderURL {
            prev.stopAccessingSecurityScopedResource()
            activeScopedFolderURL = nil
        }
        let granted = url.startAccessingSecurityScopedResource()
        if granted {
            activeScopedFolderURL = url
        }
        if let bookmark = try? url.bookmarkData(
            options: .minimalBookmark,
            includingResourceValuesForKeys: nil,
            relativeTo: nil
        ) {
            defaults.set(bookmark, forKey: Keys.musicFolderBookmark)
        }
        let label = url.lastPathComponent.trimmingCharacters(in: .whitespacesAndNewlines)
        musicFolderDisplay = label.isEmpty ? url.path : "Files → \(label)"
    }

    func resolveCustomMusicFolderURL() -> URL? {
        if let active = activeScopedFolderURL {
            return active
        }
        guard let bookmark = defaults.data(forKey: Keys.musicFolderBookmark) else { return nil }
        var isStale = false
        guard let url = try? URL(
            resolvingBookmarkData: bookmark,
            options: [],
            relativeTo: nil,
            bookmarkDataIsStale: &isStale
        ) else { return nil }
        if url.startAccessingSecurityScopedResource() {
            activeScopedFolderURL = url
        }
        if isStale, let refreshed = try? url.bookmarkData(options: .minimalBookmark, includingResourceValuesForKeys: nil, relativeTo: nil) {
            defaults.set(refreshed, forKey: Keys.musicFolderBookmark)
        }
        return url
    }

    func loadOrCreateSyncIdentity() -> SyncIdentity {
        var devId = defaults.string(forKey: Keys.syncDeviceId) ?? ""
        if devId.isEmpty {
            devId = String(UUID().uuidString.replacingOccurrences(of: "-", with: "").lowercased().prefix(16))
            defaults.set(devId, forKey: Keys.syncDeviceId)
        }
        var devName = defaults.string(forKey: Keys.syncDeviceName) ?? ""
        if devName.isEmpty {
            devName = UIDevice.current.name.trimmingCharacters(in: .whitespacesAndNewlines)
            if devName.isEmpty { devName = "Quasar iPhone" }
            defaults.set(devName, forKey: Keys.syncDeviceName)
        }
        let groupId = defaults.string(forKey: Keys.syncGroupId)
        let groupName = defaults.string(forKey: Keys.syncGroupName)
        let groupJoinedAtMs = defaults.object(forKey: Keys.syncGroupJoinedAtMs) as? Int64 ?? 0
        return SyncIdentity(
            deviceId: devId,
            deviceName: devName,
            platform: "IOS",
            groupId: groupId,
            groupName: groupName,
            groupJoinedAtMs: groupJoinedAtMs
        )
    }

    func saveSyncIdentity(_ identity: SyncIdentity) {
        defaults.set(identity.deviceId, forKey: Keys.syncDeviceId)
        defaults.set(identity.deviceName, forKey: Keys.syncDeviceName)
        defaults.set(identity.groupJoinedAtMs, forKey: Keys.syncGroupJoinedAtMs)
        if let gid = identity.groupId, !gid.isEmpty {
            defaults.set(gid, forKey: Keys.syncGroupId)
        } else {
            defaults.removeObject(forKey: Keys.syncGroupId)
        }
        if let gname = identity.groupName, !gname.isEmpty {
            defaults.set(gname, forKey: Keys.syncGroupName)
        } else {
            defaults.removeObject(forKey: Keys.syncGroupName)
        }
    }
}
