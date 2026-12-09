import SwiftUI
import QuasarShared

struct SettingsView: View {
    @EnvironmentObject var settings: IosSettingsStore
    @EnvironmentObject var library: IosLibraryStore
    @EnvironmentObject var downloader: IosDownloader
    @Environment(\.colorScheme) private var scheme

    @State private var customHours = "0"
    @State private var customMins = "30"

    var body: some View {
        let colors = QuasarColors.forScheme(scheme)

        NavigationStack {
            Form {
                Section("Appearance") {
                    Picker("Theme", selection: $settings.theme) {
                        Text("System").tag(AppTheme.system)
                        Text("Light").tag(AppTheme.light)
                        Text("Dark").tag(AppTheme.dark)
                    }
                    .pickerStyle(.segmented)

                    VStack(alignment: .leading, spacing: 6) {
                        Text("Playing Thumbnail Shape").font(.subheadline.weight(.medium))
                        Text("Matches vertical, square, and widescreen artwork on the Playing screen.")
                            .font(.caption)
                            .foregroundColor(colors.onSurfaceVariant)
                        Picker("Thumbnail Shape", selection: $settings.artworkAspectMode) {
                            Text("Adaptive").tag(ArtworkAspectMode.adaptive)
                            Text("Square").tag(ArtworkAspectMode.square)
                        }
                        .pickerStyle(.segmented)
                    }
                    .padding(.vertical, 4)
                }

                Section("Sleep Timer") {
                    if settings.sleepModeEnabled && settings.sleepModeEndTimestamp > Int64(Date().timeIntervalSince1970 * 1000.0) {
                        let minsLeft = max(1, Int((settings.sleepModeEndTimestamp - Int64(Date().timeIntervalSince1970 * 1000.0)) / 60_000) + 1)
                        HStack {
                            Label("Pausing in ~\(minsLeft)m", systemImage: "moon.zzz.fill")
                                .foregroundColor(colors.primary)
                            Spacer()
                            Button("Cancel", role: .destructive) { settings.clearSleepTimer() }
                        }
                    } else {
                        HStack(spacing: 10) {
                            Button("15 mins") { settings.setSleepTimer(minutes: 15) }
                                .buttonStyle(.bordered)
                            Button("8 hours") { settings.setSleepTimer(minutes: 480) }
                                .buttonStyle(.bordered)
                        }
                        HStack {
                            TextField("Hrs", text: $customHours)
                                .keyboardType(.numberPad)
                                .frame(width: 50)
                                .textFieldStyle(.roundedBorder)
                            Text("h")
                            TextField("Min", text: $customMins)
                                .keyboardType(.numberPad)
                                .frame(width: 55)
                                .textFieldStyle(.roundedBorder)
                            Text("m")
                            Spacer()
                            Button("Start") {
                                let total = (Int(customHours) ?? 0) * 60 + (Int(customMins) ?? 0)
                                if total > 0 { settings.setSleepTimer(minutes: total) }
                            }
                            .buttonStyle(.borderedProminent)
                            .tint(colors.primary)
                        }
                    }
                }

                Section("Library & Downloader") {
                    Button {
                        Task { await library.rescan() }
                    } label: {
                        HStack {
                            Label("Rescan Local Music Folder", systemImage: "arrow.clockwise")
                            Spacer()
                            if library.isScanning { ProgressView() }
                        }
                    }
                    HStack {
                        Text("yt-dlp Engine")
                        Spacer()
                        Text(downloader.ytdlpVersion)
                            .font(.caption)
                            .foregroundColor(colors.onSurfaceVariant)
                    }
                }

                Section("About") {
                    HStack {
                        Text("Quasar Player iOS")
                        Spacer()
                        Text("v0.10.1")
                            .foregroundColor(colors.onSurfaceVariant)
                    }
                }
            }
            .navigationTitle("Settings")
        }
    }
}
