import AppKit
import CoreImage.CIFilterBuiltins

@MainActor
final class PairingWindow: NSObject, NSWindowDelegate {
    let window: NSWindow
    private let qr = NSImageView()
    private let instructions = NSTextField(wrappingLabelWithString: "")
    private let reviewButton = NSButton()
    private let copyButton = NSButton()
    private let review: (String) -> Void
    private var code: PairingCode?
    private var details: String?
    private var requestID: String?
    private var previousApp: NSRunningApplication?

    init(review: @escaping (String) -> Void) {
        self.review = review
        window = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 360, height: 388),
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

        let done = NSButton(title: "Done", target: self, action: #selector(close))
        done.keyEquivalent = "\r"
        let actions = NSStackView(views: [copyButton, done])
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
            qr.widthAnchor.constraint(equalToConstant: 244),
            qr.heightAnchor.constraint(equalToConstant: 244),
            reviewButton.widthAnchor.constraint(lessThanOrEqualToConstant: 302),
        ])
    }

    func show(_ code: PairingCode) {
        self.code = code
        details = (try? JSONEncoder().encode(code)).flatMap { String(data: $0, encoding: .utf8) }
        qr.image = details.flatMap(makeQR)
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
            if requestID == nil { instructions.stringValue = "This code expired. Open Pair a Device to get a new one." }
        }
    }

    func showRequest(id: String, name: String) {
        requestID = id
        if !window.isVisible { return }
        clearCode()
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

    private func makeQR(_ details: String) -> NSImage? {
        let generator = CIFilter.qrCodeGenerator()
        generator.message = Data(details.utf8)
        generator.correctionLevel = "M"
        guard let output = generator.outputImage else { return nil }
        let scale = floor(224 / output.extent.width)
        guard scale >= 1 else { return nil }
        let scaled = output.transformed(by: CGAffineTransform(scaleX: scale, y: scale))
        // A white quiet zone keeps the QR scannable against the dark appearance.
        let extent = scaled.extent.insetBy(dx: -4 * scale, dy: -4 * scale)
        let white = CIImage(color: .white).cropped(to: extent)
        guard let image = CIContext().createCGImage(scaled.composited(over: white), from: extent) else { return nil }
        return NSImage(cgImage: image, size: NSSize(width: extent.width, height: extent.height))
    }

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
