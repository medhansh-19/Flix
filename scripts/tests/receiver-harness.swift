import Foundation
import Network
import AppKit

func output(_ event: String, _ values: [String: Any] = [:]) {
    var message = values
    message["event"] = event
    guard var data = try? JSONSerialization.data(withJSONObject: message) else {
        fatalError("Could not encode harness event")
    }
    data.append(0x0A)
    FileHandle.standardOutput.write(data)
}

@main
struct ReceiverHarness {
    static func main() throws {
        let directory = URL(fileURLWithPath: CommandLine.arguments[1], isDirectory: true)
        let inbox = TemporaryInbox(directory: directory.appendingPathComponent("inbox", isDirectory: true))
        // Keep integration tests independent of a running Flix app.
        let testPort: UInt16 = 45840
        let receiver = try FlixReceiver(
            storageDirectory: directory.appendingPathComponent("settings", isDirectory: true),
            inbox: inbox, loopbackPort: testPort,
            onEvent: { event in
                switch event {
                case let .internetReceiverReady(ready):
                    output("internetReceiver", ["ready": ready, "port": testPort])
                case let .listening(port):
                    output("listening", ["port": port])
                case let .unavailable(message):
                    output(message.contains("sleeps") ? "suspended" : "unavailable", ["message": message])
                case let .pairingRequest(id, name):
                    output("pairingRequest", ["id": id, "name": name])
                case let .pairingsChanged(devices):
                    output("devices", ["devices": devices.map { ["id": $0.id.uuidString, "name": $0.name] }])
                case let .preview(id, name, preview):
                    var values: [String: Any] = ["id": id.uuidString, "name": name, "kind": preview.kind.rawValue]
                    if let landingX = preview.landingX { values["landingX"] = landingX }
                    output("preview", values)
                case let .progress(id, receivedBytes, byteCount):
                    output("progress", ["id": id.uuidString, "receivedBytes": receivedBytes, "byteCount": byteCount])
                case let .interrupted(id):
                    output("interrupted", ["id": id.uuidString])
                case let .ready(id, content, _, restored):
                    var values: [String: Any] = ["id": id.uuidString, "restored": restored]
                    if let file = content.file { values["path"] = file.url.path }
                    if let link = content.link { values["url"] = link.absoluteString }
                    if let note = content.note { values["note"] = note }
                    output("ready", values)
                case let .openClipboardLink(id, url):
                    output("openClipboardLink", ["id": id.uuidString, "url": url.absoluteString])
                case let .removed(id):
                    output("removed", ["id": id.uuidString])
                }
            }
        )
        receiver.start()

        var browser: NWBrowser?
        while let line = readLine() {
            let fields = line.split(separator: " ", maxSplits: 1)
            switch fields.first {
            case "internet-on": receiver.setInternetEnabled(true)
            case "internet-off": receiver.setInternetEnabled(false)
            case "sleep": receiver.suspend()
            case "wake": receiver.resume()
            case "qr":
                guard fields.count == 2 else { continue }
                let path = String(fields[1])
                receiver.issuePairingCode { code in
                    guard let code,
                          let image = PairingQR.image(PairingQR.payload(code)),
                          let tiff = image.tiffRepresentation,
                          let bitmap = NSBitmapImageRep(data: tiff),
                          let png = bitmap.representation(using: .png, properties: [:]),
                          let data = try? JSONEncoder().encode(code),
                          var values = try? JSONSerialization.jsonObject(with: data) as? [String: Any]
                    else { output("noCode"); return }
                    do { try png.write(to: URL(fileURLWithPath: path), options: .atomic) }
                    catch { output("noCode"); return }
                    values["qrPayload"] = PairingQR.payload(code)
                    output("qr", values)
                }
            case "pair":
                receiver.issuePairingCode { code in
                    if let code,
                       let data = try? JSONEncoder().encode(code),
                       let values = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
                        output("code", values)
                    } else {
                        output("noCode")
                    }
                }
            case "approve", "deny":
                if fields.count == 2 {
                    receiver.respondToPairing(id: String(fields[1]), approved: fields[0] == "approve")
                }
            case "revoke":
                if fields.count == 2, let id = UUID(uuidString: String(fields[1])) { receiver.revoke(id: id) }
            case "dismiss":
                if fields.count == 2, let id = UUID(uuidString: String(fields[1])) { receiver.dismiss(id: id) }
            case "discover":
                guard fields.count == 2 else { continue }
                let fingerprint = String(fields[1])
                let discovery = NWBrowser(
                    for: .bonjourWithTXTRecord(type: FlixReceiver.serviceType, domain: "local."),
                    using: .tcp
                )
                discovery.browseResultsChangedHandler = { results, _ in
                    for result in results {
                        if case let .bonjour(record) = result.metadata,
                           record["version"] == "1",
                           record["certificateSHA256"] == fingerprint {
                            output("discovered")
                        }
                    }
                }
                browser?.cancel()
                browser = discovery
                discovery.start(queue: .global())
            default:
                fatalError("Unknown harness command")
            }
        }
        browser?.cancel()
        receiver.stop()
    }
}
