import Foundation

struct IncomingScreenshot {
    let url: URL
    let name: String
    let receivedAt: Date
}

struct TemporaryInbox {
    static let lifetime: TimeInterval = 24 * 60 * 60

    private let files = FileManager.default
    private let directory: URL

    init(directory: URL = FileManager.default.temporaryDirectory.appendingPathComponent(
        "Flix-Inbox", isDirectory: true
    )) {
        self.directory = directory
    }

    func stage(_ data: Data, named name: String) throws -> IncomingScreenshot {
        try prepare()
        let url = directory.appendingPathComponent(UUID().uuidString).appendingPathExtension("png")
        try data.write(to: url, options: .atomic)
        return IncomingScreenshot(url: url, name: name, receivedAt: .now)
    }

    func discard(_ item: IncomingScreenshot) throws {
        try remove(item.url)
    }

    func removeExpired(at date: Date = .now, preserving current: URL? = nil) throws {
        try prepare()
        let keys: Set<URLResourceKey> = [.isRegularFileKey, .contentModificationDateKey]
        let candidates = try files.contentsOfDirectory(
            at: directory,
            includingPropertiesForKeys: Array(keys)
        )
        let cutoff = date.addingTimeInterval(-Self.lifetime)
        var firstError: (any Error)?
        let preservedPath = current?.standardizedFileURL.path
        for file in candidates where file.standardizedFileURL.path != preservedPath {
            guard file.pathExtension == "png",
                  UUID(uuidString: file.deletingPathExtension().lastPathComponent) != nil
            else { continue }

            do {
                let values = try file.resourceValues(forKeys: keys)
                if values.isRegularFile == true, let modified = values.contentModificationDate,
                   modified <= cutoff {
                    try remove(file)
                }
            } catch {
                if firstError == nil { firstError = error }
            }
        }
        if let firstError { throw firstError }
    }

    private func prepare() throws {
        try files.createDirectory(
            at: directory,
            withIntermediateDirectories: true,
            attributes: [.posixPermissions: 0o700]
        )
    }

    private func remove(_ url: URL) throws {
        do {
            try files.removeItem(at: url)
        } catch let error as CocoaError where error.code == .fileNoSuchFile {
            // System temporary-directory cleanup may already have removed the copy.
        }
    }
}
