import AppKit
import CoreImage.CIFilterBuiltins

@MainActor
final class PairingWindow: NSObject, NSWindowDelegate {
    let window: NSWindow
    private let qr = PairingQRView()
    private let instructions = NSTextField(wrappingLabelWithString: "")
    private let reviewButton = NSButton()
    private let copyButton = NSButton()
    private let review: (String) -> Void
    private let refresh: () -> Void
    private var code: PairingCode?
    private var details: String?
    private var requestID: String?
    private var previousApp: NSRunningApplication?

    init(refresh: @escaping () -> Void, review: @escaping (String) -> Void) {
        self.refresh = refresh
        self.review = review
        window = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 416, height: 484),
                          styleMask: [.titled, .closable], backing: .buffered, defer: false)
        super.init()
        window.title = "Pair a Device"
        window.isReleasedWhenClosed = false
        window.delegate = self

        qr.imageScaling = .scaleNone
        qr.setAccessibilityLabel("Flix pairing QR code")
        instructions.alignment = .center
        instructions.textColor = .secondaryLabelColor
        instructions.maximumNumberOfLines = 3

        reviewButton.target = self
        reviewButton.action = #selector(reviewRequest)
        reviewButton.bezelStyle = .rounded
        reviewButton.isHidden = true
        reviewButton.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)

        copyButton.title = "Copy Pairing Details"
        copyButton.target = self
        copyButton.action = #selector(copyDetails)
        copyButton.bezelStyle = .rounded

        let renew = NSButton(title: "New QR Code", target: self, action: #selector(newCode))
        renew.bezelStyle = .rounded
        let done = NSButton(title: "Done", target: self, action: #selector(close))
        done.keyEquivalent = "\r"
        let actions = NSStackView(views: [copyButton, renew, done])
        actions.spacing = 10
        let stack = NSStackView(views: [instructions, qr, reviewButton, actions])
        stack.orientation = .vertical
        stack.alignment = .centerX
        stack.spacing = 14
        stack.translatesAutoresizingMaskIntoConstraints = false
        guard let content = window.contentView else { return }
        content.addSubview(stack)
        NSLayoutConstraint.activate([
            stack.topAnchor.constraint(equalTo: content.topAnchor, constant: 20),
            stack.centerXAnchor.constraint(equalTo: content.centerXAnchor),
            stack.leadingAnchor.constraint(greaterThanOrEqualTo: content.leadingAnchor, constant: 20),
            stack.trailingAnchor.constraint(lessThanOrEqualTo: content.trailingAnchor, constant: -20),
            instructions.widthAnchor.constraint(equalToConstant: 302),
            qr.widthAnchor.constraint(equalToConstant: 336),
            qr.heightAnchor.constraint(equalToConstant: 336),
            reviewButton.widthAnchor.constraint(lessThanOrEqualToConstant: 302),
        ])
    }

    func show(_ code: PairingCode) {
        self.code = code
        details = (try? JSONEncoder().encode(code)).flatMap { String(data: $0, encoding: .utf8) }
        qr.isHidden = false
        qr.image = PairingQR.image(PairingQR.payload(code))
        instructions.stringValue = "Scan this code with Flix on your device, then approve it here. The code expires in two minutes."
        copyButton.isEnabled = details != nil
        if !window.isVisible {
            previousApp = NSWorkspace.shared.frontmostApplication
            window.center()
        }
        NSApp.activate()
        window.makeKeyAndOrderFront(nil)

        let remaining = max(0, Double(code.expiresAt) - Date.now.timeIntervalSince1970)
        DispatchQueue.main.asyncAfter(deadline: .now() + remaining) { [weak self] in
            guard let self, self.code?.secret == code.secret else { return }
            clearCode()
            if requestID == nil { instructions.stringValue = "This code expired. Click New QR Code to try again." }
        }
    }

    func receiverUnavailable() {
        clearCode()
        if requestID == nil {
            instructions.stringValue = "The local receiver is reconnecting. When it is ready, choose Pair a Device for a new code."
        }
    }

    func showRequest(id: String, name: String) {
        requestID = id
        if !window.isVisible { return }
        clearCode()
        qr.isHidden = true
        instructions.stringValue = "Review the device requesting to pair."
        reviewButton.title = "Review \(name)…"
        reviewButton.isHidden = false
    }

    func clearRequest(id: String) {
        guard requestID == id else { return }
        requestID = nil
        reviewButton.isHidden = true
        instructions.stringValue = "Open Pair a Device to get a new code."
    }

    func windowWillClose(_ notification: Notification) {
        clearCode()
        if NSApp.isActive, let previousApp, previousApp != NSRunningApplication.current {
            previousApp.activate()
        }
        previousApp = nil
    }

    private func clearCode() {
        code = nil
        details = nil
        qr.image = nil
        copyButton.isEnabled = false
    }

    @objc private func newCode() { refresh() }

    @objc private func close() { window.close() }

    @objc private func reviewRequest() {
        if let requestID { review(requestID) }
    }

    @objc private func copyDetails() {
        guard let details else { return }
        NSPasteboard.general.clearContents()
        if NSPasteboard.general.setString(details, forType: .string) {
            instructions.stringValue = "Pairing details copied. Approve the device here after it sends a request."
        }
    }
}
