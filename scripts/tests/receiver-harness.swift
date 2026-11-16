import Foundation
import Network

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
        let receiver = try FlixReceiver(
            storageDirectory: directory.appendingPathComponent("settings", isDirectory: true),
            inbox: inbox,
            onEvent: { event in
                switch event {
                case let .listening(port):
                    output("listening", ["port": port])
                case let .unavailable(message):
                    output("unavailable", ["message": message])
                case let .pairingRequest(id, name):
                    output("pairingRequest", ["id": id, "name": name])
                case let .pairingsChanged(devices):
                    output("devices", ["devices": devices.map { ["id": $0.id.uuidString, "name": $0.name] }])
                case let .preview(id, name, _):
                    output("preview", ["id": id.uuidString, "name": name])
                case let .progress(id, receivedBytes, byteCount):
                    output("progress", ["id": id.uuidString, "receivedBytes": receivedBytes, "byteCount": byteCount])
                case let .interrupted(id):
                    output("interrupted", ["id": id.uuidString])
                case let .ready(id, screenshot):
                    output("ready", ["id": id.uuidString, "path": screenshot.url.path])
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
