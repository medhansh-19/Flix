import AppKit
import AVFoundation
import ImageIO
import QuickLookThumbnailing
import QuartzCore

enum PaperState {
    case receiving(receivedBytes: Int, byteCount: Int)
    case interrupted
    case ready(ArrivalContent)
}

final class PaperPanel: NSPanel {
    override var canBecomeKey: Bool { false }
    override var canBecomeMain: Bool { false }

    private let paperView: PaperView
    private var arrival: PaperArrival?
    private var frameAfterArrival: NSRect?

    init(image: NSImage?, name: String, kind: ArrivalKind, target: PaperCard) {
        paperView = PaperView(image: image, name: name, kind: kind, target: target)
        super.init(
            contentRect: NSRect(origin: .zero, size: PaperPlacement.size),
            styleMask: [.borderless, .nonactivatingPanel],
            backing: .buffered, defer: false
        )
        title = name
        let container = NSView(frame: NSRect(origin: .zero, size: PaperPlacement.size))
        container.wantsLayer = true
        paperView.frame = container.bounds
        paperView.autoresizingMask = [.width, .height]
        container.addSubview(paperView)
        contentView = container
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

    func place(at destination: NSRect, landing: Bool, origin: CGPoint? = nil) {
        if arrival != nil, !landing, destination.maxY == frame.maxY {
            frameAfterArrival = destination
            return
        }
        frameAfterArrival = nil
        finishArrival()
        setFrame(destination, display: true)
        if landing, !NSWorkspace.shared.accessibilityDisplayShouldReduceMotion {
            let center = origin ?? CGPoint(x: destination.midX, y: destination.midY)
            animateArrival(from: center, to: destination)
        }
        if !isVisible || landing { orderFrontRegardless() }
    }

    private func animateArrival(from origin: CGPoint, to destination: CGRect) {
        paperView.layoutSubtreeIfNeeded()
        let bounds = paperView.bounds
        guard let bitmap = paperView.bitmapImageRepForCachingDisplay(in: bounds) else { return }
        paperView.cacheDisplay(in: bounds, to: bitmap)
        guard let image = bitmap.cgImage,
              let effect = PaperArrival(image: image, origin: origin, destination: destination,
                  scale: CGFloat(image.width) / bounds.width,
                  onFinish: { [weak self] in self?.finishArrival() }) else { return }
        arrival = effect
        alphaValue = 0
        ignoresMouseEvents = true
        effect.play()
    }

    private func finishArrival() {
        guard let arrival else { return }
        self.arrival = nil
        if let destination = frameAfterArrival {
            frameAfterArrival = nil
            setFrame(destination, display: true)
        }
        alphaValue = 1
        ignoresMouseEvents = false
        invalidateShadow()
        arrival.stop()
    }

    func hide() {
        frameAfterArrival = nil
        finishArrival()
        paperView.pauseVideo()
        orderOut(nil)
    }

    func setFeedback(_ message: String, isError: Bool = false) {
        paperView.setFeedback(message, isError: isError)
    }

    func setState(_ state: PaperState, actionsAvailable: Bool, canDismiss: Bool) {
        paperView.setState(state, actionsAvailable: actionsAvailable, canDismiss: canDismiss)
    }

    func preferredSize(in available: CGSize) -> CGSize { paperView.preferredSize(in: available) }

    func toggleVideo() { paperView.toggleVideo() }
}

private final class PaperView: NSView {
    static let cornerRadius: CGFloat = 13
    private enum Style {
        static let edge: CGFloat = 14
        static let imageRadius: CGFloat = 6
        static let headerTop: CGFloat = 8
        static let dismissHeight: CGFloat = 23
        static let headerSpacing: CGFloat = 5
        static let statusSpacing: CGFloat = 10
        static let detailSpacing: CGFloat = 3
        static let footerHeight: CGFloat = 42
        static let actionSpacing: CGFloat = 8
        static let linkInset: CGFloat = 12
        static let linkMaxLines = 4
        static let paper = NSColor(name: "FlixPaper") { appearance in
            appearance.bestMatch(from: [.aqua, .darkAqua]) == .darkAqua
                ? NSColor(srgbRed: 0.145, green: 0.149, blue: 0.161, alpha: 1)
                : NSColor(srgbRed: 0.976, green: 0.973, blue: 0.953, alpha: 1)
        }
    }

    private let kind: ArrivalKind
    private let heading: NSTextField
    private let status = NSTextField(labelWithString: "")
    private let detail = NSTextField(labelWithString: "")
    private let destination = NSTextField(wrappingLabelWithString: "")
    private let save: NSButton
    private let primary: NSButton
    private let dismiss: NSButton
    private let cancel: NSButton
    private let progress = NSProgressIndicator()
    private let preview: PaperPreview
    private let notePreview: NotePreview?
    private let readyActions: NSStackView
    private var readyFile: InboxFile?
    private var player: AVPlayer?
    private var playerLayer: AVPlayerLayer?
    private var playbackEnd: (any NSObjectProtocol)?
    private var playing = false
    private var thumbnailTask: Task<Void, Never>?
    private var feedback: (text: String, isError: Bool)?
    private var photoSize: CGSize?
    private var photoAspect: NSLayoutConstraint?

    init(image: NSImage?, name: String, kind: ArrivalKind, target: PaperCard) {
        self.kind = kind
        heading = NSTextField(labelWithString: name)
        preview = PaperPreview(frame: .zero)
        notePreview = kind == .text ? NotePreview() : nil
        save = NSButton(title: kind == .link ? "Open in Safari" : "Save As…", target: target,
                        action: kind == .link ? #selector(PaperCard.openLink) : #selector(PaperCard.saveAs))
        let title = switch kind {
        case .screenshot: "Copy Image"
        case .link: "Copy Link"
        case .video: "Play Muted"
        case .document: "Save As…"
        case .text: "Copy Text"
        }
        primary = NSButton(title: title, target: target,
                           action: kind == .video ? #selector(PaperCard.toggleVideo) : #selector(PaperCard.copyItem))
        let icon = NSImage(systemSymbolName: "xmark", accessibilityDescription: "Dismiss")
        dismiss = NSButton(title: "", image: icon ?? NSImage(), target: target, action: #selector(PaperCard.dismiss))
        cancel = NSButton(title: "Cancel Transfer", target: target, action: #selector(PaperCard.cancel))
        readyActions = NSStackView(views: kind == .document ? [save] : [primary, save])
        super.init(frame: .zero)
        wantsLayer = true

        heading.font = .systemFont(ofSize: 12, weight: .semibold)
        heading.lineBreakMode = .byTruncatingMiddle
        heading.toolTip = name
        heading.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        dismiss.bezelStyle = .regularSquare
        dismiss.isBordered = false
        dismiss.contentTintColor = .secondaryLabelColor
        dismiss.toolTip = "Dismiss"
        dismiss.setAccessibilityLabel("Dismiss")

        preview.setAccessibilityLabel(name)
        preview.wantsLayer = true
        preview.layer?.cornerRadius = Style.imageRadius
        preview.layer?.masksToBounds = true
        preview.onDrag = { [weak target] in target?.dragChanged($0) }
        preview.onFailure = { [weak self] _ in self?.setFeedback("Couldn’t start dragging. Try Save As.", isError: true) }
        if let notePreview {
            notePreview.document.onDrag = preview.onDrag
            notePreview.document.onFailure = preview.onFailure
            notePreview.isHidden = true
        }

        destination.font = .systemFont(ofSize: 12)
        destination.textColor = .labelColor
        destination.maximumNumberOfLines = Style.linkMaxLines
        destination.lineBreakMode = .byCharWrapping
        destination.cell?.truncatesLastVisibleLine = true
        destination.isHidden = true

        status.font = .systemFont(ofSize: 11, weight: .semibold)
        detail.font = .systemFont(ofSize: 11)
        detail.textColor = .secondaryLabelColor
        detail.lineBreakMode = .byTruncatingTail

        for button in [primary, save, cancel] { button.bezelStyle = .rounded }
        progress.controlSize = .small
        progress.style = .bar
        progress.isIndeterminate = false
        progress.setAccessibilityLabel("Transfer progress")
        readyActions.orientation = .horizontal
        readyActions.distribution = .fillEqually
        readyActions.spacing = Style.actionSpacing

        for view in [heading, dismiss, preview, destination, status, detail, readyActions, cancel, progress] {
            view.translatesAutoresizingMaskIntoConstraints = false
            addSubview(view)
        }

        let fullPreviewWidth = preview.widthAnchor.constraint(equalTo: widthAnchor, constant: -2 * Style.edge)
        fullPreviewWidth.priority = .defaultLow
        NSLayoutConstraint.activate([
            dismiss.topAnchor.constraint(equalTo: topAnchor, constant: Style.headerTop),
            dismiss.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -9),
            dismiss.widthAnchor.constraint(equalToConstant: 24),
            dismiss.heightAnchor.constraint(equalToConstant: Style.dismissHeight),
            heading.leadingAnchor.constraint(equalTo: leadingAnchor, constant: Style.edge),
            heading.trailingAnchor.constraint(equalTo: dismiss.leadingAnchor, constant: -6),
            heading.centerYAnchor.constraint(equalTo: dismiss.centerYAnchor),

            preview.topAnchor.constraint(equalTo: dismiss.bottomAnchor, constant: Style.headerSpacing),
            preview.centerXAnchor.constraint(equalTo: centerXAnchor),
            preview.widthAnchor.constraint(lessThanOrEqualTo: widthAnchor, constant: -2 * Style.edge),
            fullPreviewWidth,
            preview.bottomAnchor.constraint(equalTo: status.topAnchor, constant: -Style.statusSpacing),

            destination.centerYAnchor.constraint(equalTo: preview.centerYAnchor),
            destination.leadingAnchor.constraint(equalTo: preview.leadingAnchor, constant: Style.linkInset),
            destination.trailingAnchor.constraint(equalTo: preview.trailingAnchor, constant: -Style.linkInset),
            destination.topAnchor.constraint(greaterThanOrEqualTo: preview.topAnchor),
            destination.bottomAnchor.constraint(lessThanOrEqualTo: preview.bottomAnchor),

            status.leadingAnchor.constraint(equalTo: leadingAnchor, constant: Style.edge),
            status.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -Style.edge),
            status.bottomAnchor.constraint(equalTo: detail.topAnchor, constant: -Style.detailSpacing),
            detail.leadingAnchor.constraint(equalTo: status.leadingAnchor),
            detail.trailingAnchor.constraint(equalTo: status.trailingAnchor),
            detail.bottomAnchor.constraint(equalTo: bottomAnchor, constant: -Style.footerHeight),

            readyActions.leadingAnchor.constraint(equalTo: status.leadingAnchor),
            readyActions.trailingAnchor.constraint(equalTo: status.trailingAnchor),
            readyActions.centerYAnchor.constraint(equalTo: bottomAnchor, constant: -22),
            cancel.trailingAnchor.constraint(equalTo: status.trailingAnchor),
            cancel.centerYAnchor.constraint(equalTo: readyActions.centerYAnchor),
            progress.leadingAnchor.constraint(equalTo: status.leadingAnchor),
            progress.trailingAnchor.constraint(equalTo: cancel.leadingAnchor, constant: -8),
            progress.centerYAnchor.constraint(equalTo: readyActions.centerYAnchor),
        ])
        if let notePreview {
            notePreview.translatesAutoresizingMaskIntoConstraints = false
            addSubview(notePreview)
            NSLayoutConstraint.activate([
                notePreview.topAnchor.constraint(equalTo: preview.topAnchor),
                notePreview.bottomAnchor.constraint(equalTo: preview.bottomAnchor),
                notePreview.leadingAnchor.constraint(equalTo: preview.leadingAnchor),
                notePreview.trailingAnchor.constraint(equalTo: preview.trailingAnchor),
            ])
        }
        setPreviewImage(image)
    }

    required init?(coder: NSCoder) { nil }

    override var wantsUpdateLayer: Bool { true }

    override func updateLayer() {
        effectiveAppearance.performAsCurrentDrawingAppearance {
            layer?.backgroundColor = Style.paper.cgColor
            layer?.cornerRadius = Self.cornerRadius
        }
    }

    override func viewDidChangeEffectiveAppearance() {
        super.viewDidChangeEffectiveAppearance()
        needsDisplay = true
    }

    override func layout() {
        super.layout()
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        playerLayer?.frame = preview.bounds
        CATransaction.commit()
    }

    private func setPreviewImage(_ image: NSImage?) {
        if kind == .screenshot {
            photoSize = image?.size
            photoAspect?.isActive = false
            if let photoSize, photoSize.width > 0, photoSize.height > 0 {
                let aspect = preview.widthAnchor.constraint(equalTo: preview.heightAnchor,
                                                           multiplier: photoSize.width / photoSize.height)
                aspect.priority = .defaultHigh
                aspect.isActive = true
                photoAspect = aspect
            }
        }
        preview.image = image ?? NSImage(systemSymbolName: kind.symbol, accessibilityDescription: kind.label)?
            .withSymbolConfiguration(.init(pointSize: 52, weight: .regular))
        preview.imageScaling = image == nil ? .scaleNone : .scaleProportionallyUpOrDown
        preview.contentTintColor = .secondaryLabelColor
    }

    private func setDetail(_ text: String, isError: Bool = false) {
        detail.stringValue = text
        detail.toolTip = text
        detail.textColor = isError ? .systemRed : .secondaryLabelColor
    }

    func setFeedback(_ text: String, isError: Bool = false) {
        feedback = (text, isError)
        setDetail(text, isError: isError)
    }

    func preferredSize(in available: CGSize) -> CGSize {
        let widthLimit = min(available.width, PaperPlacement.size.width)
        let heightLimit = min(available.height, PaperPlacement.size.height)
        let horizontalInsets = 2 * Style.edge
        let chrome = Style.headerTop + Style.dismissHeight + Style.headerSpacing + Style.statusSpacing +
            Style.detailSpacing + Style.footerHeight + status.intrinsicContentSize.height + detail.intrinsicContentSize.height
        let maxPreviewWidth = max(1, widthLimit - horizontalInsets)
        let maxPreviewHeight = max(1, heightLimit - chrome)
        let buttonsWidth = 2 * max(primary.intrinsicContentSize.width, save.intrinsicContentSize.width) + Style.actionSpacing
        let minimumWidth = min(widthLimit, max(200, buttonsWidth + horizontalInsets))

        let content: CGSize
        if let photoSize, photoSize.width > 0, photoSize.height > 0 {
            let scale = min(maxPreviewWidth / photoSize.width, maxPreviewHeight / photoSize.height)
            content = CGSize(width: photoSize.width * scale, height: photoSize.height * scale)
        } else if let notePreview, !notePreview.isHidden {
            let width = max(minimumWidth - horizontalInsets, notePreview.width(upTo: maxPreviewWidth))
            content = CGSize(width: width, height: notePreview.height(for: width))
        } else if kind == .link, !destination.isHidden, let font = destination.font {
            let inset = 2 * Style.linkInset
            let paragraph = NSMutableParagraphStyle()
            paragraph.lineBreakMode = .byCharWrapping
            let url = NSAttributedString(string: destination.stringValue,
                                         attributes: [.font: font, .paragraphStyle: paragraph])
            let width = min(maxPreviewWidth, max(minimumWidth - horizontalInsets, ceil(url.size().width) + inset + 4))
            let urlWidth = max(1, width - inset - 4)
            let textHeight = url.boundingRect(with: CGSize(width: urlWidth, height: .greatestFiniteMagnitude),
                                              options: [.usesLineFragmentOrigin, .usesFontLeading]).height
            let lineHeight = ceil(font.ascender - font.descender + font.leading)
            content = CGSize(width: width, height: min(ceil(textHeight), CGFloat(Style.linkMaxLines) * lineHeight) + 12)
        } else if kind == .link || kind == .text {
            content = CGSize(width: minimumWidth - horizontalInsets, height: 56)
        } else {
            return CGSize(width: widthLimit, height: heightLimit)
        }
        return CGSize(width: min(widthLimit, max(minimumWidth, ceil(content.width) + horizontalInsets)),
                      height: min(heightLimit, ceil(content.height + chrome)))
    }

    func setState(_ state: PaperState, actionsAvailable: Bool, canDismiss: Bool) {
        dismiss.isEnabled = canDismiss
        readyActions.isHidden = true
        cancel.isHidden = true
        progress.isHidden = true
        switch state {
        case let .receiving(bytes, total):
            feedback = nil
            status.stringValue = "Receiving"
            setDetail(total == 0 ? "Waiting for the original…" :
                bytes == total ? "Verifying original…" :
                "\(ByteCountFormatter.string(fromByteCount: Int64(bytes), countStyle: .file)) of \(ByteCountFormatter.string(fromByteCount: Int64(total), countStyle: .file))")
            progress.maxValue = Double(max(total, 1))
            progress.doubleValue = Double(bytes)
            cancel.isHidden = false
            progress.isHidden = false
            preview.file = nil
            notePreview?.document.file = nil
        case .interrupted:
            feedback = nil
            status.stringValue = "Interrupted"
            setDetail("Retry from the sender.")
            preview.file = nil
            notePreview?.document.file = nil
        case .ready(let content):
            status.stringValue = "Ready"
            readyActions.isHidden = false
            save.isEnabled = actionsAvailable
            primary.isEnabled = actionsAvailable
            if let note = content.note, let notePreview {
                notePreview.setText(note)
                notePreview.document.file = actionsAvailable ? content.file : nil
                preview.isHidden = true
                notePreview.isHidden = false
                setDetail("Drag note to use as a text file")
            } else if let file = content.file {
                if readyFile == nil { prepare(file) }
                preview.file = actionsAvailable ? file : nil
                setDetail("\(file.url.pathExtension.uppercased()) · Drag preview to use")
            } else if let link = content.link {
                preview.isHidden = true
                destination.isHidden = false
                destination.stringValue = link.absoluteString
                destination.toolTip = link.absoluteString
                setDetail("Web link")
            }
            if let feedback { setDetail(feedback.text, isError: feedback.isError) }
        }
    }

    private func prepare(_ file: InboxFile) {
        readyFile = file
        heading.stringValue = file.name
        heading.toolTip = file.name
        preview.setAccessibilityLabel(file.name)
        if kind == .screenshot, photoSize == nil,
           let source = CGImageSourceCreateWithURL(file.url as CFURL, nil),
           let thumbnail = CGImageSourceCreateThumbnailAtIndex(source, 0, [
                kCGImageSourceCreateThumbnailFromImageAlways: true,
                kCGImageSourceCreateThumbnailWithTransform: true,
                kCGImageSourceThumbnailMaxPixelSize: 1024,
           ] as CFDictionary) {
            setPreviewImage(NSImage(cgImage: thumbnail, size: .zero))
        }
        guard kind == .document || kind == .video else { return }
        let fallback = NSWorkspace.shared.icon(forFile: file.url.path)
        fallback.size = NSSize(width: 72, height: 72)
        preview.image = fallback
        preview.imageScaling = .scaleNone
        let request = QLThumbnailGenerator.Request(fileAt: file.url,
            size: CGSize(width: 270, height: 300), scale: window?.backingScaleFactor ?? 2,
            representationTypes: [.thumbnail])
        thumbnailTask = Task { [weak self] in
            if let thumbnail = try? await QLThumbnailGenerator.shared.generateBestRepresentation(for: request) {
                self?.setPreviewImage(thumbnail.nsImage)
            }
        }
    }

    func toggleVideo() {
        guard kind == .video, let file = readyFile else { return }
        if playing {
            pauseVideo()
            return
        }
        if player == nil {
            let player = AVPlayer(url: file.url)
            player.isMuted = true
            let layer = AVPlayerLayer(player: player)
            preview.layer?.addSublayer(layer)
            layer.frame = preview.bounds
            self.player = player
            playerLayer = layer
            playbackEnd = NotificationCenter.default.addObserver(forName: .AVPlayerItemDidPlayToEndTime,
                object: player.currentItem, queue: .main) { [weak self] _ in
                MainActor.assumeIsolated {
                    self?.player?.seek(to: .zero)
                    self?.pauseVideo()
                }
            }
        }
        playerLayer?.isHidden = false
        player?.play()
        playing = true
        primary.title = "Pause"
    }

    func pauseVideo() {
        guard playing else { return }
        player?.pause()
        playerLayer?.isHidden = true
        primary.title = "Play Muted"
        playing = false
    }

    override func viewWillMove(toWindow newWindow: NSWindow?) {
        if newWindow == nil {
            pauseVideo()
            if let playbackEnd { NotificationCenter.default.removeObserver(playbackEnd) }
            playbackEnd = nil
            thumbnailTask?.cancel()
        }
        super.viewWillMove(toWindow: newWindow)
    }
}

private final class NotePreview: NSScrollView {
    final class Document: PaperPreview {
        override var isFlipped: Bool { true }
    }

    private final class NoteLabel: NSTextField {
        override func hitTest(_ point: NSPoint) -> NSView? { nil }
    }

    let document = Document(frame: .zero)
    private let label = NoteLabel(wrappingLabelWithString: "")
    private var text = NSAttributedString()
    private var measuredWidth: CGFloat = 0
    private var measuredHeight: CGFloat = 0
    private var measuredWidthLimit: CGFloat = 0
    private var measuredContentWidth: CGFloat = 0
    private let padding: CGFloat = 10
    private let labelInsets: CGFloat = 4

    init() {
        super.init(frame: .zero)
        drawsBackground = false
        hasVerticalScroller = true
        autohidesScrollers = true
        scrollerStyle = .overlay
        document.dragImage = NSImage(systemSymbolName: "doc.text", accessibilityDescription: "Text file")?
            .withSymbolConfiguration(.init(pointSize: 38, weight: .regular))
        documentView = document
        document.addSubview(label)
        label.maximumNumberOfLines = 0
        label.lineBreakMode = .byCharWrapping
    }

    required init?(coder: NSCoder) { nil }

    func setText(_ note: String) {
        guard text.string != note else { return }
        let style = NSMutableParagraphStyle()
        style.lineBreakMode = .byCharWrapping
        text = NSAttributedString(string: note, attributes: [
            .font: NSFont.systemFont(ofSize: 14),
            .foregroundColor: NSColor.labelColor,
            .paragraphStyle: style,
        ])
        label.attributedStringValue = text
        measuredWidth = 0
        measuredWidthLimit = 0
        needsLayout = true
    }

    func width(upTo limit: CGFloat) -> CGFloat {
        if limit != measuredWidthLimit {
            measuredWidthLimit = limit
            let width = text.boundingRect(with: CGSize(width: max(1, limit - 2 * padding - labelInsets),
                                                       height: .greatestFiniteMagnitude),
                                          options: [.usesLineFragmentOrigin, .usesFontLeading]).width
            measuredContentWidth = min(limit, ceil(width) + 2 * padding + labelInsets)
        }
        return measuredContentWidth
    }

    func height(for width: CGFloat) -> CGFloat {
        let wrapWidth = max(1, width - 2 * padding - labelInsets)
        if wrapWidth != measuredWidth {
            measuredWidth = wrapWidth
            measuredHeight = ceil(text.boundingRect(with: NSSize(width: wrapWidth, height: .greatestFiniteMagnitude),
                options: [.usesLineFragmentOrigin, .usesFontLeading]).height) + 2 * padding
        }
        return measuredHeight
    }

    override func layout() {
        super.layout()
        let width = contentSize.width
        let textHeight = height(for: width)
        let documentHeight = max(contentSize.height, textHeight)
        document.frame = NSRect(x: 0, y: 0, width: width, height: documentHeight)
        label.frame = NSRect(x: padding, y: padding,
                             width: max(1, width - 2 * padding), height: max(1, textHeight - 2 * padding))
    }
}
