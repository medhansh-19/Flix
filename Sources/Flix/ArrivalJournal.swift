import Foundation

struct ArrivalRecord: Codable {
    let id: UUID
    let owner: UUID
    let name: String
    let byteCount: Int
    let sha256: String
    let kind: ArrivalKind
    let openInSafari: Bool?
    let offeredLandingX: Double?
    let landingX: Double?
    let state: String
    let updatedAt: Date
    let receivedAt: Date?
    let original: String?
    let originalName: String?
    let link: URL?
    let preview: Data?
}

struct ArrivalJournal {
    let directory: URL

    func save(_ record: ArrivalRecord) throws {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true,
                                                attributes: [.posixPermissions: 0o700])
        let data = try PropertyListEncoder().encode(record)
        let url = directory.appendingPathComponent(record.id.uuidString).appendingPathExtension("plist")
        try data.write(to: url, options: .atomic)
        try FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: url.path)
    }

    func load() throws -> [ArrivalRecord] {
        guard FileManager.default.fileExists(atPath: directory.path) else { return [] }
        let files = try FileManager.default.contentsOfDirectory(at: directory,
            includingPropertiesForKeys: [.fileSizeKey, .isSymbolicLinkKey])
        return try files.filter { $0.pathExtension == "plist" }.prefix(4096).compactMap { url in
            let attributes = try url.resourceValues(forKeys: [.fileSizeKey, .isSymbolicLinkKey])
            guard attributes.isSymbolicLink != true,
                  let size = attributes.fileSize, size <= 1024 * 1024,
                  let id = UUID(uuidString: url.deletingPathExtension().lastPathComponent),
                  let record = try? PropertyListDecoder().decode(ArrivalRecord.self, from: Data(contentsOf: url)),
                  id == record.id else { return nil }
            return record
        }
    }

    func remove(_ id: UUID) {
        try? FileManager.default.removeItem(at: directory.appendingPathComponent(id.uuidString).appendingPathExtension("plist"))
    }
}
