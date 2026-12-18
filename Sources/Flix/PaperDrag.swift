import AppKit
import UniformTypeIdentifiers

// The promise owns a snapshot of the verified bytes. Finder can fulfill it
// after the drag session ends, even if the arrival is dismissed in the meantime.
final class PaperFilePromise: NSFilePromiseProvider, NSFilePromiseProviderDelegate {
    private let file: InboxFile
    private let original: InboxFileSnapshot
    private static let writes = OperationQueue()

    init(file: InboxFile) throws {
        self.file = file
        original = try InboxFileSnapshot(file: file)
        let type = UTType(filenameExtension: file.url.pathExtension) ?? .data
        super.init()
        fileType = type.identifier
        delegate = self
    }

    required init?(coder: NSCoder) { nil }

    override func writableTypes(for pasteboard: NSPasteboard) -> [NSPasteboard.PasteboardType] {
        super.writableTypes(for: pasteboard) + [.fileURL]
    }

    override func pasteboardPropertyList(forType type: NSPasteboard.PasteboardType) -> Any? {
        if type == .fileURL { return file.url.absoluteString }
        return super.pasteboardPropertyList(forType: type)
    }

    func filePromiseProvider(_ filePromiseProvider: NSFilePromiseProvider, fileNameForType fileType: String) -> String {
        file.name
    }

    func operationQueue(for filePromiseProvider: NSFilePromiseProvider) -> OperationQueue {
        Self.writes
    }

    func filePromiseProvider(_ filePromiseProvider: NSFilePromiseProvider, writePromiseTo url: URL,
                             completionHandler: @escaping (Error?) -> Void) {
        var coordinationError: NSError?
        var writeError: (any Error)?
        NSFileCoordinator().coordinate(writingItemAt: url, options: [], error: &coordinationError) { destination in
            do { try original.write(to: destination) }
            catch { writeError = error }
        }
        completionHandler(coordinationError ?? writeError)
    }
}

class PaperPreview: NSImageView, NSDraggingSource {
    var file: InboxFile? { didSet { window?.invalidateCursorRects(for: self) } }
    var dragImage: NSImage?
    var onDrag: ((Bool) -> Void)?
    var onFailure: ((any Error) -> Void)?
    private var mouseDownPoint: NSPoint?
    private var promise: PaperFilePromise?

    override var intrinsicContentSize: NSSize {
        NSSize(width: NSView.noIntrinsicMetric, height: NSView.noIntrinsicMetric)
    }

    override func acceptsFirstMouse(for event: NSEvent?) -> Bool { true }

    override func resetCursorRects() {
        super.resetCursorRects()
        if file != nil { addCursorRect(bounds, cursor: .openHand) }
    }

    override func mouseDown(with event: NSEvent) {
        mouseDownPoint = file == nil ? nil : event.locationInWindow
    }

    override func mouseUp(with event: NSEvent) { mouseDownPoint = nil }

    override func mouseDragged(with event: NSEvent) {
        guard let file, let mouseDownPoint, let image = image ?? dragImage, promise == nil,
              hypot(event.locationInWindow.x - mouseDownPoint.x,
                    event.locationInWindow.y - mouseDownPoint.y) >= 5 else { return }
        self.mouseDownPoint = nil
        do {
            let provider = try PaperFilePromise(file: file)
            promise = provider
            let item = NSDraggingItem(pasteboardWriter: provider)
            let scale = min(152 / max(image.size.width, image.size.height), 1)
            let size = NSSize(width: max(1, image.size.width * scale), height: max(1, image.size.height * scale))
            let point = convert(event.locationInWindow, from: nil)
            item.setDraggingFrame(NSRect(x: point.x - size.width / 2, y: point.y - size.height / 2,
                                         width: size.width, height: size.height), contents: image)
            onDrag?(true)
            beginDraggingSession(with: [item], event: event, source: self)
        } catch {
            onFailure?(error)
        }
    }

    func draggingSession(_ session: NSDraggingSession,
                         sourceOperationMaskFor context: NSDraggingContext) -> NSDragOperation {
        context == .outsideApplication ? .copy : []
    }

    func draggingSession(_ session: NSDraggingSession, endedAt screenPoint: NSPoint, operation: NSDragOperation) {
        promise = nil
        onDrag?(false)
    }
}
