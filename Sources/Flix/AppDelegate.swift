import AppKit
import OSLog
import UniformTypeIdentifiers

@MainActor
final class AppDelegate: NSObject, NSApplicationDelegate {
    private let inbox = TemporaryInbox()
    private let logger = Logger(subsystem: "dev.flix.mac", category: "preview")
    private var statusItem: NSStatusItem?
    private var activeScreenshot: IncomingScreenshot?
    private var preview: PaperPanel?
    private var savePanel: NSSavePanel?
    private var cleanupTimer: Timer?
    private var showAction: NSMenuItem?
    private var previewActions: [NSMenuItem] = []
    private var quitAction: NSMenuItem?
    private var errorItem: NSMenuItem?

    func applicationDidFinishLaunching(_ notification: Notification) {
        NSApp.setActivationPolicy(.accessory)
        installMenu()
        cleanInbox()

        let timer = Timer(timeInterval: 60, target: self, selector: #selector(cleanInbox),
                          userInfo: nil, repeats: true)
        RunLoop.main.add(timer, forMode: .common)
        cleanupTimer = timer

        let arguments = CommandLine.arguments
        if let index = arguments.firstIndex(of: "--demo-after"),
           arguments.indices.contains(index + 1),
           let delay = TimeInterval(arguments[index + 1]), delay.isFinite, delay >= 0 {
            DispatchQueue.main.asyncAfter(deadline: .now() + delay) { [weak self] in
                self?.showDemoScreenshot()
            }
        }
    }

    func applicationWillTerminate(_ notification: Notification) {
        cleanupTimer?.invalidate()
        if let item = activeScreenshot {
            do { try inbox.discard(item) }
            catch { logger.error("Could not clean up the inbox on quit: \(error.localizedDescription)") }
        }
    }

    private func installMenu() {
        let status = NSStatusBar.system.statusItem(withLength: NSStatusItem.squareLength)
        if let icon = NSImage(systemSymbolName: "photo.on.rectangle.angled", accessibilityDescription: "Flix") {
            icon.isTemplate = true
            status.button?.image = icon
        } else {
            status.button?.title = "Flix"
        }
        status.button?.toolTip = "Flix"
        status.button?.setAccessibilityLabel("Flix")

        let menu = NSMenu()
        menu.autoenablesItems = false
        showAction = menu.addItem(withTitle: "Show Demo Screenshot",
                                  action: #selector(showDemoScreenshot), keyEquivalent: "")
        menu.addItem(.separator())
        previewActions = [
            menu.addItem(withTitle: "Save As…", action: #selector(saveAs), keyEquivalent: ""),
            menu.addItem(withTitle: "Copy Image", action: #selector(copyImage), keyEquivalent: ""),
            menu.addItem(withTitle: "Dismiss", action: #selector(dismiss), keyEquivalent: ""),
        ]
        errorItem = menu.addItem(withTitle: "", action: nil, keyEquivalent: "")
        errorItem?.isHidden = true
        errorItem?.isEnabled = false
        menu.addItem(.separator())
        quitAction = menu.addItem(withTitle: "Quit Flix", action: #selector(quit), keyEquivalent: "q")
        for item in menu.items where item.action != nil { item.target = self }

        status.menu = menu
        statusItem = status
        updateActions()
    }

    private func updateActions() {
        let canInteract = savePanel == nil
        showAction?.isEnabled = canInteract
        quitAction?.isEnabled = canInteract
        for action in previewActions { action.isEnabled = activeScreenshot != nil && canInteract }
        preview?.setExportInProgress(!canInteract)
    }

    @objc private func showDemoScreenshot() {
        guard savePanel == nil else { return }

        do {
            guard let fixture = Bundle.main.url(forResource: "Demo Screenshot", withExtension: "png") else {
                throw CocoaError(.fileNoSuchFile)
            }
            let original = try Data(contentsOf: fixture)
            guard let bitmap = NSBitmapImageRep(data: original) else {
                throw CocoaError(.fileReadCorruptFile)
            }
            let image = NSImage(size: bitmap.size)
            image.addRepresentation(bitmap)
            let details = "\(bitmap.pixelsWide) × \(bitmap.pixelsHigh) px · PNG"
            let item = try inbox.stage(original, named: fixture.lastPathComponent)
            do {
                try discardActiveScreenshot()
            } catch {
                try? inbox.discard(item)
                report("Couldn’t replace the current preview.", error: error)
                return
            }

            errorItem?.isHidden = true
            activeScreenshot = item
            let panel = PaperPanel(image: image, name: item.name, details: details, target: self)
            preview = panel
            updateActions()
            panel.land()
        } catch {
            report("Couldn’t open the demo screenshot.", error: error)
        }
    }

    @objc func saveAs() {
        guard let item = activeScreenshot, savePanel == nil else { return }
        let panel = NSSavePanel()
        panel.title = "Save Screenshot"
        panel.nameFieldStringValue = item.name
        panel.allowedContentTypes = [.png]
        panel.canCreateDirectories = true
        let previousApp = NSWorkspace.shared.frontmostApplication
        savePanel = panel
        updateActions()

        NSApp.activate()
        panel.begin { [weak self] response in
            guard let self else { return }
            if response == .OK, let destination = self.savePanel?.url {
                do {
                    let original = try Data(contentsOf: item.url)
                    try original.write(to: destination, options: .atomic)
                    self.preview?.setFeedback("Saved")
                } catch {
                    self.report("Couldn’t save the image. Try another location.", error: error)
                }
            }
            self.savePanel = nil
            self.updateActions()
            self.cleanInbox()
            if NSApp.isActive, let previousApp, previousApp != NSRunningApplication.current {
                previousApp.activate()
            }
        }
    }

    @objc func copyImage() {
        guard let item = activeScreenshot, savePanel == nil else { return }

        do {
            let data = try Data(contentsOf: item.url)
            let clipboardItem = NSPasteboardItem()
            guard clipboardItem.setData(data, forType: .png) else {
                throw CocoaError(.fileWriteUnknown)
            }
            if let tiff = NSBitmapImageRep(data: data)?.tiffRepresentation {
                clipboardItem.setData(tiff, forType: .tiff)
            }
            let clipboard = NSPasteboard.general
            clipboard.clearContents()
            guard clipboard.writeObjects([clipboardItem]) else {
                throw CocoaError(.fileWriteUnknown)
            }
            preview?.setFeedback("Copied to Clipboard")
        } catch {
            report("Couldn’t copy the image.", error: error)
        }
    }

    @objc func dismiss() {
        guard savePanel == nil else { return }
        do { try discardActiveScreenshot() }
        catch { report("Couldn’t remove the temporary image. Try Dismiss again.", error: error) }
    }

    private func discardActiveScreenshot() throws {
        if let item = activeScreenshot { try inbox.discard(item) }
        preview?.orderOut(nil)
        preview = nil
        activeScreenshot = nil
        updateActions()
    }

    @objc private func cleanInbox() {
        let now = Date.now
        do {
            if savePanel == nil, let item = activeScreenshot,
               now.timeIntervalSince(item.receivedAt) >= TemporaryInbox.lifetime {
                try discardActiveScreenshot()
            }
            try inbox.removeExpired(at: now, preserving: activeScreenshot?.url)
        } catch {
            logger.error("Could not clean up the inbox: \(error.localizedDescription)")
        }
    }

    private func report(_ message: String, error: any Error) {
        logger.error("\(message, privacy: .public) \(error.localizedDescription)")
        if let preview {
            preview.setFeedback(message, isError: true)
        } else {
            errorItem?.title = message
            errorItem?.isHidden = false
        }
    }

    @objc private func quit() {
        guard savePanel == nil else { return }
        NSApp.terminate(nil)
    }
}
