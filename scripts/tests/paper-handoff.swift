import AppKit

@main
struct HandoffChecks {
    @MainActor static func main() throws {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        let inbox = TemporaryInbox(directory: folder)
        let bytes = Data((0..<8192).map { UInt8($0 % 251) })
        let file = try inbox.stage(bytes, named: "Example.pdf")
        let promise = try PaperFilePromise(file: file)
        precondition(file.url.pathExtension == "pdf")
        precondition(promise.filePromiseProvider(promise, fileNameForType: "com.adobe.pdf") == file.name)
        precondition(promise.writableTypes(for: .general).contains(.fileURL))
        precondition(promise.pasteboardPropertyList(forType: .fileURL) as? String == file.url.absoluteString)
        try inbox.discard(file)
        precondition(!FileManager.default.fileExists(atPath: file.url.path))

        let exported = folder.appendingPathComponent("Example.pdf")
        var completed = false
        promise.filePromiseProvider(promise, writePromiseTo: exported) { error in
            precondition(error == nil)
            completed = true
        }
        precondition(completed)
        precondition((try? Data(contentsOf: exported)) == bytes)
        var rejectedOverwrite = false
        promise.filePromiseProvider(promise, writePromiseTo: exported) { error in
            rejectedOverwrite = error != nil
        }
        precondition(rejectedOverwrite)
        precondition((try? Data(contentsOf: exported)) == bytes)

        let old = Date.now.addingTimeInterval(-TemporaryInbox.lifetime - 10)
        for name in ["Unattended.mp4", "Unattended.pdf", "Unattended.txt", "Unattended.png"] {
            let staged = try inbox.stage(bytes, named: name)
            try FileManager.default.setAttributes([.modificationDate: old], ofItemAtPath: staged.url.path)
            try inbox.removeExpired()
            precondition(!FileManager.default.fileExists(atPath: staged.url.path))
        }
        let preserved = try inbox.stage(bytes, named: "In use.mp4")
        try FileManager.default.setAttributes([.modificationDate: old], ofItemAtPath: preserved.url.path)
        try inbox.removeExpired(preserving: [preserved.url])
        precondition(FileManager.default.fileExists(atPath: preserved.url.path))
        print("File promise passed: exact bytes after source dismissal, file URL, filename and no overwrite.")
        print("Temporary inbox passed: mixed-file expiry and active-file preservation.")
    }
}
