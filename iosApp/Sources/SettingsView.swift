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

        ZStack {
            colors.background.ignoresSafeArea()
            VStack(spacing: 0) {
                HStack {
                    Text("Settings")
                        .font(.title2.weight(.bold))
                        .foregroundColor(colors.onSurface)
                    Spacer()
                }
                .padding(.horizontal, 16)
                .padding(.top, 10)
                .padding(.bottom, 10)

                ScrollView {
                    VStack(spacing: 14) {
                        // Theme & Thumbnail Shape Card (matches Android SettingsScreen)
                        QuasarCard(colors: colors) {
                            Text("Theme")
                                .font(.headline)
                                .foregroundColor(colors.onSurface)

                            HStack(spacing: 8) {
                                QuasarChipButton(colors: colors, title: "System", icon: "circle.lefthalf.filled", selected: settings.theme == .system, fullWidth: true) {
                                    settings.theme = .system
                                }
                                QuasarChipButton(colors: colors, title: "Light", icon: "sun.max.fill", selected: settings.theme == .light, fullWidth: true) {
                                    settings.theme = .light
                                }
                                QuasarChipButton(colors: colors, title: "Dark", icon: "moon.fill", selected: settings.theme == .dark, fullWidth: true) {
                                    settings.theme = .dark
                                }
                            }

                            Divider().overlay(colors.outlineVariant.opacity(0.5))

                            Text("Playing Thumbnail Shape")
                                .font(.subheadline.weight(.semibold))
                                .foregroundColor(colors.onSurface)
                            Text("Matches vertical, square, and widescreen artwork on the Playing screen.")
                                .font(.caption)
                                .foregroundColor(colors.onSurfaceVariant)

                            HStack(spacing: 8) {
                                QuasarChipButton(colors: colors, title: "Adaptive", icon: "aspectratio", selected: settings.artworkAspectMode == .adaptive, fullWidth: true) {
                                    settings.artworkAspectMode = .adaptive
                                }
                                QuasarChipButton(colors: colors, title: "Square", icon: "square", selected: settings.artworkAspectMode == .square, fullWidth: true) {
                                    settings.artworkAspectMode = .square
                                }
                            }
                        }

                        // Sleep Timer Card
                        QuasarCard(colors: colors) {
                            Text("Sleep Timer")
                                .font(.headline)
                                .foregroundColor(colors.onSurface)

                            if settings.sleepModeEnabled && settings.sleepModeEndTimestamp > Int64(Date().timeIntervalSince1970 * 1000.0) {
                                let minsLeft = max(1, Int((settings.sleepModeEndTimestamp - Int64(Date().timeIntervalSince1970 * 1000.0)) / 60_000) + 1)
                                HStack {
                                    Label("Pausing in ~\(minsLeft)m", systemImage: "moon.zzz.fill")
                                        .font(.subheadline.weight(.semibold))
                                        .foregroundColor(colors.primary)
                                    Spacer()
                                    Button("Cancel") { settings.clearSleepTimer() }
                                        .font(.caption.weight(.bold))
                                        .foregroundColor(colors.error)
                                        .padding(.horizontal, 12)
                                        .padding(.vertical, 6)
                                        .background(colors.errorContainer)
                                        .clipShape(RoundedRectangle(cornerRadius: 8))
                                }
                            } else {
                                HStack(spacing: 8) {
                                    QuasarChipButton(colors: colors, title: "15 mins", selected: false) {
                                        settings.setSleepTimer(minutes: 15)
                                    }
                                    QuasarChipButton(colors: colors, title: "8 hours", selected: false) {
                                        settings.setSleepTimer(minutes: 480)
                                    }
                                    Spacer()
                                }
                                HStack(spacing: 8) {
                                    TextField("0", text: $customHours)
                                        .keyboardType(.numberPad)
                                        .multilineTextAlignment(.center)
                                        .foregroundColor(colors.onSurface)
                                        .frame(width: 48, height: 38)
                                        .background(colors.surfaceLow)
                                        .clipShape(RoundedRectangle(cornerRadius: 10))
                                        .overlay(RoundedRectangle(cornerRadius: 10).stroke(colors.outlineVariant))
                                    Text("h").font(.caption).foregroundColor(colors.onSurfaceVariant)

                                    TextField("30", text: $customMins)
                                        .keyboardType(.numberPad)
                                        .multilineTextAlignment(.center)
                                        .foregroundColor(colors.onSurface)
                                        .frame(width: 52, height: 38)
                                        .background(colors.surfaceLow)
                                        .clipShape(RoundedRectangle(cornerRadius: 10))
                                        .overlay(RoundedRectangle(cornerRadius: 10).stroke(colors.outlineVariant))
                                    Text("m").font(.caption).foregroundColor(colors.onSurfaceVariant)

                                    Spacer()

                                    Button("Start") {
                                        let total = (Int(customHours) ?? 0) * 60 + (Int(customMins) ?? 0)
                                        if total > 0 { settings.setSleepTimer(minutes: total) }
                                    }
                                    .font(.subheadline.weight(.semibold))
                                    .foregroundColor(colors.onPrimary)
                                    .padding(.horizontal, 18)
                                    .frame(height: 38)
                                    .background(colors.primary)
                                    .clipShape(RoundedRectangle(cornerRadius: 10))
                                }
                            }
                        }

                        // Library & yt-dlp Engine Card
                        QuasarCard(colors: colors) {
                            Text("Library & Downloader")
                                .font(.headline)
                                .foregroundColor(colors.onSurface)

                            QuasarTonalButton(
                                colors: colors,
                                title: library.isScanning ? "Scanning..." : "Rescan Music Folder",
                                icon: "arrow.clockwise",
                                disabled: library.isScanning
                            ) {
                                Task { await library.rescan() }
                            }

                            HStack {
                                Text("yt-dlp Engine")
                                    .font(.subheadline)
                                    .foregroundColor(colors.onSurface)
                                Spacer()
                                Text(downloader.ytdlpVersion)
                                    .font(.caption.monospaced())
                                    .foregroundColor(colors.onSurfaceVariant)
                                    .lineLimit(1)
                            }
                        }

                        // About Card
                        QuasarCard(colors: colors) {
                            HStack {
                                Text("Quasar Player iOS")
                                    .font(.subheadline.weight(.semibold))
                                    .foregroundColor(colors.onSurface)
                                Spacer()
                                Text("v0.10.1")
                                    .font(.caption.monospaced())
                                    .foregroundColor(colors.primary)
                            }
                        }
                    }
                    .padding(.horizontal, 16)
                    .padding(.bottom, 24)
                }
            }
        }
    }
}
