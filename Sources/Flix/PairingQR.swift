import AppKit
import CoreImage.CIFilterBuiltins

enum PairingQR {
    // A compact payload needs fewer modules than the verbose copyable JSON.
    // The TLS fingerprint, expiring secret and Mac approval are unchanged.
    static func payload(_ code: PairingCode) -> String {
        var components = URLComponents()
        components.scheme = "flix"
        components.host = "pair"
        components.queryItems = [
            URLQueryItem(name: "v", value: "1"),
            URLQueryItem(name: "h", value: code.host),
            URLQueryItem(name: "p", value: String(code.port)),
            URLQueryItem(name: "f", value: code.certificateSHA256),
            URLQueryItem(name: "s", value: code.secret),
            URLQueryItem(name: "e", value: String(code.expiresAt)),
        ]
        return components.string!
    }

    static func image(_ payload: String) -> NSImage? {
        let generator = CIFilter.qrCodeGenerator()
        generator.message = Data(payload.utf8)
        generator.correctionLevel = "M"
        guard let output = generator.outputImage else { return nil }
        let scale = max(1, floor(336 / (output.extent.width + 8)))
        let scaled = output.transformed(by: CGAffineTransform(scaleX: scale, y: scale))
        let extent = scaled.extent.insetBy(dx: -4 * scale, dy: -4 * scale)
        let white = CIImage(color: .white).cropped(to: extent)
        guard let cgImage = CIContext().createCGImage(scaled.composited(over: white), from: extent) else { return nil }
        return NSImage(cgImage: cgImage, size: NSSize(width: extent.width, height: extent.height))
    }
}

final class PairingQRView: NSImageView {
    override func draw(_ dirtyRect: NSRect) {
        NSGraphicsContext.current?.imageInterpolation = .none
        super.draw(dirtyRect)
    }
}
