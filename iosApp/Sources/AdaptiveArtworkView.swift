import SwiftUI
import UIKit
import QuasarShared

final class IosArtworkCache {
    static let shared = IosArtworkCache()
    private let cache = NSCache<NSString, UIImage>()

    private init() {
        cache.countLimit = 48
    }

    func image(path: String, maxDim: Int, trimLetterbox: Bool) -> UIImage? {
        let key = "\(maxDim)|\(trimLetterbox ? "T" : "F")|\(path)" as NSString
        return cache.object(forKey: key)
    }

    func load(path: String, maxDim: Int, trimLetterbox: Bool) async -> UIImage? {
        let key = "\(maxDim)|\(trimLetterbox ? "T" : "F")|\(path)" as NSString
        if let existing = cache.object(forKey: key) { return existing }

        return await Task.detached(priority: .userInitiated) {
            guard let raw = UIImage(contentsOfFile: path), let cg = raw.cgImage else { return nil }
            let processed: UIImage
            if trimLetterbox, let trimmed = Self.trimLetterboxIfNeeded(cgImage: cg, maxDim: maxDim) {
                processed = trimmed
            } else {
                processed = Self.downscale(cgImage: cg, maxDim: maxDim) ?? raw
            }
            self.cache.setObject(processed, forKey: key)
            return processed
        }.value
    }

    private static func downscale(cgImage: CGImage, maxDim: Int) -> UIImage? {
        let w = cgImage.width
        let h = cgImage.height
        guard w > 0, h > 0 else { return nil }
        let largest = max(w, h)
        if largest <= maxDim { return UIImage(cgImage: cgImage) }
        let scale = CGFloat(maxDim) / CGFloat(largest)
        let dstW = max(1, Int(CGFloat(w) * scale))
        let dstH = max(1, Int(CGFloat(h) * scale))
        let colorSpace = CGColorSpaceCreateDeviceRGB()
        guard let ctx = CGContext(
            data: nil,
            width: dstW,
            height: dstH,
            bitsPerComponent: 8,
            bytesPerRow: dstW * 4,
            space: colorSpace,
            bitmapInfo: CGImageAlphaInfo.premultipliedFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue
        ) else { return UIImage(cgImage: cgImage) }
        ctx.interpolationQuality = .high
        ctx.draw(cgImage, in: CGRect(x: 0, y: 0, width: dstW, height: dstH))
        guard let out = ctx.makeImage() else { return UIImage(cgImage: cgImage) }
        return UIImage(cgImage: out)
    }

    private static func trimLetterboxIfNeeded(cgImage: CGImage, maxDim: Int) -> UIImage? {
        let srcW = cgImage.width
        let srcH = cgImage.height
        guard srcW >= 48, srcH >= 48 else { return downscale(cgImage: cgImage, maxDim: maxDim) }

        let sampleScale = min(1.0, 192.0 / Double(max(srcW, srcH)))
        let sampleW = max(48, Int(Double(srcW) * sampleScale))
        let sampleH = max(48, Int(Double(srcH) * sampleScale))

        var pixels = [UInt32](repeating: 0, count: sampleW * sampleH)
        let colorSpace = CGColorSpaceCreateDeviceRGB()
        let ok = pixels.withUnsafeMutableBytes { rawBuf -> Bool in
            guard let ctx = CGContext(
                data: rawBuf.baseAddress,
                width: sampleW,
                height: sampleH,
                bitsPerComponent: 8,
                bytesPerRow: sampleW * 4,
                space: colorSpace,
                bitmapInfo: CGImageAlphaInfo.premultipliedFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue
            ) else { return false }
            ctx.draw(cgImage, in: CGRect(x: 0, y: 0, width: sampleW, height: sampleH))
            return true
        }
        guard ok else { return downscale(cgImage: cgImage, maxDim: maxDim) }

        let bounds = ArtworkAspectHelper.shared.detectLetterboxCrop(
            width: Int32(sampleW),
            height: Int32(sampleH)
        ) { x, y in
            let ix = max(0, min(sampleW - 1, Int(x.int32Value)))
            let iy = max(0, min(sampleH - 1, Int(y.int32Value)))
            let bgra = pixels[iy * sampleW + ix]
            return KotlinInt(int: Int32(bitPattern: bgra))
        }

        if bounds.isFullFrame {
            return downscale(cgImage: cgImage, maxDim: maxDim)
        }

        let invX = Double(srcW) / Double(sampleW)
        let invY = Double(srcH) / Double(sampleH)
        let cropRect = CGRect(
            x: Double(bounds.left) * invX,
            y: Double(bounds.top) * invY,
            width: Double(bounds.width) * invX,
            height: Double(bounds.height) * invY
        ).integral

        if let cropped = cgImage.cropping(to: cropRect) {
            return downscale(cgImage: cropped, maxDim: maxDim)
        }
        return downscale(cgImage: cgImage, maxDim: maxDim)
    }
}

/// Square compact thumbnail for Library, Playlists, Search, and Sync rows.
struct CompactTrackArtView: View {
    let artworkPath: String?
    let size: CGFloat
    var cornerRadius: CGFloat = 8

    @Environment(\.colorScheme) private var scheme
    @Environment(\.scenePhase) private var scenePhase
    @State private var image: UIImage? = nil

    var body: some View {
        let colors = QuasarColors.forScheme(scheme)
        ZStack {
            colors.surfaceVariant
            if let img = image {
                Image(uiImage: img)
                    .resizable()
                    .scaledToFill()
            } else {
                Image(systemName: "music.note")
                    .font(.system(size: size * 0.42))
                    .foregroundColor(colors.onSurfaceVariant.opacity(0.75))
            }
        }
        .frame(width: size, height: size)
        .clipShape(RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
        .task(id: "\(artworkPath ?? "")|\(scenePhase == .active)") {
            guard scenePhase == .active else { return }
            guard let path = artworkPath, !path.isEmpty else {
                image = nil
                return
            }
            if let cached = IosArtworkCache.shared.image(path: path, maxDim: 160, trimLetterbox: false) {
                image = cached
            } else {
                image = await IosArtworkCache.shared.load(path: path, maxDim: 160, trimLetterbox: false)
            }
        }
    }
}

/// Adaptive hero artwork supporting vertical, square, and horizontal thumbnails with
/// shared letterbox trimming and strict foreground-only decoding/animation gating.
struct AdaptiveHeroArtView: View {
    let artworkPath: String?
    let aspectMode: ArtworkAspectMode
    let maxWidth: CGFloat
    let maxHeight: CGFloat

    @Environment(\.colorScheme) private var scheme
    @Environment(\.scenePhase) private var scenePhase

    @State private var activePath: String? = nil
    @State private var heroImage: UIImage? = nil
    @State private var aspectRatio: CGFloat = 1.0

    private var trimLetterbox: Bool { aspectMode == .adaptive }

    var body: some View {
        let colors = QuasarColors.forScheme(scheme)
        let fitted = ArtworkAspectHelper.shared.fitBoxSize(
            maxWidth: Float(maxWidth),
            maxHeight: Float(maxHeight),
            aspectRatio: Float(aspectRatio)
        )
        let cardW = CGFloat(fitted.first?.floatValue ?? Float(min(maxWidth, maxHeight)))
        let cardH = CGFloat(fitted.second?.floatValue ?? Float(min(maxWidth, maxHeight)))

        // Fixed bounding container keeps title & playback controls stationary across aspect changes
        ZStack {
            ZStack {
                colors.surfaceVariant
                if let img = heroImage {
                    Image(uiImage: img)
                        .resizable()
                        .scaledToFill()
                } else {
                    Image(systemName: "music.note")
                        .font(.system(size: min(cardW, cardH) * 0.34))
                        .foregroundColor(colors.onSurfaceVariant.opacity(0.75))
                }
            }
            .frame(width: cardW, height: cardH)
            .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .stroke(colors.isDark ? Color.white.opacity(0.11) : colors.outlineVariant, lineWidth: 1)
            )
            .shadow(color: colors.primary.opacity(colors.isDark ? 0.32 : 0.16), radius: 20, y: 10)
            .animation(.easeInOut(duration: 0.30), value: aspectRatio)
        }
        .frame(width: maxWidth, height: maxHeight)
        .task(id: "\(artworkPath ?? "")|\(aspectMode.name)|\(scenePhase == .active)") {
            guard scenePhase == .active else { return }
            activePath = artworkPath
            guard let path = activePath, !path.isEmpty else {
                heroImage = nil
                aspectRatio = 1.0
                return
            }
            let loaded: UIImage?
            if let cached = IosArtworkCache.shared.image(path: path, maxDim: 768, trimLetterbox: trimLetterbox) {
                loaded = cached
            } else {
                loaded = await IosArtworkCache.shared.load(path: path, maxDim: 768, trimLetterbox: trimLetterbox)
            }
            heroImage = loaded
            if let img = loaded, let cg = img.cgImage {
                let r = ArtworkAspectHelper.shared.computeDisplayAspectRatio(
                    width: Int32(cg.width),
                    height: Int32(cg.height),
                    mode: aspectMode
                )
                aspectRatio = CGFloat(r)
            } else {
                aspectRatio = 1.0
            }
        }
    }
}
