import AppKit
import CoreImage
import QuartzCore

/// A short-lived surface for the warped preview. The actual card stays at its final size.
@MainActor final class PaperArrival: NSObject {
    private static let duration = 0.42
    private static let renderer = CIContext(options: [.cacheIntermediates: false])

    private static let warp = CIWarpKernel(source: """
        kernel vec2 unfold(vec4 lower, vec4 upper, vec2 sourceSize) {
            vec2 point = destCoord();
            float y = (point.y - lower.z) / (upper.z - lower.z);
            if (y < 0.0 || y > 1.0) return vec2(-2.0);
            float bend = smoothstep(0.0, 1.0, y);
            float center = mix(lower.x, upper.x, bend);
            float width = mix(lower.y, upper.y, bend);
            float x = (point.x - center) / width + 0.5;
            if (x < 0.0 || x > 1.0) return vec2(-2.0);
            return vec2(x, y) * sourceSize;
        }
        """)

    private let panel: NSPanel
    private let surface = CALayer()
    private let image: CIImage
    private let warp: CIWarpKernel
    private let start: CGRect
    private let end: CGRect
    private let scale: CGFloat
    private let onFinish: () -> Void
    private var began = 0.0
    private var timer: Timer?

    init?(image: CGImage, origin: CGPoint, destination: CGRect, scale: CGFloat, onFinish: @escaping () -> Void) {
        guard let warp = Self.warp else { return nil }
        let seed = CGRect(x: origin.x - 19, y: origin.y - 7, width: 38, height: 14)
        let frame = seed.union(destination).integral.insetBy(dx: -2, dy: -2)
        self.start = seed.offsetBy(dx: -frame.minX, dy: -frame.minY)
        self.end = destination.offsetBy(dx: -frame.minX, dy: -frame.minY)
        self.image = CIImage(cgImage: image)
        self.warp = warp
        self.scale = scale
        self.onFinish = onFinish
        panel = NSPanel(contentRect: frame, styleMask: [.borderless, .nonactivatingPanel],
                        backing: .buffered, defer: false)
        super.init()
        panel.isOpaque = false
        panel.backgroundColor = .clear
        panel.hasShadow = false
        panel.level = .floating
        panel.hidesOnDeactivate = false
        panel.ignoresMouseEvents = true
        panel.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary, .ignoresCycle]
        let host = NSView(frame: CGRect(origin: .zero, size: frame.size))
        host.wantsLayer = true
        host.layer?.addSublayer(surface)
        surface.contentsScale = scale
        panel.contentView = host
    }

    func play() {
        guard render(progress: 0) else { onFinish(); return }
        panel.orderFrontRegardless()
        began = CACurrentMediaTime()
        let timer = Timer(timeInterval: 1.0 / 60, target: self, selector: #selector(tick), userInfo: nil, repeats: true)
        self.timer = timer
        RunLoop.main.add(timer, forMode: .common)
    }

    func stop() {
        timer?.invalidate()
        timer = nil
        panel.orderOut(nil)
        surface.contents = nil
    }

    @objc private func tick() {
        let progress = (CACurrentMediaTime() - began) / Self.duration
        if progress >= 1 || !render(progress: progress) { onFinish() }
    }

    private func render(progress: Double) -> Bool {
        // The upper edge pulls the paper out first. The lower edge catches up
        // near the end, leaving the curved neck visible during the travel.
        let top = eased(progress / 0.82)
        let bottom = eased((progress - 0.18) / 0.82)
        let leftTop = mix(start.minX, end.minX, top)
        let leftBottom = mix(start.minX, end.minX, bottom)
        let rightTop = mix(start.maxX, end.maxX, top)
        let rightBottom = mix(start.maxX, end.maxX, bottom)
        let maxY = mix(start.maxY, end.maxY, top)
        let minY = mix(start.minY, end.minY, bottom)
        let left = min(leftTop, leftBottom)
        let right = max(rightTop, rightBottom)
        let bounds = CGRect(x: left, y: minY, width: right - left, height: maxY - minY)
        let pixels = bounds.applying(CGAffineTransform(scaleX: scale, y: scale)).integral
        let lower = CIVector(x: (leftBottom + rightBottom) * scale / 2, y: (rightBottom - leftBottom) * scale, z: minY * scale, w: 0)
        let upper = CIVector(x: (leftTop + rightTop) * scale / 2, y: (rightTop - leftTop) * scale, z: maxY * scale, w: 0)
        let sourceSize = CIVector(x: image.extent.width, y: image.extent.height)
        let sourceExtent = image.extent
        guard let warped = warp.apply(extent: pixels, roiCallback: { _, _ in sourceExtent },
                                      image: image, arguments: [lower, upper, sourceSize]),
              let frame = Self.renderer.createCGImage(warped, from: pixels) else { return false }
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        surface.frame = pixels.applying(CGAffineTransform(scaleX: 1 / scale, y: 1 / scale))
        surface.contents = frame
        CATransaction.commit()
        return true
    }

    private func eased(_ fraction: Double) -> CGFloat {
        let value = CGFloat(min(max(fraction, 0), 1))
        return value * value * (3 - 2 * value)
    }

    private func mix(_ from: CGFloat, _ to: CGFloat, _ amount: CGFloat) -> CGFloat {
        from + (to - from) * amount
    }
}
