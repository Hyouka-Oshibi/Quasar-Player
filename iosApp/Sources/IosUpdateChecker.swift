import Foundation
import Compression
import QuasarIosUI

enum IosUpdateChecker {
    private static let repoSlug = "Hyouka-Oshibi/Quasar-Player"
    private static let apiUrl = URL(string: "https://api.github.com/repos/\(repoSlug)/releases/latest")!
    private static let webLatestUrl = URL(string: "https://github.com/\(repoSlug)/releases/latest")!

    static var currentAppVersion: String {
        (Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String)?
            .trimmingCharacters(in: .whitespacesAndNewlines) ?? "0.10.3"
    }

    static func checkLatestRelease() async -> (IosAppReleaseInfo?, String) {
        let localVer = currentAppVersion
        do {
            var req = URLRequest(url: apiUrl)
            req.timeoutInterval = 15
            req.setValue("application/vnd.github+json", forHTTPHeaderField: "Accept")
            req.setValue("QuasarPlayer-iOS/\(localVer)", forHTTPHeaderField: "User-Agent")

            let (data, response) = try await URLSession.shared.data(for: req)
            let status = (response as? HTTPURLResponse)?.statusCode ?? 0

            if status == 403 || status == 429 {
                return await checkLatestReleaseViaWebFallback(localVersion: localVer)
            }
            guard (200...299).contains(status) else {
                return (nil, "GitHub API returned HTTP \(status)")
            }
            guard let json = try JSONSerialization.jsonObject(with: data) as? [String: Any],
                  let tag = (json["tag_name"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines),
                  !tag.isEmpty else {
                return (nil, "Invalid release metadata")
            }

            let name = (json["name"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines)
            let body = (json["body"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            let htmlUrl = (json["html_url"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines)
                ?? webLatestUrl.absoluteString

            if isRemoteNewer(local: localVer, remote: tag) {
                let info = IosAppReleaseInfo(
                    tagName: tag,
                    releaseName: (name?.isEmpty == false ? name! : tag),
                    releaseNotes: body,
                    htmlUrl: htmlUrl
                )
                return (info, "Update available: \(normalizeTag(tag))")
            } else {
                return (nil, "Up to date (\(normalizeTag(localVer)))")
            }
        } catch {
            return (nil, error.localizedDescription)
        }
    }

    private static func checkLatestReleaseViaWebFallback(localVersion: String) async -> (IosAppReleaseInfo?, String) {
        do {
            var req = URLRequest(url: webLatestUrl)
            req.timeoutInterval = 15
            req.setValue("QuasarPlayer-iOS/\(localVersion)", forHTTPHeaderField: "User-Agent")
            let (_, response) = try await URLSession.shared.data(for: req)
            guard let http = response as? HTTPURLResponse, (200...399).contains(http.statusCode),
                  let finalUrl = http.url?.absoluteString else {
                return (nil, "GitHub returned an unexpected response")
            }
            guard let tagRange = finalUrl.range(of: "/releases/tag/") else {
                return (nil, "Could not determine latest release tag")
            }
            let rawTag = String(finalUrl[tagRange.upperBound...])
            let tag = rawTag.components(separatedBy: "?").first?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            guard !tag.isEmpty else {
                return (nil, "Could not determine latest release tag")
            }

            if isRemoteNewer(local: localVersion, remote: tag) {
                let info = IosAppReleaseInfo(
                    tagName: tag,
                    releaseName: "Version \(tag)",
                    releaseNotes: "New release \(tag) available on GitHub.",
                    htmlUrl: finalUrl
                )
                return (info, "Update available: \(normalizeTag(tag))")
            } else {
                return (nil, "Up to date (\(normalizeTag(localVersion)))")
            }
        } catch {
            return (nil, error.localizedDescription)
        }
    }

    private static func normalizeTag(_ raw: String) -> String {
        let clean = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            .replacingOccurrences(of: "^[vV]", with: "", options: .regularExpression)
        return clean.isEmpty ? raw : "v\(clean)"
    }

    static func isRemoteNewer(local: String, remote: String) -> Bool {
        let lParts = parseVersionParts(local)
        let rParts = parseVersionParts(remote)
        let maxLen = max(lParts.count, rParts.count)
        for i in 0..<maxLen {
            let l = i < lParts.count ? lParts[i] : 0
            let r = i < rParts.count ? rParts[i] : 0
            if r != l { return r > l }
        }
        return false
    }

    private static func parseVersionParts(_ raw: String) -> [Int] {
        let cleaned = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            .replacingOccurrences(of: "^[vV]", with: "", options: .regularExpression)
            .components(separatedBy: "-").first ?? ""
        return cleaned.components(separatedBy: ".").map { Int($0) ?? 0 }
    }
}

/// Minimal zero-dependency ZIP extractor for pure-Python `.whl` archives using Apple's Compression framework.
enum MinimalWheelExtractor {
    enum ZipError: Error, LocalizedError {
        case invalidArchive
        case unsupportedCompression(UInt16)
        case decompressionFailed(String)

        var errorDescription: String? {
            switch self {
            case .invalidArchive: return "Invalid wheel archive"
            case .unsupportedCompression(let m): return "Unsupported zip method \(m)"
            case .decompressionFailed(let f): return "Failed to decompress \(f)"
            }
        }
    }

    private static func u16(_ data: Data, _ offset: Int) -> UInt16 {
        UInt16(data[offset]) | (UInt16(data[offset + 1]) << 8)
    }

    private static func u32(_ data: Data, _ offset: Int) -> UInt32 {
        UInt32(data[offset])
            | (UInt32(data[offset + 1]) << 8)
            | (UInt32(data[offset + 2]) << 16)
            | (UInt32(data[offset + 3]) << 24)
    }

    /// Extracts all files whose path begins with `prefix` (e.g. `"yt_dlp/"`) into `destinationDir`.
    static func extractPrefix(_ prefix: String, from zipData: Data, to destinationDir: URL) throws -> Int {
        guard zipData.count >= 22 else { throw ZipError.invalidArchive }

        // Locate End of Central Directory signature 0x06054b50
        let minEocd = max(0, zipData.count - 65557)
        var eocdOffset = -1
        var i = zipData.count - 22
        while i >= minEocd {
            if u32(zipData, i) == 0x06054b50 {
                eocdOffset = i
                break
            }
            i -= 1
        }
        guard eocdOffset >= 0 else { throw ZipError.invalidArchive }

        let totalEntries = Int(u16(zipData, eocdOffset + 10))
        let cdOffset = Int(u32(zipData, eocdOffset + 16))
        guard cdOffset >= 0 && cdOffset < zipData.count else { throw ZipError.invalidArchive }

        let fm = FileManager.default
        var cursor = cdOffset
        var extractedCount = 0

        for _ in 0..<totalEntries {
            guard cursor + 46 <= zipData.count, u32(zipData, cursor) == 0x02014b50 else {
                throw ZipError.invalidArchive
            }
            let method = u16(zipData, cursor + 10)
            let compSize = Int(u32(zipData, cursor + 20))
            let uncompSize = Int(u32(zipData, cursor + 24))
            let nameLen = Int(u16(zipData, cursor + 28))
            let extraLen = Int(u16(zipData, cursor + 30))
            let commentLen = Int(u16(zipData, cursor + 32))
            let localHeaderOffset = Int(u32(zipData, cursor + 42))

            let nameStart = cursor + 46
            let nameEnd = nameStart + nameLen
            guard nameEnd <= zipData.count else { throw ZipError.invalidArchive }
            let entryName = String(data: zipData[nameStart..<nameEnd], encoding: .utf8) ?? ""
            cursor = nameEnd + extraLen + commentLen

            guard entryName.hasPrefix(prefix),
                  !entryName.hasSuffix("/"),
                  !entryName.contains("..") else {
                continue
            }

            guard localHeaderOffset + 30 <= zipData.count,
                  u32(zipData, localHeaderOffset) == 0x04034b50 else {
                throw ZipError.invalidArchive
            }
            let localNameLen = Int(u16(zipData, localHeaderOffset + 26))
            let localExtraLen = Int(u16(zipData, localHeaderOffset + 28))
            let payloadStart = localHeaderOffset + 30 + localNameLen + localExtraLen
            let payloadEnd = payloadStart + compSize
            guard payloadEnd <= zipData.count else { throw ZipError.invalidArchive }

            let fileData: Data
            if method == 0 {
                fileData = zipData[payloadStart..<payloadEnd]
            } else if method == 8 {
                if uncompSize == 0 {
                    fileData = Data()
                } else {
                    var dst = Data(count: uncompSize)
                    let decodedSize = dst.withUnsafeMutableBytes { dstBuf -> Int in
                        zipData.withUnsafeBytes { srcBuf -> Int in
                            guard let dstBase = dstBuf.bindMemory(to: UInt8.self).baseAddress,
                                  let srcBase = srcBuf.bindMemory(to: UInt8.self).baseAddress else {
                                return 0
                            }
                            return compression_decode_buffer(
                                dstBase,
                                uncompSize,
                                srcBase.advanced(by: payloadStart),
                                compSize,
                                nil,
                                COMPRESSION_ZLIB
                            )
                        }
                    }
                    guard decodedSize == uncompSize else {
                        throw ZipError.decompressionFailed(entryName)
                    }
                    fileData = dst
                }
            } else {
                throw ZipError.unsupportedCompression(method)
            }

            let outURL = destinationDir.appendingPathComponent(entryName)
            try fm.createDirectory(at: outURL.deletingLastPathComponent(), withIntermediateDirectories: true)
            try fileData.write(to: outURL, options: .atomic)
            extractedCount += 1
        }
        return extractedCount
    }
}
