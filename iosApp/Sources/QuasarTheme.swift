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
    let secondaryContainer: Color
    let onSecondaryContainer: Color
    let background: Color
    let surface: Color
    let surfaceLow: Color
    let surfaceContainer: Color
    let surfaceHigh: Color
    let surfaceVariant: Color
    let onSurface: Color
    let onSurfaceVariant: Color
    let outline: Color
    let outlineVariant: Color
    let error: Color
    let errorContainer: Color
    let onErrorContainer: Color
    let isDark: Bool

    static func forScheme(_ scheme: ColorScheme) -> QuasarColors {
        let p = QuasarPalette.shared
        if scheme == .dark {
            return QuasarColors(
                primary: Color(argb: p.DarkPrimary),
                onPrimary: Color(argb: p.DarkOnPrimary),
                primaryContainer: Color(argb: p.DarkPrimaryContainer),
                onPrimaryContainer: Color(argb: p.DarkOnPrimaryContainer),
                secondaryContainer: Color(argb: p.DarkSecondaryContainer),
                onSecondaryContainer: Color(argb: p.DarkOnSecondaryContainer),
                background: Color(argb: p.DarkBackground),
                surface: Color(argb: p.DarkSurface),
                surfaceLow: Color(argb: p.DarkSurfaceContainerLow),
                surfaceContainer: Color(argb: p.DarkSurfaceContainer),
                surfaceHigh: Color(argb: p.DarkSurfaceContainerHigh),
                surfaceVariant: Color(argb: p.DarkSurfaceVariant),
                onSurface: Color(argb: p.DarkOnSurface),
                onSurfaceVariant: Color(argb: p.DarkOnSurfaceVariant),
                outline: Color(argb: p.DarkOutline),
                outlineVariant: Color(argb: p.DarkOutlineVariant),
                error: Color(argb: p.DarkError),
                errorContainer: Color(argb: p.DarkErrorContainer),
                onErrorContainer: Color(argb: p.DarkOnErrorContainer),
                isDark: true
            )
        } else {
            return QuasarColors(
                primary: Color(argb: p.LightPrimary),
                onPrimary: Color(argb: p.LightOnPrimary),
                primaryContainer: Color(argb: p.LightPrimaryContainer),
                onPrimaryContainer: Color(argb: p.LightOnPrimaryContainer),
                secondaryContainer: Color(argb: p.LightSecondaryContainer),
                onSecondaryContainer: Color(argb: p.LightOnSecondaryContainer),
                background: Color(argb: p.LightBackground),
                surface: Color(argb: p.LightSurface),
                surfaceLow: Color(argb: p.LightSurfaceContainerLow),
                surfaceContainer: Color(argb: p.LightSurfaceContainer),
                surfaceHigh: Color(argb: p.LightSurfaceContainerHigh),
                surfaceVariant: Color(argb: p.LightSurfaceVariant),
                onSurface: Color(argb: p.LightOnSurface),
                onSurfaceVariant: Color(argb: p.LightOnSurfaceVariant),
                outline: Color(argb: p.LightOutline),
                outlineVariant: Color(argb: p.LightOutlineVariant),
                error: Color(argb: p.LightError),
                errorContainer: Color(argb: p.LightErrorContainer),
                onErrorContainer: Color(argb: p.LightOnErrorContainer),
                isDark: false
            )
        }
    }
}

// MARK: - Shared Quasar Material 3 Components (matching Android 1:1)

struct QuasarCard<Content: View>: View {
    let colors: QuasarColors
    var padding: CGFloat = 16
    var cornerRadius: CGFloat = 16
    var fill: Color? = nil
    @ViewBuilder let content: () -> Content

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            content()
        }
        .padding(padding)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(fill ?? colors.surfaceContainer)
        .clipShape(RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                .stroke(colors.outlineVariant.opacity(0.65), lineWidth: 1)
        )
    }
}

struct QuasarSearchField: View {
    let colors: QuasarColors
    let placeholder: String
    @Binding var text: String
    var onSubmit: (() -> Void)? = nil

    var body: some View {
        HStack(spacing: 10) {
            Image(systemName: "magnifyingglass")
                .font(.system(size: 15, weight: .medium))
                .foregroundColor(colors.onSurfaceVariant)

            TextField("", text: $text, prompt: Text(placeholder).foregroundColor(colors.onSurfaceVariant.opacity(0.75)))
                .foregroundColor(colors.onSurface)
                .font(.subheadline)
                .textInputAutocapitalization(.never)
                .disableAutocorrection(true)
                .submitLabel(.search)
                .onSubmit { onSubmit?() }

            if !text.isEmpty {
                Button {
                    text = ""
                } label: {
                    Image(systemName: "xmark.circle.fill")
                        .font(.system(size: 16))
                        .foregroundColor(colors.onSurfaceVariant)
                }
            }
        }
        .padding(.horizontal, 14)
        .frame(height: 46)
        .background(colors.surfaceLow)
        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 12, style: .continuous)
                .stroke(colors.outlineVariant.opacity(0.85), lineWidth: 1)
        )
    }
}

struct QuasarChipButton: View {
    let colors: QuasarColors
    let title: String
    var icon: String? = nil
    let selected: Bool
    var fullWidth: Bool = false
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 6) {
                if let icon {
                    Image(systemName: icon)
                        .font(.system(size: 13, weight: .semibold))
                }
                Text(title)
                    .font(.subheadline.weight(selected ? .semibold : .medium))
                    .lineLimit(1)
            }
            .foregroundColor(selected ? colors.onPrimaryContainer : colors.onSurfaceVariant)
            .padding(.horizontal, 14)
            .frame(height: 36)
            .frame(maxWidth: fullWidth ? .infinity : nil)
            .background(selected ? colors.primaryContainer : colors.surfaceLow)
            .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .stroke(selected ? colors.primary.opacity(0.7) : colors.outlineVariant.opacity(0.7), lineWidth: 1)
            )
        }
        .buttonStyle(.plain)
    }
}

struct QuasarPrimaryButton: View {
    let colors: QuasarColors
    let title: String
    var icon: String? = nil
    var disabled: Bool = false
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 7) {
                if let icon {
                    Image(systemName: icon).font(.system(size: 14, weight: .semibold))
                }
                Text(title).font(.subheadline.weight(.semibold))
            }
            .foregroundColor(colors.onPrimary)
            .padding(.horizontal, 16)
            .frame(height: 42)
            .frame(maxWidth: .infinity)
            .background(disabled ? colors.surfaceVariant : colors.primary)
            .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
        }
        .buttonStyle(.plain)
        .disabled(disabled)
        .opacity(disabled ? 0.55 : 1.0)
    }
}

struct QuasarTonalButton: View {
    let colors: QuasarColors
    let title: String
    var icon: String? = nil
    var disabled: Bool = false
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 7) {
                if let icon {
                    Image(systemName: icon).font(.system(size: 14, weight: .semibold))
                }
                Text(title).font(.subheadline.weight(.semibold))
            }
            .foregroundColor(colors.onSecondaryContainer)
            .padding(.horizontal, 14)
            .frame(height: 42)
            .frame(maxWidth: .infinity)
            .background(colors.secondaryContainer)
            .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
        }
        .buttonStyle(.plain)
        .disabled(disabled)
        .opacity(disabled ? 0.55 : 1.0)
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
