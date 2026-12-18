import AppKit

/// Public reference only: the paired certificate digest identifies the intended Mac.
@MainActor final class PositionMarker {
    private var panel: NSPanel?
    func show(fingerprint: String) {
        let pointer = NSEvent.mouseLocation
        guard let screen = NSScreen.screens.first(where: { $0.frame.contains(pointer) }) ?? NSScreen.main else { return }
        let side: CGFloat = min(480, screen.visibleFrame.height - 150, screen.visibleFrame.width - 40)
        guard side >= 120 else { return }
        let ratio = Double(screen.visibleFrame.width / side)
        let markerID = fingerprint.prefix(16).uppercased()
        let payload = "FLIXPOS:2:\(markerID):\(Int((ratio * 1_000).rounded()))"
        let image = PairingQRView(frame: NSRect(x: 20, y: 64, width: side, height: side))
        image.image = PairingQR.image(payload)
        image.imageScaling = .scaleProportionallyUpOrDown
        let width = side + 40
        let height = side + 124
        let rect = NSRect(x: screen.visibleFrame.midX - width / 2, y: screen.visibleFrame.midY - height / 2, width: width, height: height)
        panel?.close()
        let window = NSPanel(contentRect: rect, styleMask: [.titled, .closable, .nonactivatingPanel], backing: .buffered, defer: false)
        window.title = "Flix · Phone position"
        window.isReleasedWhenClosed = false
        window.level = .floating
        window.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary]
        window.contentView?.wantsLayer = true
        window.contentView?.layer?.backgroundColor = NSColor.white.cgColor
        window.contentView?.addSubview(image)
        let heading = NSTextField(labelWithString: "Point your phone’s rear camera here")
        heading.textColor = .black
        heading.alignment = .center
        heading.frame = NSRect(x: 10, y: side + 78, width: width - 20, height: 24)
        window.contentView?.addSubview(heading)
        let detail = NSTextField(wrappingLabelWithString: "Move the phone left or right. Keep this marker visible.\nClose this window to stop providing the reference.")
        detail.textColor = .darkGray
        detail.alignment = .center
        detail.font = .systemFont(ofSize: 11)
        detail.frame = NSRect(x: 12, y: 10, width: width - 24, height: 44)
        window.contentView?.addSubview(detail)
        panel = window
        window.orderFrontRegardless()
    }
}
