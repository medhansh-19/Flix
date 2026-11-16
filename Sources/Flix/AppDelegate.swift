import AppKit
import OSLog
import UniformTypeIdentifiers

@MainActor
final class PaperCard: NSObject {
    let id: UUID
    let name: String
    let isDemo: Bool
    weak var controller: AppDelegate?
    var panel: PaperPanel?
    var screenshot: IncomingScreenshot?
    var receiving: Bool

    init(id: UUID, name: String, isDemo: Bool, controller: AppDelegate) {
        self.id = id
        self.name = name
        self.isDemo = isDemo
        self.controller = controller
        receiving = !isDemo
    }

    @objc func saveAs() { controller?.saveAs(self) }
    @objc func copyImage() { controller?.copyImage(self) }
    @objc func cancel() { controller?.cancel(self) }
    @objc func dismiss() { controller?.dismiss(self) }
}

@MainActor
final class AppDelegate: NSObject, NSApplicationDelegate {
    private let inbox = TemporaryInbox()
    private let logger = Logger(subsystem: "dev.flix.mac", category: "preview")
    private var statusItem: NSStatusItem?
    private var cards: [PaperCard] = []
    private var activeCard: PaperCard? { cards.last }
    private var savePanel: NSSavePanel?
    private var exportingCard: PaperCard?
    private var cleanupTimer: Timer?
    private var showAction: NSMenuItem?
    private var saveAction: NSMenuItem?
    private var copyAction: NSMenuItem?
    private var cancelAction: NSMenuItem?
    private var dismissAction: NSMenuItem?
    private var arrivalsItem: NSMenuItem?
    private var quitAction: NSMenuItem?
    private var errorItem: NSMenuItem?
    private var pairAction: NSMenuItem?
    private var devicesItem: NSMenuItem?
    private var receiver: FlixReceiver?
    private var receiverReady = false
    private var pairingWindow: PairingWindow?
    private var pairingRequests: [String: String] = [:]
    private var pairedDevices: [PairedDevice] = []
    private var pairOnLaunch = CommandLine.arguments.contains("--pair")

    func applicationDidFinishLaunching(_ notification: Notification) {
        NSApp.setActivationPolicy(.accessory)
        installMenu()
        cleanInbox()
        do {
            let storage = try FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask,
                                                     appropriateFor: nil, create: true)
                .appendingPathComponent("Flix", isDirectory: true)
            let receiver = try FlixReceiver(storageDirectory: storage, inbox: inbox) { [weak self] event in
                DispatchQueue.main.async { self?.handle(event) }
            }
            self.receiver = receiver
            receiver.start()
        } catch {
            report("Couldn’t start the local receiver.", error: error)
        }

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

    func applicationShouldTerminate(_ sender: NSApplication) -> NSApplication.TerminateReply {
        savePanel == nil ? .terminateNow : .terminateCancel
    }

    func applicationWillTerminate(_ notification: Notification) {
        cleanupTimer?.invalidate()
        receiver?.stop()
        for card in cards where card.isDemo {
            if let screenshot = card.screenshot { try? inbox.discard(screenshot) }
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
        pairAction = menu.addItem(withTitle: "Pair a Device…", action: #selector(showPairingCode), keyEquivalent: "")
        devicesItem = menu.addItem(withTitle: "Devices", action: nil, keyEquivalent: "")
        menu.addItem(.separator())
        showAction = menu.addItem(withTitle: "Show Demo Screenshot",
                                  action: #selector(showDemoScreenshot), keyEquivalent: "")
        arrivalsItem = menu.addItem(withTitle: "Arrivals", action: nil, keyEquivalent: "")
        saveAction = menu.addItem(withTitle: "Save As…", action: #selector(saveActiveCard), keyEquivalent: "")
        copyAction = menu.addItem(withTitle: "Copy Image", action: #selector(copyActiveCard), keyEquivalent: "")
        cancelAction = menu.addItem(withTitle: "Cancel Transfer", action: #selector(cancelActiveCard), keyEquivalent: "")
        dismissAction = menu.addItem(withTitle: "Dismiss", action: #selector(dismissActiveCard), keyEquivalent: "")
        errorItem = menu.addItem(withTitle: "", action: nil, keyEquivalent: "")
        errorItem?.isHidden = true
        errorItem?.isEnabled = false
        menu.addItem(.separator())
        quitAction = menu.addItem(withTitle: "Quit Flix", action: #selector(quit), keyEquivalent: "q")
        for item in menu.items where item.action != nil { item.target = self }

        status.menu = menu
        statusItem = status
        refreshDevices()
        updateActions()
    }

    private func updateActions() {
        let canInteract = savePanel == nil
        showAction?.isEnabled = canInteract
        quitAction?.isEnabled = canInteract
        pairAction?.isEnabled = receiverReady && canInteract
        saveAction?.isEnabled = activeCard?.screenshot != nil && canInteract
        copyAction?.isEnabled = activeCard?.screenshot != nil && canInteract
        cancelAction?.isHidden = activeCard?.receiving != true
        cancelAction?.isEnabled = activeCard?.receiving == true
        dismissAction?.isEnabled = activeCard != nil && activeCard !== exportingCard
        for card in cards {
            card.panel?.setActions(ready: card.screenshot != nil, receiving: card.receiving,
                                   exporting: card === exportingCard)
        }
    }

    private func refreshArrivals() {
        let menu = NSMenu()
        for card in cards.reversed() {
            let item = menu.addItem(withTitle: card.name, action: #selector(showCard(_:)), keyEquivalent: "")
            item.target = self
            item.representedObject = card.id
        }
        arrivalsItem?.submenu = cards.isEmpty ? nil : menu
        arrivalsItem?.isHidden = cards.isEmpty
    }

    private func refreshDevices() {
        let menu = NSMenu()
        for (id, name) in pairingRequests.sorted(by: { $0.key < $1.key }) {
            let item = menu.addItem(withTitle: "Review \(name)…", action: #selector(reviewPairing(_:)), keyEquivalent: "")
            item.target = self
            item.representedObject = id
        }
        if !pairingRequests.isEmpty, !pairedDevices.isEmpty { menu.addItem(.separator()) }
        for device in pairedDevices {
            let item = menu.addItem(withTitle: "Forget \(device.name)…", action: #selector(forgetDevice(_:)), keyEquivalent: "")
            item.target = self
            item.representedObject = device.id
        }
        devicesItem?.title = pairingRequests.isEmpty ? "Devices" : "Devices · Approval Requested"
        devicesItem?.submenu = menu
        devicesItem?.isEnabled = !menu.items.isEmpty
    }

    private func handle(_ event: ReceiverEvent) {
        switch event {
        case .listening:
            receiverReady = true
            errorItem?.isHidden = true
            if pairOnLaunch {
                pairOnLaunch = false
                showPairingCode()
            }
        case .unavailable(let message):
            receiverReady = false
            errorItem?.title = message
            errorItem?.isHidden = false
        case .pairingRequest(let id, let name):
            pairingRequests[id] = name
            refreshDevices()
            pairingWindow?.showRequest(id: id, name: name)
            DispatchQueue.main.asyncAfter(deadline: .now() + 120) { [weak self] in
                guard let self else { return }
                pairingRequests.removeValue(forKey: id)
                pairingWindow?.clearRequest(id: id)
                refreshDevices()
            }
        case .pairingsChanged(let devices):
            pairedDevices = devices
            refreshDevices()
        case .preview(let id, let name, let preview):
            guard card(id) == nil else { break }
            let image = NSImage(cgImage: preview.image, size: .zero)
            showCard(id: id, name: name, image: image, details: "Receiving…")
        case .progress(let id, let received, let total):
            if let card = card(id) {
                card.receiving = true
                card.panel?.setProgress(receivedBytes: received, byteCount: total)
            }
        case .interrupted(let id):
            if let card = card(id) {
                card.receiving = false
                card.panel?.setFeedback("Transfer interrupted. Retry from the sender.")
            }
        case .ready(let id, let screenshot):
            if let card = card(id) {
                card.screenshot = screenshot
                card.receiving = false
                card.panel?.setFeedback("Ready · \(screenshot.url.pathExtension.uppercased())")
            }
        case .removed(let id):
            if let card = card(id) { closeCard(card) }
        }
        updateActions()
    }

    @objc private func showPairingCode() {
        receiver?.issuePairingCode { [weak self] code in
            DispatchQueue.main.async { [weak self] in
                guard let self, let code else { return }
                let panel = pairingWindow ?? PairingWindow { [weak self] id in self?.reviewPairing(id: id) }
                pairingWindow = panel
                panel.show(code)
                if let (id, name) = pairingRequests.first { panel.showRequest(id: id, name: name) }
            }
        }
    }

    @objc private func reviewPairing(_ sender: NSMenuItem) {
        guard let id = sender.representedObject as? String else { return }
        reviewPairing(id: id)
    }

    private func reviewPairing(id: String) {
        guard let name = pairingRequests[id] else { return }
        let alert = NSAlert()
        alert.messageText = "Pair with \(name)?"
        alert.informativeText = "This device can send screenshots to Flix over your local network."
        alert.addButton(withTitle: "Approve")
        alert.addButton(withTitle: "Decline")
        present(alert) { [weak self] response in
            guard let self else { return }
            receiver?.respondToPairing(id: id, approved: response == .alertFirstButtonReturn)
            pairingRequests.removeValue(forKey: id)
            pairingWindow?.clearRequest(id: id)
            refreshDevices()
        }
    }

    @objc private func forgetDevice(_ sender: NSMenuItem) {
        guard let id = sender.representedObject as? UUID, let device = pairedDevices.first(where: { $0.id == id })
        else { return }
        let alert = NSAlert()
        alert.messageText = "Forget \(device.name)?"
        alert.informativeText = "Pair this device again to receive more screenshots from it."
        alert.addButton(withTitle: "Forget Device")
        alert.addButton(withTitle: "Cancel")
        present(alert) { [weak self] response in
            if response == .alertFirstButtonReturn { self?.receiver?.revoke(id: id) }
        }
    }

    private func present(_ alert: NSAlert, completion: @escaping (NSApplication.ModalResponse) -> Void) {
        if let window = pairingWindow?.window, window.isVisible, window.attachedSheet == nil {
            alert.beginSheetModal(for: window, completionHandler: completion)
        } else {
            let previous = NSWorkspace.shared.frontmostApplication
            NSApp.activate()
            completion(alert.runModal())
            if NSApp.isActive, let previous, previous != NSRunningApplication.current { previous.activate() }
        }
    }

    @objc private func showDemoScreenshot() {
        guard savePanel == nil else { return }
        do {
            guard let fixture = Bundle.main.url(forResource: "Demo Screenshot", withExtension: "png") else {
                throw CocoaError(.fileNoSuchFile)
            }
            let original = try Data(contentsOf: fixture)
            guard let bitmap = NSBitmapImageRep(data: original) else { throw CocoaError(.fileReadCorruptFile) }
            let image = NSImage(size: bitmap.size)
            image.addRepresentation(bitmap)
            let details = "\(bitmap.pixelsWide) × \(bitmap.pixelsHigh) px · PNG"
            let item = try inbox.stage(original, named: fixture.lastPathComponent)
            if let previous = cards.first(where: \.isDemo) {
                do { try discardDemo(previous) }
                catch {
                    try? inbox.discard(item)
                    throw error
                }
            }
            showCard(id: UUID(), name: item.name, image: image, details: details, demo: item)
        } catch {
            report("Couldn’t open the demo screenshot.", error: error)
        }
    }

    private func showCard(id: UUID, name: String, image: NSImage, details: String, demo: IncomingScreenshot? = nil) {
        let card = PaperCard(id: id, name: name, isDemo: demo != nil, controller: self)
        let panel = PaperPanel(image: image, name: name, details: details, target: card)
        card.panel = panel
        card.screenshot = demo
        cards.append(card)
        refreshArrivals()
        updateActions()
        panel.land(slot: cards.count - 1)
    }

    @objc private func showCard(_ sender: NSMenuItem) {
        guard let id = sender.representedObject as? UUID, let card = card(id) else { return }
        cards.removeAll { $0 === card }
        cards.append(card)
        card.panel?.orderFrontRegardless()
        refreshArrivals()
        updateActions()
    }

    private func card(_ id: UUID) -> PaperCard? { cards.first { $0.id == id } }

    @objc private func saveActiveCard() { activeCard?.saveAs() }
    @objc private func copyActiveCard() { activeCard?.copyImage() }
    @objc private func cancelActiveCard() { activeCard?.cancel() }
    @objc private func dismissActiveCard() { activeCard?.dismiss() }

    fileprivate func saveAs(_ card: PaperCard) {
        guard let item = card.screenshot, savePanel == nil else { return }
        let panel = NSSavePanel()
        panel.title = "Save Screenshot"
        panel.nameFieldStringValue = item.name
        if let type = UTType(filenameExtension: item.url.pathExtension) {
            panel.allowedContentTypes = [type]
        }
        panel.canCreateDirectories = true
        let previousApp = NSWorkspace.shared.frontmostApplication
        savePanel = panel
        exportingCard = card
        updateActions()

        NSApp.activate()
        panel.begin { [weak self] response in
            guard let self else { return }
            if response == .OK, let destination = savePanel?.url {
                do {
                    let original = try Data(contentsOf: item.url, options: .mappedIfSafe)
                    try original.write(to: destination, options: .atomic)
                    card.panel?.setFeedback("Saved")
                } catch {
                    report("Couldn’t save the image. Try another location.", error: error, card: card)
                }
            }
            savePanel = nil
            exportingCard = nil
            updateActions()
            cleanInbox()
            if NSApp.isActive, let previousApp, previousApp != NSRunningApplication.current {
                previousApp.activate()
            }
        }
    }

    fileprivate func copyImage(_ card: PaperCard) {
        guard let item = card.screenshot, savePanel == nil else { return }

        do {
            let data = try Data(contentsOf: item.url)
            let clipboardItem = NSPasteboardItem()
            if item.url.pathExtension == "png" {
                guard clipboardItem.setData(data, forType: .png) else { throw CocoaError(.fileWriteUnknown) }
            }
            if let bitmap = NSBitmapImageRep(data: data) {
                if item.url.pathExtension != "png", let png = bitmap.representation(using: .png, properties: [:]) {
                    clipboardItem.setData(png, forType: .png)
                }
                if let tiff = bitmap.tiffRepresentation { clipboardItem.setData(tiff, forType: .tiff) }
            }
            let clipboard = NSPasteboard.general
            guard !clipboardItem.types.isEmpty else { throw CocoaError(.fileReadCorruptFile) }
            clipboard.clearContents()
            guard clipboard.writeObjects([clipboardItem]) else { throw CocoaError(.fileWriteUnknown) }
            card.panel?.setFeedback("Copied to Clipboard")
        } catch {
            report("Couldn’t copy the image.", error: error, card: card)
        }
    }

    fileprivate func cancel(_ card: PaperCard) {
        guard card.receiving else { return }
        receiver?.cancel(id: card.id)
    }

    fileprivate func dismiss(_ card: PaperCard) {
        guard card !== exportingCard else { return }
        if card.isDemo {
            do { try discardDemo(card) }
            catch { report("Couldn’t remove the temporary image. Try Dismiss again.", error: error, card: card) }
        } else {
            receiver?.dismiss(id: card.id)
        }
    }

    private func discardDemo(_ card: PaperCard) throws {
        if let item = card.screenshot { try inbox.discard(item) }
        closeCard(card)
    }

    private func closeCard(_ card: PaperCard) {
        card.panel?.orderOut(nil)
        card.panel = nil
        cards.removeAll { $0 === card }
        refreshArrivals()
        updateActions()
    }

    @objc private func cleanInbox() {
        let now = Date.now
        for card in cards where card !== exportingCard {
            if let item = card.screenshot, now.timeIntervalSince(item.receivedAt) >= TemporaryInbox.lifetime {
                dismiss(card)
            }
        }
        do {
            try inbox.removeExpired(at: now, preserving: cards.compactMap { $0.screenshot?.url })
        } catch {
            logger.error("Could not clean up the inbox: \(error.localizedDescription)")
        }
    }

    private func report(_ message: String, error: any Error, card: PaperCard? = nil) {
        logger.error("\(message, privacy: .public) \(error.localizedDescription)")
        if let preview = card?.panel {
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
