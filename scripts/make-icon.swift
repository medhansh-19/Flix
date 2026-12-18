import AppKit

let destination = URL(fileURLWithPath: CommandLine.arguments[1], isDirectory: true)
try FileManager.default.createDirectory(at: destination, withIntermediateDirectories: true)
for size in [16, 32, 128, 256, 512] {
    for scale in [1, 2] {
        let pixels = size * scale
        let bitmap = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: pixels, pixelsHigh: pixels,
            bitsPerSample: 8, samplesPerPixel: 4, hasAlpha: true, isPlanar: false,
            colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0)!
        let context = NSGraphicsContext(bitmapImageRep: bitmap)!
        NSGraphicsContext.saveGraphicsState()
        NSGraphicsContext.current = context
        context.cgContext.scaleBy(x: CGFloat(pixels) / 1024, y: CGFloat(pixels) / 1024)
        NSColor(srgbRed: 0.14, green: 0.32, blue: 0.24, alpha: 1).setFill()
        NSBezierPath(roundedRect: NSRect(x: 20, y: 20, width: 984, height: 984), xRadius: 220, yRadius: 220).fill()
        context.cgContext.saveGState()
        context.cgContext.translateBy(x: 512, y: 512)
        context.cgContext.rotate(by: -0.14)
        NSColor(srgbRed: 0.72, green: 0.79, blue: 0.69, alpha: 1).setFill()
        NSBezierPath(roundedRect: NSRect(x: -255, y: -285, width: 510, height: 615), xRadius: 30, yRadius: 30).fill()
        context.cgContext.restoreGState()
        NSColor(srgbRed: 0.976, green: 0.973, blue: 0.953, alpha: 1).setFill()
        NSBezierPath(roundedRect: NSRect(x: 295, y: 197, width: 510, height: 615), xRadius: 30, yRadius: 30).fill()
        NSColor(srgbRed: 0.14, green: 0.32, blue: 0.24, alpha: 1).setFill()
        NSBezierPath(roundedRect: NSRect(x: 365, y: 355, width: 370, height: 375), xRadius: 14, yRadius: 14).fill()
        NSGraphicsContext.restoreGraphicsState()
        let suffix = scale == 2 ? "@2x" : ""
        try bitmap.representation(using: .png, properties: [:])!.write(
            to: destination.appendingPathComponent("icon_\(size)x\(size)\(suffix).png"))
    }
}
