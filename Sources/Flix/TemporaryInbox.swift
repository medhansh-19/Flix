import Foundation

struct InboxFile: Sendable {
    let url: URL
    let name: String
    let receivedAt: Date
}

// An open descriptor keeps the verified original available after its inbox entry is removed.
final class InboxFileSnapshot: @unchecked Sendable {
    private let source: FileHandle
    private let lock = NSLock()

    init(file: InboxFile) throws {
        source = try FileHandle(forReadingFrom: file.url)
    }

    func write(to destination: URL, replacing: Bool = false) throws {
        let temporary = destination.deletingLastPathComponent()
            .appendingPathComponent(".flix-\(UUID().uuidString).partial")
        let descriptor = open(temporary.path, O_WRONLY | O_CREAT | O_EXCL, S_IRUSR | S_IWUSR)
        guard descriptor >= 0 else { throw Self.systemError() }
        let output = FileHandle(fileDescriptor: descriptor, closeOnDealloc: true)
        defer { try? FileManager.default.removeItem(at: temporary) }

        try lock.withLock {
            try source.seek(toOffset: 0)
            guard fcopyfile(source.fileDescriptor, descriptor, nil, copyfile_flags_t(COPYFILE_DATA)) == 0 else {
                throw Self.systemError()
            }
        }
        try output.close()
        let result = replacing ? rename(temporary.path, destination.path)
            : renamex_np(temporary.path, destination.path, UInt32(RENAME_EXCL))
        guard result == 0 else { throw Self.systemError() }
    }

    private static func systemError() -> POSIXError {
        POSIXError(POSIXErrorCode(rawValue: errno) ?? .EIO)
    }
}

struct TemporaryInbox: Sendable {
    static let lifetime: TimeInterval = 24 * 60 * 60

    private var files: FileManager { .default }
    private let directory: URL

    init(directory: URL = FileManager.default.temporaryDirectory.appendingPathComponent(
        "Flix-Inbox", isDirectory: true
    )) {
        self.directory = directory
    }

    func stage(_ data: Data, named name: String) throws -> InboxFile {
        try prepare()
        let url = directory.appendingPathComponent(UUID().uuidString).appendingPathExtension((name as NSString).pathExtension.lowercased())
        try data.write(to: url, options: .atomic)
        return InboxFile(url: url, name: name, receivedAt: .now)
    }

    func restore(filename: String, named name: String, receivedAt: Date) -> InboxFile? {
        guard (filename as NSString).lastPathComponent == filename,
              UUID(uuidString: (filename as NSString).deletingPathExtension) != nil,
              [ArrivalKind.screenshot, .video, .document].contains(where: {
                  $0.fileExtensions.contains((filename as NSString).pathExtension)
              }) else { return nil }
        let url = directory.appendingPathComponent(filename)
        guard let values = try? url.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey]),
              values.isRegularFile == true, values.isSymbolicLink != true else { return nil }
        return InboxFile(url: url, name: name, receivedAt: receivedAt)
    }

    func discard(_ item: InboxFile) throws {
        try remove(item.url)
    }

    func beginUpload() throws -> (URL, FileHandle) {
        try prepare()
        let url = directory.appendingPathComponent(UUID().uuidString).appendingPathExtension("partial")
        let descriptor = open(url.path, O_WRONLY | O_CREAT | O_EXCL, S_IRUSR | S_IWUSR)
        guard descriptor >= 0 else { throw CocoaError(.fileWriteUnknown) }
        return (url, FileHandle(fileDescriptor: descriptor, closeOnDealloc: true))
    }

    func availableBytes() throws -> Int? {
        try prepare()
        return try directory.resourceValues(forKeys: [.volumeAvailableCapacityKey]).volumeAvailableCapacity
    }

    func finishUpload(at partial: URL, named name: String, extension fileExtension: String) throws
        -> InboxFile {
        let destination = partial.deletingPathExtension().appendingPathExtension(fileExtension)
        try files.moveItem(at: partial, to: destination)
        return InboxFile(url: destination, name: name, receivedAt: .now)
    }

    func discardUpload(at url: URL) throws {
        try remove(url)
    }

    func removeAbandonedUploads() throws {
        try prepare()
        for url in try files.contentsOfDirectory(at: directory, includingPropertiesForKeys: [.isRegularFileKey])
        where url.pathExtension == "partial" && UUID(uuidString: url.deletingPathExtension().lastPathComponent) != nil {
            if try url.resourceValues(forKeys: [.isRegularFileKey]).isRegularFile == true {
                try remove(url)
            }
        }
    }

    func removeExpired(at date: Date = .now, preserving current: [URL] = []) throws {
        try prepare()
        let keys: Set<URLResourceKey> = [.isRegularFileKey, .contentModificationDateKey]
        let candidates = try files.contentsOfDirectory(
            at: directory,
            includingPropertiesForKeys: Array(keys)
        )
        let cutoff = date.addingTimeInterval(-Self.lifetime)
        var firstError: (any Error)?
        let preservedPaths = Set(current.map { $0.standardizedFileURL.path })
        for file in candidates where !preservedPaths.contains(file.standardizedFileURL.path) {
            guard [ArrivalKind.screenshot, .video, .document].contains(where: {
                    $0.fileExtensions.contains(file.pathExtension)
                  }),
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
