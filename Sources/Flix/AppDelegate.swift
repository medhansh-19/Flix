import AppKit
import OSLog
import UniformTypeIdentifiers

@MainActor
final class PaperCard: NSObject {
    let id: UUID
    let name: String
    let kind: ArrivalKind
    let landingX: Double
    let isDemo: Bool
    var displayID: NSNumber?
    weak var controller: AppDelegate?
    var panel: PaperPanel?
    var state: PaperState = .receiving(receivedBytes: 0, byteCount: 0)
    var readyAt: Date?
    var isDragging = false

    var content: ArrivalContent? {
        if case .ready(let content) = state { content } else { nil }
    }

    var receiving: Bool {
        if case .receiving = state { true } else { false }
    }

    var displayName: String { content?.file?.name ?? name }

    init(id: UUID, name: String, kind: ArrivalKind, landingX: Double, isDemo: Bool, controller: AppDelegate) {
        self.id = id
        self.name = name
        self.kind = kind
        self.landingX = landingX
        self.isDemo = isDemo
        self.controller = controller
    }

    @objc func saveAs() { controller?.saveAs(self) }
    @objc func copyItem() { controller?.copyItem(self) }
    @objc func openLink() { controller?.openLink(self) }
    @objc func toggleVideo() { panel?.toggleVideo() }
    @objc func cancel() { controller?.cancel(self) }
    @objc func dismiss() { controller?.dismiss(self) }

    func dragChanged(_ active: Bool) {
        isDragging = active
        controller?.dragChanged()
    }
}

@MainActor
final class AppDelegate: NSObject, NSApplicationDelegate, NSMenuDelegate {
    private let demoOnly = CommandLine.arguments.contains("--demo-only")
    private lazy var inbox = demoOnly ? TemporaryInbox(directory: FileManager.default.temporaryDirectory
        .appendingPathComponent("Flix-Demo-Inbox", isDirectory: true)) : TemporaryInbox()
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
    private var loginAction: NSMenuItem?
    private let internetPreference = "internetReceiverEnabled"
    private var internetAction: NSMenuItem?
    private var internetReady = false
    private var networkItem: NSMenuItem?
    private var openAction: NSMenuItem?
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
    private let positionMarker = PositionMarker()
    private var pairingRequests: [String: String] = [:]
    private var pairedDevices: [PairedDevice] = []
    private var pairOnLaunch = CommandLine.arguments.contains("--pair")

    func applicationDidFinishLaunching(_ notification: Notification) {
        NSApp.setActivationPolicy(.accessory)
        installMenu()
        cleanInbox()
        if !demoOnly {
            startReceiver()
            let notifications = NSWorkspace.shared.notificationCenter
            notifications.addObserver(self, selector: #selector(willSleep),
                                      name: NSWorkspace.willSleepNotification, object: nil)
            notifications.addObserver(self, selector: #selector(didWake),
                                      name: NSWorkspace.didWakeNotification, object: nil)
        }

        let timer = Timer(timeInterval: 60, target: self, selector: #selector(cleanInbox),
                          userInfo: nil, repeats: true)
        RunLoop.main.add(timer, forMode: .common)
        cleanupTimer = timer

        if demoOnly {
            DispatchQueue.main.asyncAfter(deadline: .now() + 2) { [weak self] in self?.showDemoArrivals() }
        } else {
            let arguments = CommandLine.arguments
            if let index = arguments.firstIndex(of: "--demo-after"),
               arguments.indices.contains(index + 1),
               let delay = TimeInterval(arguments[index + 1]), delay.isFinite, delay >= 0 {
                DispatchQueue.main.asyncAfter(deadline: .now() + delay) { [weak self] in
                    self?.showDemoScreenshot()
                }
            }
        }
    }

    private func startReceiver() {
        do {
            let storage = try FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask,
                                                     appropriateFor: nil, create: true)
                .appendingPathComponent("Flix", isDirectory: true)
            let receiver = try FlixReceiver(storageDirectory: storage, inbox: inbox) { [weak self] event in
                DispatchQueue.main.async { self?.handle(event) }
            }
            self.receiver = receiver
            receiver.setInternetEnabled(UserDefaults.standard.bool(forKey: internetPreference))
            receiver.start()
        } catch {
            report("Couldn’t start the local receiver.", error: error)
        }
    }

    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows flag: Bool) -> Bool {
        if receiverReady, pairedDevices.isEmpty { showPairingCode() }
        return true
    }

    func applicationShouldTerminate(_ sender: NSApplication) -> NSApplication.TerminateReply {
        exportingCard == nil ? .terminateNow : .terminateCancel
    }

    func applicationWillTerminate(_ notification: Notification) {
        NSWorkspace.shared.notificationCenter.removeObserver(self)
        cleanupTimer?.invalidate()
        receiver?.stop()
        for card in cards where card.isDemo {
            if let file = card.content?.file { try? inbox.discard(file) }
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
        menu.delegate = self
        networkItem = menu.addItem(withTitle: demoOnly ? "Demo preview · Receiver off" : "Starting local receiver…",
                                   action: nil, keyEquivalent: "")
        networkItem?.isEnabled = false
        pairAction = menu.addItem(withTitle: "Pair a Device…", action: #selector(showPairingCode), keyEquivalent: "")
        internetAction = menu.addItem(withTitle: "Internet Transfer", action: #selector(toggleInternetTransfer), keyEquivalent: "")
        devicesItem = menu.addItem(withTitle: "Devices", action: nil, keyEquivalent: "")
        menu.addItem(withTitle: "Show Phone Position Marker", action: #selector(showPositionMarker), keyEquivalent: "")
        menu.addItem(.separator())
        showAction = menu.addItem(withTitle: "Show Demo Screenshot",
                                  action: #selector(showDemoScreenshot), keyEquivalent: "")
        menu.addItem(withTitle: "Show Demo Arrivals",
                     action: #selector(showDemoArrivals), keyEquivalent: "")
        arrivalsItem = menu.addItem(withTitle: "Arrivals", action: nil, keyEquivalent: "")
        saveAction = menu.addItem(withTitle: "Save As…", action: #selector(saveActiveCard), keyEquivalent: "")
        copyAction = menu.addItem(withTitle: "Copy Image", action: #selector(copyActiveCard), keyEquivalent: "")
        openAction = menu.addItem(withTitle: "Open in Safari", action: #selector(openActiveLink), keyEquivalent: "")
        cancelAction = menu.addItem(withTitle: "Cancel Transfer", action: #selector(cancelActiveCard), keyEquivalent: "")
        dismissAction = menu.addItem(withTitle: "Dismiss", action: #selector(dismissActiveCard), keyEquivalent: "")
        errorItem = menu.addItem(withTitle: "", action: nil, keyEquivalent: "")
        errorItem?.isHidden = true
        errorItem?.isEnabled = false
        menu.addItem(.separator())
        loginAction = menu.addItem(withTitle: "Launch at Login", action: #selector(toggleLogin), keyEquivalent: "")
        loginAction?.isEnabled = !demoOnly
        quitAction = menu.addItem(withTitle: "Quit Flix", action: #selector(quit), keyEquivalent: "q")
        for item in menu.items where item.action != nil { item.target = self }

        status.menu = menu
        statusItem = status
        refreshDevices()
        updateActions()
    }

    func menuWillOpen(_ menu: NSMenu) {
        if let loginAction { LaunchAtLogin.update(loginAction) }
    }

    @objc private func toggleLogin() {
        guard !demoOnly else { return }
        do {
            try LaunchAtLogin.toggle()
            if let loginAction { LaunchAtLogin.update(loginAction) }
        } catch { report("Couldn’t change Launch at Login. Install Flix in Applications and try again.", error: error) }
    }

    @objc private func willSleep() { receiver?.suspend() }
    @objc private func didWake() {
        cleanInbox()
        receiver?.resume()
        arrangeCards()
    }

    private func updateActions() {
        let canInteract = exportingCard == nil
        showAction?.isEnabled = canInteract
        quitAction?.isEnabled = canInteract
        pairAction?.isEnabled = receiverReady && canInteract
        internetAction?.isEnabled = receiver != nil && canInteract
        let internetEnabled = UserDefaults.standard.bool(forKey: internetPreference)
        internetAction?.state = internetEnabled ? .on : .off
        internetAction?.title = internetEnabled && !internetReady ? "Internet Transfer · Receiver Unavailable" : "Internet Transfer"
        let kind = activeCard?.kind
        saveAction?.isHidden = kind == .link
        saveAction?.isEnabled = activeCard?.content?.file != nil && canInteract
        copyAction?.title = switch kind {
        case .link: "Copy Link"
        case .text: "Copy Text"
        default: "Copy Image"
        }
        copyAction?.isHidden = kind == .document || kind == .video
        copyAction?.isEnabled = activeCard?.content != nil && canInteract
        openAction?.isHidden = kind != .link
        openAction?.isEnabled = activeCard?.content?.link != nil && canInteract
        cancelAction?.isHidden = activeCard?.receiving != true
        cancelAction?.isEnabled = activeCard?.receiving == true
        dismissAction?.isEnabled = activeCard.map(canDismiss) ?? false
        for card in cards { updateCard(card) }
    }

    @objc private func toggleInternetTransfer() {
        guard let receiver else { return }
        let enabled = !UserDefaults.standard.bool(forKey: internetPreference)
        UserDefaults.standard.set(enabled, forKey: internetPreference)
        receiver.setInternetEnabled(enabled)
        updateActions()
    }

    private func canDismiss(_ card: PaperCard) -> Bool {
        card !== exportingCard && !card.isDragging
    }

    private func updateCard(_ card: PaperCard) {
        card.panel?.setState(card.state, actionsAvailable: exportingCard == nil, canDismiss: canDismiss(card))
    }

    private func refreshArrivals() {
        let menu = NSMenu()
        for card in cards.reversed() {
            let item = menu.addItem(withTitle: card.displayName, action: #selector(showCard(_:)), keyEquivalent: "")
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
        case .internetReceiverReady(let ready):
            internetReady = ready
            updateActions()
        case .listening(let port):
            networkItem?.title = "Ready on local network · Port \(port)"
            receiverReady = true
            if CommandLine.arguments.contains("--position-marker") { showPositionMarker() }
            errorItem?.isHidden = true
            if pairOnLaunch {
                pairOnLaunch = false
                showPairingCode()
            }
        case .unavailable(let message):
            receiverReady = false
            pairingWindow?.receiverUnavailable()
            networkItem?.title = "Local receiver unavailable"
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
            let image = preview.image.map { NSImage(cgImage: $0, size: .zero) }
            showCard(id: id, name: name, image: image, kind: preview.kind, landingX: preview.landingX)
        case .progress(let id, let received, let total):
            guard let card = card(id) else { return }
            let changedState = !card.receiving
            card.state = .receiving(receivedBytes: received, byteCount: total)
            if !changedState {
                updateCard(card)
                return
            }
        case .interrupted(let id):
            card(id)?.state = .interrupted
        case .ready(let id, let content, let receivedAt, let restored):
            if let card = card(id) {
                let openOnArrival = !restored && card.content == nil && content.link != nil
                card.state = .ready(content)
                card.readyAt = card.content?.file?.receivedAt ?? receivedAt
                refreshArrivals()
                if card.kind == .text || card.kind == .link || card.kind == .screenshot {
                    updateCard(card)
                    arrangeCards()
                }
                if openOnArrival { openLinkInSafari(card, activates: false) }
            }
        case .openClipboardLink(_, let url):
            Task { await openClipboardLink(url) }
        case .removed(let id):
            if let card = card(id) { closeCard(card) }
        }
        updateActions()
    }

    @objc private func showPositionMarker() {
        guard let fingerprint = receiver?.positioningFingerprint else { return }
        positionMarker.show(fingerprint: fingerprint)
    }

    @objc private func showPairingCode() {
        receiver?.issuePairingCode { [weak self] code in
            DispatchQueue.main.async { [weak self] in
                guard let self, let code else { return }
                let panel = pairingWindow ?? PairingWindow(refresh: { [weak self] in self?.showPairingCode() }) { [weak self] id in self?.reviewPairing(id: id) }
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
        showDemoFile("Demo Screenshot", extension: "png", kind: .screenshot, landingX: nil)
    }

    @objc private func showDemoArrivals() {
        showDemoFile("Demo Screenshot", extension: "png", kind: .screenshot, landingX: 0)
        showDemoFile("Demo Document", extension: "pdf", kind: .document, landingX: 0.33)
        showDemoFile("Demo Video", extension: "mp4", kind: .video, landingX: 0.66)
        if let url = URL(string: "https://example.org/") {
            showCard(id: UUID(), name: "Demo Link", image: nil, kind: .link, landingX: 1, demo: .link(url))
        }
    }

    private func showDemoFile(_ name: String, extension ext: String, kind: ArrivalKind, landingX: Double?) {
        do {
            guard let fixture = Bundle.main.url(forResource: name, withExtension: ext) else {
                throw CocoaError(.fileNoSuchFile)
            }
            let original = try Data(contentsOf: fixture)
            let item = try inbox.stage(original, named: fixture.lastPathComponent)
            showCard(id: UUID(), name: item.name, image: kind == .screenshot ? NSImage(data: original) : nil,
                     kind: kind, landingX: landingX, demo: .file(item))
        } catch {
            report("Couldn’t open the demo \(kind.label.lowercased()).", error: error)
        }
    }

    private var arrivalScreen: NSScreen? {
        let pointer = NSEvent.mouseLocation
        return NSScreen.screens.first { $0.frame.contains(pointer) } ?? NSScreen.main
    }

    private func displayID(_ screen: NSScreen?) -> NSNumber? {
        screen?.deviceDescription[NSDeviceDescriptionKey("NSScreenNumber")] as? NSNumber
    }

    private func showCard(id: UUID, name: String, image: NSImage?, kind: ArrivalKind, landingX: Double?,
                          demo: ArrivalContent? = nil) {
        let card = PaperCard(id: id, name: name, kind: kind, landingX: landingX ?? 1,
                             isDemo: demo != nil, controller: self)
        card.displayID = displayID(arrivalScreen)
        card.panel = PaperPanel(image: image, name: name, kind: kind, target: card)
        if let demo {
            card.state = .ready(demo)
            card.readyAt = card.content?.file?.receivedAt ?? .now
        }
        cards.append(card)
        refreshArrivals()
        updateActions()
        arrangeCards(landing: card)
    }

    private func arrangeCards(landing: PaperCard? = nil) {
        guard !cards.contains(where: \.isDragging) else { return }
        let screens = NSScreen.screens
        let availableIDs = Set(screens.compactMap(displayID))
        for card in cards where card.displayID.map(availableIDs.contains) != true {
            card.displayID = displayID(arrivalScreen)
        }
        for screen in screens {
            let arrivals = cards.filter { $0.displayID == displayID(screen) }
            let area = PaperPlacement.usableArea(in: screen.visibleFrame)
            guard !area.isEmpty else { continue }
            let sizes = arrivals.map { $0.panel?.preferredSize(in: area.size) ?? PaperPlacement.size }
            let frames = PaperPlacement.frames(in: screen.visibleFrame, aims: arrivals.map(\.landingX),
                                               preferredSizes: sizes)
            for (card, frame) in zip(arrivals, frames) {
                if let frame {
                    if card.panel?.frame != frame || card.panel?.isVisible == false || card === landing {
                        let center = CGPoint(x: screen.visibleFrame.midX, y: screen.visibleFrame.midY)
                        card.panel?.place(at: frame, landing: card === landing, origin: center)
                    }
                } else {
                    card.panel?.hide()
                }
            }
        }
    }

    func applicationDidChangeScreenParameters(_ notification: Notification) { arrangeCards() }

    fileprivate func dragChanged() {
        updateActions()
        arrangeCards()
    }

    @objc private func showCard(_ sender: NSMenuItem) {
        guard let id = sender.representedObject as? UUID, let card = card(id) else { return }
        cards.removeAll { $0 === card }
        cards.append(card)
        arrangeCards()
        card.panel?.orderFrontRegardless()
        refreshArrivals()
        updateActions()
    }

    private func card(_ id: UUID) -> PaperCard? { cards.first { $0.id == id } }

    @objc private func saveActiveCard() { activeCard?.saveAs() }
    @objc private func copyActiveCard() { activeCard?.copyItem() }
    @objc private func openActiveLink() { activeCard?.openLink() }
    @objc private func cancelActiveCard() { activeCard?.cancel() }
    @objc private func dismissActiveCard() { activeCard?.dismiss() }

    fileprivate func saveAs(_ card: PaperCard) {
        guard let item = card.content?.file, exportingCard == nil else { return }
        let original: InboxFileSnapshot
        do {
            original = try InboxFileSnapshot(file: item)
        } catch {
            report("Couldn’t read the original file.", error: error, card: card)
            return
        }
        let panel = NSSavePanel()
        // Arrival cards stay at .floating, including arrivals during this dialog.
        // Keep the deliberate export above them so its controls remain reachable.
        panel.level = .modalPanel
        panel.title = "Save \(card.kind.label)"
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
            let destination = response == .OK ? savePanel?.url : nil
            savePanel = nil
            Task { await finishSave(card, original: original, destination: destination) }
            if NSApp.isActive, let previousApp, previousApp != NSRunningApplication.current {
                previousApp.activate()
            }
        }
    }

    private func finishSave(_ card: PaperCard, original: InboxFileSnapshot, destination: URL?) async {
        if let destination {
            card.panel?.setFeedback("Saving…")
            let write = Task.detached(priority: .userInitiated) {
                try original.write(to: destination, replacing: true)
            }
            let result = await write.result
            exportingCard = nil
            switch result {
            case .success: dismiss(card)
            case .failure(let error): report("Couldn’t save the file. Try another location.", error: error, card: card)
            }
        } else {
            exportingCard = nil
        }
        updateActions()
        cleanInbox()
    }

    fileprivate func openLink(_ card: PaperCard) {
        guard exportingCard == nil else { return }
        openLinkInSafari(card, activates: true)
    }

    private func openLinkInSafari(_ card: PaperCard, activates: Bool) {
        guard let url = card.content?.link else { return }
        Task { [weak card] in
            do {
                try await launchSafari(url, activates: activates)
                card?.panel?.setFeedback("Opened in Safari")
            } catch {
                card?.panel?.setFeedback("Couldn’t open Safari. Try Copy Link.", isError: true)
            }
        }
    }

    private func openClipboardLink(_ url: URL) async {
        do {
            try await launchSafari(url, activates: true)
        } catch {
            report("Couldn’t open the clipboard link in Safari.", error: error)
        }
    }

    private func launchSafari(_ url: URL, activates: Bool) async throws {
        let workspace = NSWorkspace.shared
        guard let safari = workspace.urlForApplication(withBundleIdentifier: "com.apple.Safari") else {
            throw CocoaError(.fileNoSuchFile)
        }
        let configuration = NSWorkspace.OpenConfiguration()
        configuration.activates = activates
        configuration.promptsUserIfNeeded = activates
        _ = try await workspace.open([url], withApplicationAt: safari, configuration: configuration)
    }

    fileprivate func copyItem(_ card: PaperCard) {
        guard exportingCard == nil else { return }
        if let note = card.content?.note {
            let clipboard = NSPasteboard.general
            clipboard.clearContents()
            if clipboard.setString(note, forType: .string) { dismiss(card) }
            else { card.panel?.setFeedback("Couldn’t copy the text.", isError: true) }
            return
        }
        if let url = card.content?.link {
            let clipboard = NSPasteboard.general
            let item = NSPasteboardItem()
            item.setString(url.absoluteString, forType: .string)
            item.setString(url.absoluteString, forType: .URL)
            clipboard.clearContents()
            let copied = clipboard.writeObjects([item])
            if copied { dismiss(card) }
            else { card.panel?.setFeedback("Couldn’t copy the link.", isError: true) }
            return
        }
        guard card.kind == .screenshot else { return }
        guard let item = card.content?.file else { return }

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
            // Pasteboard owns eager PNG/TIFF bytes before temporary storage is removed.
            dismiss(card)
        } catch {
            report("Couldn’t copy the image.", error: error, card: card)
        }
    }

    fileprivate func cancel(_ card: PaperCard) {
        guard card.receiving else { return }
        receiver?.cancel(id: card.id)
    }

    fileprivate func dismiss(_ card: PaperCard) {
        guard canDismiss(card) else { return }
        if card.isDemo {
            do { try discardDemo(card) }
            catch { report("Couldn’t remove the temporary arrival. Try Dismiss again.", error: error, card: card) }
        } else {
            receiver?.dismiss(id: card.id)
        }
    }

    private func discardDemo(_ card: PaperCard) throws {
        if let item = card.content?.file { try inbox.discard(item) }
        closeCard(card)
    }

    private func closeCard(_ card: PaperCard) {
        card.panel?.hide()
        card.panel = nil
        cards.removeAll { $0 === card }
        arrangeCards()
        refreshArrivals()
        updateActions()
    }

    @objc private func cleanInbox() {
        let now = Date.now
        for card in cards where canDismiss(card) {
            if let readyAt = card.readyAt, now.timeIntervalSince(readyAt) >= TemporaryInbox.lifetime {
                dismiss(card)
            }
        }
        do {
            try inbox.removeExpired(at: now, preserving: cards.compactMap { $0.content?.file?.url })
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
        guard exportingCard == nil else { return }
        NSApp.terminate(nil)
    }
}
