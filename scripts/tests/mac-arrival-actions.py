#!/usr/bin/env python3
"""Compile the production controller with same-file checks for copy/save outcomes."""
from pathlib import Path
import subprocess,tempfile
root=Path(__file__).resolve().parents[2]
sources=root/'Sources/Flix'
checks=r'''
@main struct ArrivalActionChecks {
    @MainActor static func main() async throws {
        _ = NSApplication.shared
        let controller = AppDelegate()
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: folder) }
        let data = try Data(contentsOf: URL(fileURLWithPath: CommandLine.arguments[1]))
        try await controller.verifyArrivalActions(data: data, folder: folder)
        print("Mac actions: successful copy/save dismiss; clipboard survives deletion; cancel/failure retain arrival.")
    }
}
extension AppDelegate {
    fileprivate func verifyArrivalActions(data: Data, folder: URL) async throws {
        let clipboard = NSPasteboard.general
        let savedClipboard: [[NSPasteboard.PasteboardType: Data]] = (clipboard.pasteboardItems ?? []).map { item in
            Dictionary(uniqueKeysWithValues: item.types.compactMap { type in item.data(forType: type).map { (type, $0) } })
        }
        defer {
            clipboard.clearContents()
            clipboard.writeObjects(savedClipboard.map { values in
                let item = NSPasteboardItem(); for (type, value) in values { item.setData(value, forType: type) }; return item
            })
        }
        func arrival() throws -> PaperCard {
            let file = try inbox.stage(data, named: "Action test.png")
            let card = PaperCard(id: UUID(), name: file.name, kind: .screenshot, landingX: 0.5, isDemo: true, controller: self)
            card.state = .ready(.file(file))
            cards.append(card)
            return card
        }
        let copied = try arrival()
        let copiedURL = copied.content!.file!.url
        copyItem(copied)
        precondition(!cards.contains { $0 === copied })
        precondition(!FileManager.default.fileExists(atPath: copiedURL.path))
        precondition(clipboard.data(forType: .png) == data, "Clipboard lost image after auto-dismiss")
        let shortNote = "Keep this line"
        let longNote = String(repeating: "An exact line that spans much of the note 📝\r\n", count: 100) + "  "
        let noteFile = try inbox.stage(Data(longNote.utf8), named: "Shared Text.txt")
        let note = PaperCard(id: UUID(), name: noteFile.name, kind: .text, landingX: 0.5,
                             isDemo: true, controller: self)
        let panel = PaperPanel(image: nil, name: noteFile.name, kind: .text, target: note)
        panel.setState(.ready(.text(noteFile, shortNote)), actionsAvailable: true, canDismiss: true)
        let available = CGSize(width: 1000, height: 700)
        let shortSize = panel.preferredSize(in: available)
        note.state = .ready(.text(noteFile, longNote))
        panel.setState(note.state, actionsAvailable: true, canDismiss: true)
        let longSize = panel.preferredSize(in: available)
        precondition(shortSize.width < longSize.width && shortSize.height < longSize.height)
        precondition(longSize.height == PaperPlacement.size.height)

        func photo(_ imageSize: CGSize, in space: CGSize = available) -> CGSize {
            let card = PaperCard(id: UUID(), name: "Photo", kind: .screenshot, landingX: 0.5,
                                 isDemo: true, controller: self)
            let panel = PaperPanel(image: NSImage(size: imageSize), name: card.name, kind: .screenshot, target: card)
            panel.setState(.receiving(receivedBytes: 1, byteCount: 10), actionsAvailable: false, canDismiss: true)
            let size = panel.preferredSize(in: space)
            panel.setFrame(NSRect(origin: .zero, size: size), display: false)
            let host = panel.contentView!
            host.layoutSubtreeIfNeeded()
            let preview = host.subviews[0].subviews.compactMap { $0 as? PaperPreview }.first!
            precondition(abs(preview.frame.width / preview.frame.height - imageSize.width / imageSize.height) < 0.02,
                         "Photo preview lost its aspect ratio")
            return size
        }
        let wide = photo(CGSize(width: 1600, height: 900))
        let tall = photo(CGSize(width: 900, height: 1600))
        precondition(wide.width > tall.width && wide.height < tall.height)
        let shortDisplay = CGSize(width: 500, height: 280)
        precondition(photo(CGSize(width: 900, height: 1600), in: shortDisplay).height <= shortDisplay.height)

        let link = PaperCard(id: UUID(), name: "Link", kind: .link, landingX: 0.5, isDemo: true, controller: self)
        let linkPanel = PaperPanel(image: nil, name: link.name, kind: .link, target: link)
        linkPanel.setState(.ready(.link(URL(string: "https://example.org")!)), actionsAvailable: true, canDismiss: true)
        let shortLink = linkPanel.preferredSize(in: available)
        let longURL = URL(string: "https://example.org/" + String(repeating: "another/segment/", count: 40))!
        linkPanel.setState(.ready(.link(longURL)), actionsAvailable: true, canDismiss: true)
        let longLink = linkPanel.preferredSize(in: available)
        precondition(shortLink.width < longLink.width && shortLink.height < longLink.height)
        precondition(longLink.height < PaperPlacement.size.height)
        cards.append(note)
        copyItem(note)
        precondition(!FileManager.default.fileExists(atPath: noteFile.url.path))
        precondition(clipboard.string(forType: .string).map { Data($0.utf8) } == Data(longNote.utf8))
        let saved = try arrival()
        let target = folder.appendingPathComponent("Export.png")
        try Data("Old contents".utf8).write(to: target)
        try await finishSave(saved, original: InboxFileSnapshot(file: saved.content!.file!), destination: target)
        precondition(!cards.contains { $0 === saved })
        let exported = try Data(contentsOf: target)
        precondition(exported == data)
        let cancelled = try arrival()
        try await finishSave(cancelled, original: InboxFileSnapshot(file: cancelled.content!.file!), destination: nil)
        precondition(cards.contains { $0 === cancelled })
        let failed = try arrival()
        try await finishSave(failed, original: InboxFileSnapshot(file: failed.content!.file!),
                             destination: folder.appendingPathComponent("missing/Export.png"))
        precondition(cards.contains { $0 === failed })
        let missing = try arrival()
        try inbox.discard(missing.content!.file!)
        copyItem(missing)
        precondition(cards.contains { $0 === missing })
        for card in cards { if let file = card.content?.file { try? inbox.discard(file) } }
    }
}
'''
with tempfile.TemporaryDirectory(prefix='flix-actions-') as temporary:
    directory=Path(temporary)
    combined=directory/'ControllerChecks.swift'
    combined.write_text((sources/'AppDelegate.swift').read_text()+'\n'+checks)
    files=[p for p in sources.glob('*.swift') if p.name not in ['AppDelegate.swift','main.swift']]
    subprocess.run(['xcrun','swiftc','-swift-version','6',*map(str,files),str(combined),'-o',str(directory/'checks')],check=True)
    subprocess.run([str(directory/'checks'),str(sources/'Resources/Demo Screenshot.png')],check=True)
