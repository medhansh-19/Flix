import AppKit
import QuartzCore

final class PaperPanel: NSPanel {
    override var canBecomeKey: Bool { false }
    override var canBecomeMain: Bool { false }

    private let paperView: PaperView

    init(image: NSImage, name: String, details: String, target: AnyObject) {
        paperView = PaperView(image: image, name: name, details: details, target: target)
        super.init(
            contentRect: NSRect(x: 0, y: 0, width: 300, height: 472),
            styleMask: [.borderless, .nonactivatingPanel],
            backing: .buffered,
            defer: false
        )
        title = name
        contentView = paperView
        isOpaque = false
        backgroundColor = .clear
        hasShadow = true
        isFloatingPanel = true
        level = .floating
        hidesOnDeactivate = false
        becomesKeyOnlyIfNeeded = true
        animationBehavior = .none
        collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary, .ignoresCycle]
    }

    func land() {
        let pointer = NSEvent.mouseLocation
        guard let screen = NSScreen.screens.first(where: { $0.frame.contains(pointer) }) ?? NSScreen.main
        else { return }

        let safeArea = screen.visibleFrame.insetBy(dx: 24, dy: 24)
        let width = min(frame.width, safeArea.width)
        let height = min(frame.height, safeArea.height)
        let destination = NSRect(
            x: safeArea.maxX - width, y: safeArea.maxY - height, width: width, height: height
        )

        if NSWorkspace.shared.accessibilityDisplayShouldReduceMotion {
            setFrame(destination, display: false)
            orderFrontRegardless()
            return
        }

        let startingFrame = destination.offsetBy(dx: 16, dy: 20)
        setFrame(startingFrame, display: false)
        alphaValue = 0
        orderFrontRegardless()

        NSAnimationContext.runAnimationGroup { context in
            context.duration = 0.24
            context.timingFunction = CAMediaTimingFunction(name: .easeOut)
            animator().setFrame(destination, display: true)
            animator().alphaValue = 1
        }
    }

    func setFeedback(_ message: String, isError: Bool = false) {
        paperView.setFeedback(message, isError: isError)
    }

    func setExportInProgress(_ isExporting: Bool) {
        paperView.setExportInProgress(isExporting)
    }
}

private final class PaperView: NSView {
    private enum Style {
        static let edge: CGFloat = 14
        static let radius: CGFloat = 13
        static let imageRadius: CGFloat = 6
        static let paper = NSColor(name: "FlixPaper") { appearance in
            appearance.bestMatch(from: [.aqua, .darkAqua]) == .darkAqua
                ? NSColor(srgbRed: 0.145, green: 0.15, blue: 0.16, alpha: 1)
                : NSColor(srgbRed: 0.976, green: 0.973, blue: 0.953, alpha: 1)
        }
    }

    private let feedback: NSTextField
    private let save: NSButton
    private let copy: NSButton
    private let dismiss: NSButton

    init(image: NSImage, name: String, details: String, target: AnyObject) {
        feedback = NSTextField(labelWithString: details)
        save = NSButton(title: "Save As…", target: target, action: #selector(AppDelegate.saveAs))
        copy = NSButton(title: "Copy Image", target: target, action: #selector(AppDelegate.copyImage))
        if let icon = NSImage(systemSymbolName: "xmark", accessibilityDescription: "Dismiss") {
            dismiss = NSButton(image: icon, target: target, action: #selector(AppDelegate.dismiss))
        } else {
            dismiss = NSButton(title: "Dismiss", target: target, action: #selector(AppDelegate.dismiss))
        }
        super.init(frame: .zero)
        wantsLayer = true

        let heading = NSTextField(labelWithString: name)
        heading.font = .systemFont(ofSize: 12, weight: .semibold)
        heading.lineBreakMode = .byTruncatingMiddle
        heading.toolTip = name
        heading.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)

        dismiss.bezelStyle = .regularSquare
        dismiss.isBordered = false
        dismiss.contentTintColor = .secondaryLabelColor
        dismiss.toolTip = "Dismiss"
        dismiss.setAccessibilityLabel("Dismiss")

        let preview = ScreenshotView(image: image)
        preview.imageScaling = .scaleProportionallyUpOrDown
        preview.setAccessibilityLabel(name)
        preview.wantsLayer = true
        preview.layer?.cornerRadius = Style.imageRadius
        preview.layer?.masksToBounds = true

        feedback.font = .systemFont(ofSize: 11)
        feedback.textColor = .secondaryLabelColor
        feedback.lineBreakMode = .byTruncatingTail

        for button in [copy, save] {
            button.bezelStyle = .rounded
        }

        let actions = NSStackView(views: [copy, save])
        actions.orientation = .horizontal
        actions.distribution = .fillEqually
        actions.spacing = 8

        for view in [heading, dismiss, preview, feedback, actions] {
            view.translatesAutoresizingMaskIntoConstraints = false
            addSubview(view)
        }

        NSLayoutConstraint.activate([
            dismiss.topAnchor.constraint(equalTo: topAnchor, constant: 8),
            dismiss.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -9),
            dismiss.widthAnchor.constraint(equalToConstant: 24),
            dismiss.heightAnchor.constraint(equalToConstant: 23),
            heading.leadingAnchor.constraint(equalTo: leadingAnchor, constant: Style.edge),
            heading.trailingAnchor.constraint(lessThanOrEqualTo: dismiss.leadingAnchor, constant: -6),
            heading.centerYAnchor.constraint(equalTo: dismiss.centerYAnchor),

            preview.topAnchor.constraint(equalTo: dismiss.bottomAnchor, constant: 5),
            preview.leadingAnchor.constraint(equalTo: leadingAnchor, constant: Style.edge),
            preview.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -Style.edge),
            preview.bottomAnchor.constraint(equalTo: feedback.topAnchor, constant: -9),

            feedback.leadingAnchor.constraint(equalTo: preview.leadingAnchor),
            feedback.trailingAnchor.constraint(equalTo: preview.trailingAnchor),
            feedback.bottomAnchor.constraint(equalTo: actions.topAnchor, constant: -7),

            actions.leadingAnchor.constraint(equalTo: preview.leadingAnchor),
            actions.trailingAnchor.constraint(equalTo: preview.trailingAnchor),
            actions.bottomAnchor.constraint(equalTo: bottomAnchor, constant: -12),
        ])
    }

    required init?(coder: NSCoder) { nil }

    override var wantsUpdateLayer: Bool { true }

    override func updateLayer() {
        effectiveAppearance.performAsCurrentDrawingAppearance {
            layer?.backgroundColor = Style.paper.cgColor
            layer?.cornerRadius = Style.radius
        }
    }

    override func viewDidChangeEffectiveAppearance() {
        super.viewDidChangeEffectiveAppearance()
        needsDisplay = true
    }

    func setFeedback(_ text: String, isError: Bool) {
        feedback.stringValue = text
        feedback.toolTip = text
        feedback.textColor = isError ? .systemRed : .secondaryLabelColor
    }

    func setExportInProgress(_ isExporting: Bool) {
        save.isEnabled = !isExporting
        copy.isEnabled = !isExporting
        dismiss.isEnabled = !isExporting
    }
}

private final class ScreenshotView: NSImageView {
    override var intrinsicContentSize: NSSize {
        NSSize(width: NSView.noIntrinsicMetric, height: NSView.noIntrinsicMetric)
    }
}
