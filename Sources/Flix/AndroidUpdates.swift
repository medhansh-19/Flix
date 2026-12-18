import CryptoKit
import Foundation

struct AndroidRelease: Codable {
    let packageName: String
    let versionCode: Int
    let versionName: String
    let minSdk: Int
    let byteCount: Int
    let sha256: String
    let notes: String

    var json: [String: any Sendable] {
        ["available": true, "packageName": packageName, "versionCode": versionCode,
         "versionName": versionName, "minSdk": minSdk, "byteCount": byteCount,
         "sha256": sha256, "notes": notes]
    }

    var isValid: Bool {
        packageName == "com.flix.sender" && versionCode > 0 && minSdk >= 26 &&
        (1...128 * 1024 * 1024).contains(byteCount) && (1...80).contains(versionName.utf8.count) &&
        notes.utf8.count <= 8192 && AndroidUpdates.validHash(sha256)
    }
}

final class AndroidUpdates {
    let directory: URL
    private var cachedManifest: Data?
    private var cached: AndroidRelease?

    init(directory: URL) { self.directory = directory }

    static func validHash(_ hash: String) -> Bool {
        hash.utf8.count == 64 && hash.utf8.allSatisfy { (48...57).contains($0) || (97...102).contains($0) }
    }

    func latest() -> AndroidRelease? {
        let file = directory.appendingPathComponent("latest.json")
        guard let attributes = try? file.resourceValues(forKeys: [.fileSizeKey]),
              let size = attributes.fileSize, size <= 32 * 1024,
              let bytes = try? Data(contentsOf: file) else { return nil }
        if bytes == cachedManifest { return cached }
        guard let release = try? JSONDecoder().decode(AndroidRelease.self, from: bytes), release.isValid,
              let download = download(hash: release.sha256), download.byteCount == release.byteCount,
              let apk = try? Data(contentsOf: download.url, options: .mappedIfSafe),
              digestHex(SHA256.hash(data: apk)) == release.sha256 else { return nil }
        cachedManifest = bytes
        cached = release
        return release
    }

    func download(hash: String) -> HTTPDownload? {
        guard Self.validHash(hash) else { return nil }
        let url = directory.appendingPathComponent("objects", isDirectory: true)
            .appendingPathComponent(hash).appendingPathExtension("apk")
        guard let values = try? url.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey, .fileSizeKey]),
              values.isRegularFile == true, values.isSymbolicLink != true,
              let size = values.fileSize, (1...128 * 1024 * 1024).contains(size) else { return nil }
        return HTTPDownload(url: url, byteCount: size)
    }
}
