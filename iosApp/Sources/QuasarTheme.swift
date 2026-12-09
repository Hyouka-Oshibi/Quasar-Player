import SwiftUI
import QuasarShared

extension Color {
    init(argb: Int64) {
        let a = Double((argb >> 24) & 0xFF) / 255.0
        let r = Double((argb >> 16) & 0xFF) / 255.0
        let g = Double((argb >> 8) & 0xFF) / 255.0
        let b = Double(argb & 0xFF) / 255.0
        self.init(.sRGB, red: r, green: g, blue: b, opacity: a)
    }
}

struct QuasarColors {
    let primary: Color
    let onPrimary: Color
    let primaryContainer: Color
    let onPrimaryContainer: Color
    let background: Color
    let surface: Color
    let surfaceLow: Color
    let surfaceContainer: Color
    let surfaceHigh: Color
    let surfaceVariant: Color
    let onSurface: Color
    let onSurfaceVariant: Color
    let outlineVariant: Color
    let error: Color
    let errorContainer: Color
    let isDark: Bool

    static func forScheme(_ scheme: ColorScheme) -> QuasarColors {
        let p = QuasarPalette.shared
        if scheme == .dark {
            return QuasarColors(
                primary: Color(argb: p.DarkPrimary),
                onPrimary: Color(argb: p.DarkOnPrimary),
                primaryContainer: Color(argb: p.DarkPrimaryContainer),
                onPrimaryContainer: Color(argb: p.DarkOnPrimaryContainer),
                background: Color(argb: p.DarkBackground),
                surface: Color(argb: p.DarkSurface),
                surfaceLow: Color(argb: p.DarkSurfaceContainerLow),
                surfaceContainer: Color(argb: p.DarkSurfaceContainer),
                surfaceHigh: Color(argb: p.DarkSurfaceContainerHigh),
                surfaceVariant: Color(argb: p.DarkSurfaceVariant),
                onSurface: Color(argb: p.DarkOnSurface),
                onSurfaceVariant: Color(argb: p.DarkOnSurfaceVariant),
                outlineVariant: Color(argb: p.DarkOutlineVariant),
                error: Color(argb: p.DarkError),
                errorContainer: Color(argb: p.DarkErrorContainer),
                isDark: true
            )
        } else {
            return QuasarColors(
                primary: Color(argb: p.LightPrimary),
                onPrimary: Color(argb: p.LightOnPrimary),
                primaryContainer: Color(argb: p.LightPrimaryContainer),
                onPrimaryContainer: Color(argb: p.LightOnPrimaryContainer),
                background: Color(argb: p.LightBackground),
                surface: Color(argb: p.LightSurface),
                surfaceLow: Color(argb: p.LightSurfaceContainerLow),
                surfaceContainer: Color(argb: p.LightSurfaceContainer),
                surfaceHigh: Color(argb: p.LightSurfaceContainerHigh),
                surfaceVariant: Color(argb: p.LightSurfaceVariant),
                onSurface: Color(argb: p.LightOnSurface),
                onSurfaceVariant: Color(argb: p.LightOnSurfaceVariant),
                outlineVariant: Color(argb: p.LightOutlineVariant),
                error: Color(argb: p.LightError),
                errorContainer: Color(argb: p.LightErrorContainer),
                isDark: false
            )
        }
    }
}

func formatDurationMs(_ ms: Int64) -> String {
    guard ms > 0 else { return "0:00" }
    let totalSec = ms / 1000
    let hours = totalSec / 3600
    let mins = (totalSec % 3600) / 60
    let secs = totalSec % 60
    if hours > 0 {
        return String(format: "%d:%02d:%02d", hours, mins, secs)
    }
    return String(format: "%d:%02d", mins, secs)
}

func formatTotalDurationMs(_ ms: Int64) -> String {
    guard ms > 0 else { return "0m" }
    let totalMin = ms / 60_000
    let hours = totalMin / 60
    let mins = totalMin % 60
    if hours > 0 && mins > 0 { return "\(hours)h \(mins)m" }
    if hours > 0 { return "\(hours)h" }
    return "\(max(1, mins))m"
}

struct ShareSheet: UIViewControllerRepresentable {
    let items: [Any]

    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: items, applicationActivities: nil)
    }

    func updateUIViewController(_ uiViewController: UIActivityViewController, context: Context) {}
}
