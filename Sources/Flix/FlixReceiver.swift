import CoreGraphics
import CryptoKit
import Foundation
import ImageIO
import Network
import OSLog
import Security
import SystemConfiguration

private enum TransferState: String {
    case offered, receiving, interrupted, ready, dismissed
}

struct PairingCode: Codable, Sendable {
    let version = 1
    let host: String
    let port: UInt16
    let certificateSHA256: String
    let secret: String
    let expiresAt: Int

    enum CodingKeys: String, CodingKey {
        case version, host, port, certificateSHA256, secret, expiresAt
    }
}

struct PairedDevice: Codable, Sendable {
    let id: UUID
    let name: String
}

struct TransferPreview: Sendable {
    let image: CGImage?
    let kind: ArrivalKind
    let landingX: Double?
}

enum ReceiverEvent: Sendable {
    case listening(UInt16)
    case internetReceiverReady(Bool)
    case unavailable(String)
    case pairingRequest(id: String, name: String)
    case pairingsChanged([PairedDevice])
    case preview(id: UUID, name: String, image: TransferPreview)
    case progress(id: UUID, receivedBytes: Int, byteCount: Int)
    case interrupted(id: UUID)
    case ready(id: UUID, content: ArrivalContent, receivedAt: Date, restored: Bool)
    case openClipboardLink(id: UUID, url: URL)
    case removed(id: UUID)
}

// All listener, peer, pairing and transfer state is confined to queue.
final class FlixReceiver: @unchecked Sendable {
    static let internetPort: UInt16 = 45839
    static let serviceType = "_flix._tcp"
    var positioningFingerprint: String { identity.fingerprint }
    private static let previewLimit = 512 * 1024
    private static let originalLimit = 2 * 1024 * 1024 * 1024
    private static let stagedLimit = 4 * originalLimit
    private static let offerLifetime: TimeInterval = 15 * 60
    private static let pendingOriginalLifetime: TimeInterval = 120
    private static let pairingLifetime = 120

    private struct PairRequest: Decodable {
        let name: String
        let secret: String
    }

    private struct Credential: Codable {
        let device: PairedDevice
        let digest: String
    }

    private enum PairingState {
        case pending, approved(device: UUID, token: String), denied
    }

    private struct PendingPairing {
        let name: String
        let expiresAt: Date
        var state: PairingState
    }

    private struct Offer: Decodable, Equatable {
        let name: String
        let byteCount: Int
        let sha256: String
        let kind: ArrivalKind?
        let landingX: Double?
        let openInSafari: Bool?

        var itemKind: ArrivalKind { kind ?? .screenshot }
    }

    private final class Transfer {
        let id: UUID
        let owner: UUID
        let offer: Offer
        var state = TransferState.offered
        var updatedAt = Date.now
        var receivedBytes = 0
        var upload: Upload?
        var content: ArrivalContent?
        var preview: Data?
        var landingX: Double?

        init(id: UUID, owner: UUID, offer: Offer) {
            self.id = id
            self.owner = owner
            self.offer = offer
            landingX = offer.landingX
        }

        var response: HTTPResponse {
            .init(status: 200, json: [
                "state": state.rawValue, "receivedBytes": receivedBytes, "byteCount": offer.byteCount,
            ])
        }
    }

    private final class Upload {
        let url: URL
        let file: FileHandle
        let peerID: UUID
        var hash = SHA256()
        var lastPercentage = -1

        init(url: URL, file: FileHandle, peerID: UUID) {
            self.url = url
            self.file = file
            self.peerID = peerID
        }
    }

    private let logger = Logger(subsystem: "dev.flix.mac", category: "receiver")
    private let queue = DispatchQueue(label: "dev.flix.mac.receiver")
    private let identity: ReceiverIdentity
    private let credentialsFile: URL
    private let androidUpdates: AndroidUpdates
    private let journal: ArrivalJournal
    private let inbox: TemporaryInbox
    private let onEvent: @Sendable (ReceiverEvent) -> Void
    private var listener: NWListener?
    private var internetListener: NWListener?
    private var internetEnabled = false
    private var internetPeers: Set<UUID> = []
    private var port: UInt16?
    private var peers: [UUID: HTTPPeer] = [:]
    private var code: PairingCode?
    private var pairings: [String: PendingPairing] = [:]
    private var credentials: [String: Credential]
    private var transfers: [UUID: Transfer] = [:]
    private var sleeping = false
    private var running = false
    private var monitor: NWPathMonitor?
    private var retry: DispatchWorkItem?
    private var sweepGeneration = 0
    private var restored = false
    private var lastCleanup = Date.distantPast

    private let loopbackPort: UInt16

    init(storageDirectory: URL, inbox: TemporaryInbox, loopbackPort: UInt16 = FlixReceiver.internetPort,
         onEvent: @escaping @Sendable (ReceiverEvent) -> Void) throws {
        identity = try ReceiverIdentity(directory: storageDirectory)
        credentialsFile = storageDirectory.appendingPathComponent("paired-devices.plist")
        var knownDevices: [String: Credential] = [:]
        do {
            for credential in try PropertyListDecoder().decode([Credential].self,
                                                                 from: Data(contentsOf: credentialsFile)) {
                knownDevices[credential.digest] = credential
            }
        } catch let error as CocoaError where error.code == .fileReadNoSuchFile { }
        credentials = knownDevices
        androidUpdates = AndroidUpdates(directory: storageDirectory.appendingPathComponent("android-updates", isDirectory: true))
        journal = ArrivalJournal(directory: storageDirectory.appendingPathComponent("arrivals", isDirectory: true))
        self.loopbackPort = loopbackPort
        self.inbox = inbox
        self.onEvent = onEvent
        try inbox.removeAbandonedUploads()
    }

    func setInternetEnabled(_ enabled: Bool) {
        queue.async {
            self.internetEnabled = enabled
            if enabled { self.startInternetListener() }
            else { self.stopInternetListener() }
        }
    }

    func start() {
        queue.async {
            guard !self.running else { return }
            self.running = true
            if !self.restored {
                self.restored = true
                self.restoreArrivals()
            }
            let monitor = NWPathMonitor()
            self.monitor = monitor
            monitor.pathUpdateHandler = { [weak self] path in
                guard let self, self.running else { return }
                if path.status == .satisfied && self.listener == nil { self.startListener() }
            }
            monitor.start(queue: self.queue)
            self.startListener()
        }
    }

    func stop() {
        queue.sync {
            running = false
            retry?.cancel()
            retry = nil
            monitor?.cancel()
            monitor = nil
            suspendListener()
            for transfer in transfers.values { _ = persist(transfer) }
        }
    }

    func suspend() {
        queue.async {
            self.sleeping = true
            self.retry?.cancel()
            self.retry = nil
            self.suspendListener()
            self.onEvent(.unavailable("Receiver paused while the Mac sleeps."))
        }
    }

    func resume() {
        queue.async {
            self.sleeping = false
            guard self.running else { return }
            self.startListener()
        }
    }

    private func suspendListener() {
        stopInternetListener()
        listener?.stateUpdateHandler = nil
        listener?.cancel()
        listener = nil
        port = nil
        code = nil
        sweepGeneration += 1
        for peer in Array(peers.values) { peer.close() }
    }

    private func retryListener() {
        guard running, retry == nil else { return }
        let task = DispatchWorkItem { [weak self] in
            guard let self else { return }
            self.retry = nil
            guard self.running else { return }
            self.startListener()
        }
        retry = task
        queue.asyncAfter(deadline: .now() + 3, execute: task)
    }

    func issuePairingCode(reply: @escaping @Sendable (PairingCode?) -> Void) {
        queue.async {
            guard let port = self.port, let secret = try? secureToken() else { reply(nil); return }
            let localHost = SCDynamicStoreCopyLocalHostName(nil) as String?
            let host = localHost.map { "\($0).local" } ?? ProcessInfo.processInfo.hostName
            let code = PairingCode(host: host, port: port, certificateSHA256: self.identity.fingerprint,
                                   secret: secret, expiresAt: Int(Date.now.timeIntervalSince1970) + Self.pairingLifetime)
            self.code = code
            reply(code)
        }
    }

    func endPairingCode(secret: String) {
        queue.async {
            if self.code?.secret == secret { self.code = nil }
        }
    }

    func respondToPairing(id: String, approved: Bool) {
        queue.async {
            guard var request = self.pairings[id], request.expiresAt > .now,
                  case .pending = request.state else { return }
            request.state = .denied
            defer { self.pairings[id] = request }
            guard approved, self.credentials.count < 32, let token = try? secureToken() else { return }

            let device = PairedDevice(id: UUID(), name: request.name)
            let digest = digestHex(SHA256.hash(data: Data(token.utf8)))
            let credential = Credential(device: device, digest: digest)
            var updated = self.credentials
            updated[digest] = credential
            guard self.storeCredentials(updated) else { return }
            request.state = .approved(device: device.id, token: token)
        }
    }

    func revoke(id: UUID) {
        queue.async {
            guard self.storeCredentials(self.credentials.filter { $0.value.device.id != id }) else { return }
            self.pairings = self.pairings.filter {
                if case .approved(let device, _) = $0.value.state { return device != id }
                return true
            }
            for transfer in self.transfers.values where transfer.owner == id && transfer.state != .ready {
                self.dismissTransfer(transfer)
            }
        }
    }

    func dismiss(id: UUID) {
        queue.async {
            guard let transfer = self.transfers[id] else { return }
            self.dismissTransfer(transfer)
        }
    }

    func cancel(id: UUID) {
        queue.async {
            guard let transfer = self.transfers[id], transfer.state == .receiving else { return }
            self.interrupt(transfer)
        }
    }

    private func startListener() {
        startInternetListener()
        guard running, !sleeping, listener == nil else { return }
        do {
            let parameters = try receiverParameters()
            let listener = try NWListener(using: parameters)
            listener.service = NWListener.Service(name: nil, type: Self.serviceType,
                                                  txtRecord: NWTXTRecord([
                                                      "version": "1", "certificateSHA256": identity.fingerprint,
                                                  ]))
            listener.stateUpdateHandler = { [weak self, weak listener] state in
                guard let self, self.listener === listener else { return }
                switch state {
                case .ready:
                    guard let port = listener?.port?.rawValue else { return }
                    self.port = port
                    self.logger.notice("Listening on HTTPS port \(port, privacy: .public)")
                    self.onEvent(.listening(port))
                case .waiting(let error):
                    self.port = nil
                    self.logger.error("HTTPS receiver waiting: \(error.localizedDescription)")
                    self.onEvent(.unavailable("Waiting for local network access. Check Wi-Fi and macOS Privacy & Security."))
                case .failed(let error):
                    self.logger.error("HTTPS receiver failed: \(error.localizedDescription)")
                    self.suspendListener()
                    let message: String
                    if case .posix(let code) = error, code == .EACCES || code == .EPERM {
                        message = "Allow Flix in System Settings → Privacy & Security → Local Network."
                    } else {
                        message = "Reconnecting to the local network…"
                    }
                    self.onEvent(.unavailable(message))
                    self.retryListener()
                default: break
                }
            }
            listener.newConnectionHandler = { [weak self, weak listener] connection in
                guard let self, self.listener === listener else { connection.cancel(); return }
                self.accept(connection, internet: false)
            }
            self.listener = listener
            listener.start(queue: queue)
            emitPairings()
            sweepGeneration += 1
            sweep(generation: sweepGeneration)
        } catch {
            logger.error("Could not create HTTPS receiver: \(error.localizedDescription)")
            onEvent(.unavailable("Couldn’t start the local receiver. Retrying…"))
            retryListener()
        }
    }

    private func receiverParameters() throws -> NWParameters {
        let tls = NWProtocolTLS.Options()
        guard let localIdentity = sec_identity_create(identity.identity) else {
            throw CocoaError(.fileReadCorruptFile)
        }
        sec_protocol_options_set_local_identity(tls.securityProtocolOptions, localIdentity)
        sec_protocol_options_set_min_tls_protocol_version(tls.securityProtocolOptions, .TLSv12)
        sec_protocol_options_add_tls_application_protocol(tls.securityProtocolOptions, "http/1.1")
        let parameters = NWParameters(tls: tls, tcp: .init())
        parameters.acceptLocalOnly = true
        return parameters
    }

    private func startInternetListener() {
        guard running, !sleeping, internetEnabled, internetListener == nil else { return }
        do {
            let parameters = try receiverParameters()
            parameters.requiredLocalEndpoint = .hostPort(host: "127.0.0.1",
                                                        port: NWEndpoint.Port(rawValue: loopbackPort)!)
            let listener = try NWListener(using: parameters)
            listener.stateUpdateHandler = { [weak self, weak listener] state in
                guard let self, self.internetListener === listener else { return }
                switch state {
                case .ready: self.onEvent(.internetReceiverReady(true))
                case .waiting: self.onEvent(.internetReceiverReady(false))
                case .failed(let error):
                    self.logger.error("Internet receiver failed: \(error.localizedDescription)")
                    self.stopInternetListener()
                default: break
                }
            }
            listener.newConnectionHandler = { [weak self, weak listener] connection in
                guard let self, self.internetListener === listener else { connection.cancel(); return }
                self.accept(connection, internet: true)
            }
            internetListener = listener
            listener.start(queue: queue)
        } catch {
            logger.error("Could not create internet receiver: \(error.localizedDescription)")
            onEvent(.internetReceiverReady(false))
        }
    }

    private func stopInternetListener() {
        internetListener?.stateUpdateHandler = nil
        internetListener?.cancel()
        internetListener = nil
        for id in Array(internetPeers) { peers[id]?.close() }
        onEvent(.internetReceiverReady(false))
    }

    private func accept(_ connection: NWConnection, internet: Bool) {
        guard peers.count < 32 else { connection.cancel(); return }
        let id = UUID()
        let peer = HTTPPeer(connection: connection, queue: queue, chooseBody: { [weak self] request in
            self?.route(request, peerID: id, internet: internet) ?? .reject(.error(503, "Receiver unavailable."))
        }, didClose: { [weak self] in
            self?.peers.removeValue(forKey: id)
            self?.internetPeers.remove(id)
        })
        if internet { internetPeers.insert(id) }
        peers[id] = peer
        peer.start()
    }

    private func emitPairings() {
        onEvent(.pairingsChanged(credentials.values.map(\.device).sorted {
            $0.name.localizedStandardCompare($1.name) == .orderedAscending
        }))
    }

    @discardableResult
    private func storeCredentials(_ updated: [String: Credential]) -> Bool {
        do {
            try writePrivateFile(PropertyListEncoder().encode(Array(updated.values)), to: credentialsFile)
            credentials = updated
            emitPairings()
            return true
        } catch {
            logger.error("Could not save paired devices: \(error.localizedDescription)")
            return false
        }
    }

    private func route(_ request: HTTPRequest, peerID: UUID, internet: Bool) -> HTTPBody {
        prune()
        let path = request.path.split(separator: "/", omittingEmptySubsequences: false).dropFirst()
        let parts = Array(path)
        if internet && parts.prefix(2) != ["v1", "transfers"] {
            return .reject(.error(404, "Route not found."))
        }
        if parts == ["v1", "pair"], request.method == "POST" {
            guard (1...4096).contains(request.length) else {
                return .reject(.error(413, "Invalid pairing request size."))
            }
            return .collect { [self] data in acceptPairing(data) }
        }
        if parts.count == 3, parts[0] == "v1", parts[1] == "pair", request.method == "GET" {
            guard request.length == 0 else { return .reject(.error(400, "Unexpected request body.")) }
            return .collect { [self] _ in pairingStatus(String(parts[2])) }
        }
        if parts.count >= 3, parts.prefix(3) == ["v1", "android", "update"] {
            guard authorizedDevice(request) != nil else { return .reject(.error(401, "A paired device is required.")) }
            guard request.method == "GET", request.length == 0 else {
                return .reject(.error(400, "Use GET without a body."))
            }
            if parts.count == 3 {
                return .collect { [self] _ in
                    .init(status: 200, json: androidUpdates.latest()?.json ?? ["available": false])
                }
            }
            if parts.count == 5, parts[4] == "apk",
               let download = androidUpdates.download(hash: String(parts[3])) {
                return .collect { _ in .init(status: 200, json: [:], download: download) }
            }
            return .reject(.error(404, "Unknown Android build."))
        }
        guard parts.count == 3 || parts.count == 4, parts[0] == "v1", parts[1] == "transfers",
              let id = UUID(uuidString: String(parts[2])) else {
            return .reject(.error(404, "Route not found."))
        }
        guard let owner = authorizedDevice(request) else {
            return .reject(.error(401, "A paired device is required."))
        }
        let transfer = transfers[id]
        if let transfer, transfer.owner != owner {
            return .reject(.error(409, "Transfer ID is unavailable."))
        }
        let action = parts.count == 4 ? parts[3] : ""
        if request.method == "POST", action == "offer" {
            guard (1...4096).contains(request.length) else {
                return .reject(.error(413, "Invalid offer size."))
            }
            return .collect { [self] in acceptOffer($0, id: id, owner: owner) }
        }
        guard let transfer else { return .reject(.error(404, "Unknown transfer.")) }
        switch (request.method, action) {
        case ("GET", ""):
            guard request.length == 0 else { return .reject(.error(400, "Unexpected request body.")) }
            return .collect { _ in transfer.response }
        case ("DELETE", ""):
            guard request.length == 0 else { return .reject(.error(400, "Unexpected request body.")) }
            return .collect { [self] _ in
                if transfer.state == .offered {
                    return .error(409, "A preview is required before canceling an original.")
                }
                if transfer.state == .receiving {
                    interrupt(transfer)
                }
                return transfer.response
            }
        case ("POST", "commit"):
            guard (1...1024).contains(request.length) else { return .reject(.error(400, "Invalid landing position.")) }
            return .collect { [self] data in
                struct Commit: Decodable { let landingX: Double }
                guard let commit = try? JSONDecoder().decode(Commit.self, from: data),
                      (0...1).contains(commit.landingX) else { return .error(400, "Invalid landing position.") }
                guard transfer.state == .offered else { return transfer.response }
                let previousAim = transfer.landingX
                transfer.landingX = commit.landingX
                guard persist(transfer) else {
                    transfer.landingX = previousAim
                    return .error(500, "Could not preserve this arrival.")
                }
                return transfer.response
            }
        case ("PUT", "preview"):
            guard (0...Self.previewLimit).contains(request.length),
                  request.length > 0 || transfer.offer.itemKind != .screenshot else {
                return .reject(.error(413, "The preview is too large or empty."))
            }
            return .collect { [self] in acceptPreview($0, transfer: transfer) }
        case ("PUT", "original"):
            return beginOriginal(request, transfer: transfer, peerID: peerID)
        default: return .reject(.error(404, "Route not found."))
        }
    }

    private func acceptPairing(_ data: Data) -> HTTPResponse {
        guard let request = try? JSONDecoder().decode(PairRequest.self, from: data),
              let name = visibleName(request.name, maxBytes: 128) else {
            return .error(400, "A device name and pairing secret are required.")
        }
        guard let code, code.expiresAt > Int(Date.now.timeIntervalSince1970),
              code.secret == request.secret else {
            return .error(401, "The pairing code is incorrect or expired.")
        }
        guard pairings.count < 8, credentials.count < 32 else {
            return .error(503, "Too many devices or pairing requests.")
        }
        guard let id = try? secureToken() else { return .error(500, "Could not create pairing request.") }
        self.code = nil
        pairings[id] = PendingPairing(name: name, expiresAt: .now.addingTimeInterval(120), state: .pending)
        onEvent(.pairingRequest(id: id, name: name))
        return .init(status: 202, json: ["id": id, "state": "pending"])
    }

    private func pairingStatus(_ id: String) -> HTTPResponse {
        guard let request = pairings[id], request.expiresAt > .now else {
            return .error(404, "The pairing request expired.")
        }
        switch request.state {
        case .pending: return .init(status: 200, json: ["state": "pending"])
        case .denied: return .init(status: 200, json: ["state": "denied"])
        case .approved(_, let token): return .init(status: 200, json: ["state": "approved", "token": token])
        }
    }

    private func authorizedDevice(_ request: HTTPRequest) -> UUID? {
        guard let header = request.headers["authorization"], header.hasPrefix("Bearer "),
              header.utf8.count == 50 else { return nil }
        let digest = digestHex(SHA256.hash(data: Data(header.dropFirst(7).utf8)))
        return credentials[digest]?.device.id
    }

    private func acceptOffer(_ data: Data, id: UUID, owner: UUID) -> HTTPResponse {
        guard credentials.values.contains(where: { $0.device.id == owner }) else {
            return .error(401, "A paired device is required.")
        }
        guard let input = try? JSONDecoder().decode(Offer.self, from: data),
              let name = visibleName(input.name, maxBytes: 230), name != ".", name != "..",
              !name.contains("/"), !name.contains("\\"),
              input.openInSafari != true || input.itemKind == .link,
              input.landingX.map({ (0...1).contains($0) }) ?? true,
              input.sha256.utf8.count == 64,
              input.sha256.utf8.allSatisfy({ (48...57).contains($0) || (97...102).contains($0) })
        else { return .error(400, "Invalid arrival metadata.") }
        guard (1...originalLimit(for: input.itemKind)).contains(input.byteCount) else {
            return .error(413, "The original exceeds the size limit or is empty.")
        }
        if [.video, .document, .text].contains(input.itemKind),
           !input.itemKind.fileExtensions.contains((name as NSString).pathExtension.lowercased()) {
            return .error(422, "Unsupported file extension for this item.")
        }
        let offer = Offer(name: name, byteCount: input.byteCount, sha256: input.sha256,
                          kind: input.itemKind, landingX: input.landingX,
                          openInSafari: input.openInSafari == true ? true : nil)
        if let existing = transfers[id] {
            guard existing.owner == owner, existing.offer == offer else {
                return .error(409, "Transfer ID is unavailable.")
            }
            return existing.response
        }
        let active = transfers.values.filter {
            $0.state != .dismissed && !($0.state == .ready && $0.offer.openInSafari == true)
        }
        guard transfers.count < 4096, active.count < 128,
              active.filter({ $0.owner == owner }).count < 32 else {
            return .error(503, "The receiver has too many arrivals.")
        }
        let transfer = Transfer(id: id, owner: owner, offer: offer)
        guard persist(transfer) else { return .error(500, "Could not preserve this arrival.") }
        transfers[id] = transfer
        return transfer.response
    }

    private func acceptPreview(_ data: Data, transfer: Transfer) -> HTTPResponse {
        guard transfers[transfer.id] === transfer, transfer.state != .dismissed else {
            return .error(410, "This arrival was dismissed.")
        }
        guard transfer.state == .offered else { return transfer.response }
        var image: CGImage?
        if !data.isEmpty {
            guard let source = CGImageSourceCreateWithData(data as CFData, nil),
                  let type = CGImageSourceGetType(source) as String?,
                  ["public.png", "public.jpeg"].contains(type),
                  imageSize(type: type, source: source, maximumPixels: 16_000_000) != nil,
                  let thumbnail = CGImageSourceCreateThumbnailAtIndex(source, 0, [
                    kCGImageSourceCreateThumbnailFromImageAlways: true,
                    kCGImageSourceCreateThumbnailWithTransform: true,
                    kCGImageSourceThumbnailMaxPixelSize: 1024,
                    kCGImageSourceShouldCacheImmediately: true,
                  ] as CFDictionary) else {
                return .error(422, "The preview must be a small PNG or JPEG.")
            }
            image = thumbnail
        }
        transfer.preview = data
        transfer.state = .receiving
        transfer.updatedAt = .now
        guard persist(transfer) else {
            transfer.state = .offered
            return .error(500, "Could not preserve this arrival.")
        }
        if transfer.offer.openInSafari == true { return transfer.response }
        onEvent(.preview(id: transfer.id, name: transfer.offer.name, image: TransferPreview(image: image, kind: transfer.offer.itemKind,
                                                landingX: transfer.landingX)))
        onEvent(.progress(id: transfer.id, receivedBytes: 0, byteCount: transfer.offer.byteCount))
        return transfer.response
    }

    private func beginOriginal(_ request: HTTPRequest, transfer: Transfer, peerID: UUID) -> HTTPBody {
        guard request.length == transfer.offer.byteCount else {
            return .reject(.error(422, "Content-Length does not match the offer."))
        }
        switch transfer.state {
        case .offered: return .reject(.error(409, "Send the preview before the original."))
        case .dismissed: return .reject(.error(410, "This arrival was dismissed."))
        case .ready:
            return .stream(write: { _ in }, finish: { transfer.response }, abort: {})
        case .receiving, .interrupted: break
        }

        guard transfer.upload == nil else { return .reject(.error(409, "The original is already uploading.")) }
        let stored = transfers.values.filter { $0.state == .ready || $0.upload != nil }
        guard stored.filter({ $0.upload != nil }).count < 4,
              stored.reduce(request.length, { $0 + $1.offer.byteCount }) <= Self.stagedLimit else {
            return .reject(.error(503, "The inbox is busy or full. Wait for another transfer or dismiss an arrival, then retry."))
        }

        do {
            let reservedBytes = stored.reduce(request.length) { total, other in
                total + (other.upload == nil ? 0 : other.offer.byteCount - other.receivedBytes)
            }
            if let available = try inbox.availableBytes(), available < reservedBytes {
                interrupt(transfer, closePeer: false)
                return .reject(.error(507, "Your Mac is out of space for the temporary copy. Free up space and retry."))
            }
            let (url, file) = try inbox.beginUpload()
            let upload = Upload(url: url, file: file, peerID: peerID)
            transfer.upload = upload
            transfer.state = .receiving
            transfer.receivedBytes = 0
            transfer.updatedAt = .now
            onEvent(.progress(id: transfer.id, receivedBytes: 0, byteCount: transfer.offer.byteCount))
            return .stream(write: { [self] data in
                try upload.file.write(contentsOf: data)
                upload.hash.update(data: data)
                transfer.receivedBytes += data.count
                let percentage = transfer.receivedBytes * 100 / transfer.offer.byteCount
                if percentage != upload.lastPercentage {
                    upload.lastPercentage = percentage
                    onEvent(.progress(id: transfer.id, receivedBytes: transfer.receivedBytes,
                                      byteCount: transfer.offer.byteCount))
                }
            }, finish: { [self] in
                finishOriginal(transfer, upload: upload)
            }, abort: { [self] in
                if transfer.upload === upload { interrupt(transfer, closePeer: false) }
            })
        } catch {
            interrupt(transfer, closePeer: false)
            return .reject(.error(500, "Could not open the staging file."))
        }
    }

    private func originalLimit(for kind: ArrivalKind) -> Int {
        switch kind {
        case .link: 4096
        case .text: ArrivalKind.textByteLimit
        default: Self.originalLimit
        }
    }

    private func finishOriginal(_ transfer: Transfer, upload: Upload) -> HTTPResponse {
        do {
            try upload.file.close()
            guard transfer.receivedBytes == transfer.offer.byteCount,
                  digestHex(upload.hash.finalize()) == transfer.offer.sha256 else {
                interrupt(transfer, closePeer: false)
                return .error(422, "Original failed the size or SHA-256 check.")
            }
            guard let content = try verifiedContent(transfer.offer, at: upload.url) else {
                interrupt(transfer, closePeer: false)
                return .error(422, "Unsupported or invalid \(transfer.offer.itemKind.label.lowercased()).")
            }
            transfer.upload = nil
            let clipboardLink = transfer.offer.openInSafari == true ? content.link : nil
            transfer.content = clipboardLink == nil ? content : nil
            transfer.state = .ready
            transfer.updatedAt = .now
            guard persist(transfer) else {
                if let file = content.file { try? inbox.discard(file) }
                transfer.content = nil
                interrupt(transfer, closePeer: false)
                return .error(500, "Could not preserve the verified original. Retry this transfer.")
            }
            if let clipboardLink {
                onEvent(.openClipboardLink(id: transfer.id, url: clipboardLink))
            } else {
                onEvent(.ready(id: transfer.id, content: content, receivedAt: transfer.updatedAt, restored: false))
            }
            return transfer.response
        } catch {
            interrupt(transfer, closePeer: false)
            return .error(500, "Could not finalize the staging file.")
        }
    }

    private func verifiedContent(_ offer: Offer, at url: URL) throws -> ArrivalContent? {
        let suppliedExtension = (offer.name as NSString).pathExtension.lowercased()
        let fileExtension: String
        switch offer.itemKind {
        case .screenshot:
            guard let source = CGImageSourceCreateWithURL(url as CFURL, nil),
                  let type = CGImageSourceGetType(source) as String?,
                  let detected = imageSize(type: type, source: source, maximumPixels: 50_000_000)
            else { return nil }
            fileExtension = detected
        case .link:
            guard let destination = ArrivalContent.webURL(from: try Data(contentsOf: url)) else { return nil }
            try inbox.discardUpload(at: url)
            return .link(destination)
        case .text:
            guard let note = ArrivalContent.note(from: try Data(contentsOf: url)) else { return nil }
            return .text(try inbox.finishUpload(at: url, named: offer.name, extension: "txt"), note)
        case .video, .document:
            let file = try FileHandle(forReadingFrom: url)
            defer { try? file.close() }
            let header = try file.read(upToCount: 12) ?? Data()
            switch suppliedExtension {
            case "mp4":
                guard header.count >= 12, header.dropFirst(4).prefix(4).elementsEqual("ftyp".utf8) else { return nil }
            case "pdf":
                guard header.starts(with: "%PDF-".utf8) else { return nil }
            case "txt":
                break
            default:
                return nil
            }
            fileExtension = suppliedExtension
        }
        let name = suppliedExtension == fileExtension || (suppliedExtension == "jpeg" && fileExtension == "jpg")
            ? offer.name : ((offer.name as NSString).deletingPathExtension + "." + fileExtension)
        return .file(try inbox.finishUpload(at: url, named: name, extension: fileExtension))
    }

    private func imageSize(type: String, source: CGImageSource, maximumPixels: Int) -> String? {
        let fileExtension = switch type {
        case "public.png": "png"
        case "public.jpeg": "jpg"
        case "public.heic": "heic"
        case "public.heif": "heif"
        case "org.webmproject.webp": "webp"
        default: ""
        }
        guard !fileExtension.isEmpty, CGImageSourceGetCount(source) >= 1,
              CGImageSourceGetStatusAtIndex(source, 0) == .statusComplete,
              let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [String: Any],
              let width = properties[kCGImagePropertyPixelWidth as String] as? Int,
              let height = properties[kCGImagePropertyPixelHeight as String] as? Int,
              (1...12_000).contains(width), (1...12_000).contains(height), width * height <= maximumPixels
        else { return nil }
        return fileExtension
    }

    private func interrupt(_ transfer: Transfer, closePeer: Bool = true) {
        transfer.state = .interrupted
        transfer.updatedAt = .now
        transfer.receivedBytes = 0
        if let upload = transfer.upload {
            transfer.upload = nil
            try? upload.file.close()
            try? inbox.discardUpload(at: upload.url)
            if closePeer { peers[upload.peerID]?.close() }
        }
        _ = persist(transfer)
        onEvent(.interrupted(id: transfer.id))
    }

    private func dismissTransfer(_ transfer: Transfer) {
        guard transfer.state != .dismissed else { return }
        if transfer.upload != nil { interrupt(transfer) }
        guard persist(transfer, state: .dismissed) else { return }
        if let file = transfer.content?.file {
            do { try inbox.discard(file) }
            catch {
                logger.error("Could not remove dismissed arrival; expiry cleanup will retry: \(error.localizedDescription)")
            }
        }
        transfer.content = nil
        transfer.state = .dismissed
        transfer.updatedAt = .now
        transfer.receivedBytes = 0
        transfer.preview = nil
        _ = persist(transfer)
        onEvent(.removed(id: transfer.id))
    }

    private func sweep(generation: Int) {
        guard running, listener != nil, generation == sweepGeneration else { return }
        prune()
        queue.asyncAfter(deadline: .now() + 5) { [weak self] in
            self?.sweep(generation: generation)
        }
    }

    @discardableResult private func persist(_ transfer: Transfer, state: TransferState? = nil) -> Bool {
        let effectiveState = state ?? transfer.state
        let file = effectiveState == .dismissed ? nil : transfer.content?.file
        let record = ArrivalRecord(id: transfer.id, owner: transfer.owner, name: transfer.offer.name,
            byteCount: transfer.offer.byteCount, sha256: transfer.offer.sha256, kind: transfer.offer.itemKind,
            openInSafari: transfer.offer.openInSafari,
            offeredLandingX: transfer.offer.landingX, landingX: transfer.landingX, state: effectiveState.rawValue,
            updatedAt: transfer.updatedAt, receivedAt: file?.receivedAt,
            original: file?.url.lastPathComponent, originalName: file?.name,
            link: effectiveState == .dismissed ? nil : transfer.content?.link,
            preview: effectiveState == .dismissed ? nil : transfer.preview)
        do { try journal.save(record); return true }
        catch { logger.error("Could not journal arrival: \(error.localizedDescription)"); return false }
    }

    private func restoreArrivals() {
        do {
            let records = try journal.load().sorted { $0.updatedAt < $1.updatedAt }
            for record in records {
                guard let state = TransferState(rawValue: record.state),
                      (1...originalLimit(for: record.kind)).contains(record.byteCount),
                      record.updatedAt <= .now,
                      Date.now.timeIntervalSince(record.receivedAt ?? record.updatedAt) < TemporaryInbox.lifetime
                else {
                    if let original = record.original,
                       let file = inbox.restore(filename: original, named: record.originalName ?? record.name,
                                                receivedAt: record.receivedAt ?? record.updatedAt) {
                        try? inbox.discard(file)
                    }
                    journal.remove(record.id)
                    continue
                }
                let offer = Offer(name: record.name, byteCount: record.byteCount, sha256: record.sha256,
                                  kind: record.kind, landingX: record.offeredLandingX, openInSafari: record.openInSafari)
                let transfer = Transfer(id: record.id, owner: record.owner, offer: offer)
                transfer.updatedAt = record.updatedAt
                transfer.landingX = record.landingX
                transfer.preview = record.preview
                transfer.state = state == .receiving ? .interrupted : state
                if state == .ready && offer.openInSafari != true {
                    if offer.itemKind == .link, let link = record.link,
                       ArrivalContent.webURL(from: Data(link.absoluteString.utf8)) != nil {
                        transfer.content = .link(link)
                    } else if let original = record.original,
                              let file = inbox.restore(filename: original, named: record.originalName ?? record.name,
                                                       receivedAt: record.receivedAt ?? record.updatedAt),
                              matchesOriginal(file, offer: offer) {
                        if offer.itemKind == .text {
                            if let bytes = try? Data(contentsOf: file.url), let note = ArrivalContent.note(from: bytes) {
                                transfer.content = .text(file, note)
                            } else {
                                transfer.state = .interrupted
                            }
                        } else {
                            transfer.content = .file(file)
                        }
                    } else {
                        transfer.state = .interrupted
                    }
                }
                if transfer.state == .ready { transfer.receivedBytes = offer.byteCount }
                transfers[record.id] = transfer
                _ = persist(transfer)
                guard offer.openInSafari != true, transfer.state != .offered, transfer.state != .dismissed else { continue }
                var image: CGImage?
                if let bytes = record.preview, !bytes.isEmpty,
                   let source = CGImageSourceCreateWithData(bytes as CFData, nil) {
                    image = CGImageSourceCreateThumbnailAtIndex(source, 0, [
                        kCGImageSourceCreateThumbnailFromImageAlways: true,
                        kCGImageSourceCreateThumbnailWithTransform: true,
                        kCGImageSourceThumbnailMaxPixelSize: 1024,
                    ] as CFDictionary)
                }
                onEvent(.preview(id: transfer.id, name: offer.name,
                    image: TransferPreview(image: image, kind: offer.itemKind, landingX: transfer.landingX)))
                if let content = transfer.content {
                    onEvent(.ready(id: transfer.id, content: content, receivedAt: transfer.updatedAt, restored: true))
                } else {
                    onEvent(.interrupted(id: transfer.id))
                }
            }
        } catch { logger.error("Could not restore arrivals: \(error.localizedDescription)") }
    }

    private func matchesOriginal(_ file: InboxFile, offer: Offer) -> Bool {
        do {
            let handle = try FileHandle(forReadingFrom: file.url)
            defer { try? handle.close() }
            guard try handle.seekToEnd() == UInt64(offer.byteCount) else { return false }
            try handle.seek(toOffset: 0)
            var remaining = offer.byteCount
            var hash = SHA256()
            while remaining > 0 {
                let count = try autoreleasepool {
                    let chunk = try handle.read(upToCount: min(256 * 1024, remaining)) ?? Data()
                    hash.update(data: chunk)
                    return chunk.count
                }
                guard count > 0 else { return false }
                remaining -= count
            }
            return digestHex(hash.finalize()) == offer.sha256
        } catch {
            return false
        }
    }

    private func prune() {
        let now = Date.now
        guard now.timeIntervalSince(lastCleanup) >= 1 else { return }
        lastCleanup = now
        pairings = pairings.filter { $0.value.expiresAt > now }
        for transfer in Array(transfers.values) where transfer.upload == nil {
            let age = now.timeIntervalSince(transfer.updatedAt)
            switch transfer.state {
            case .offered where age >= Self.offerLifetime:
                transfers.removeValue(forKey: transfer.id)
                journal.remove(transfer.id)
            case .receiving where age >= Self.pendingOriginalLifetime:
                interrupt(transfer, closePeer: false)
            case .interrupted where age >= TemporaryInbox.lifetime:
                dismissTransfer(transfer)
            case .dismissed where age >= TemporaryInbox.lifetime:
                transfers.removeValue(forKey: transfer.id)
                journal.remove(transfer.id)
            case .ready where transfer.offer.openInSafari == true && age >= TemporaryInbox.lifetime:
                transfers.removeValue(forKey: transfer.id)
                journal.remove(transfer.id)
            default: break
            }
        }
    }

    private func visibleName(_ raw: String, maxBytes: Int) -> String? {
        let name = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !name.isEmpty, name.utf8.count <= maxBytes,
              name.rangeOfCharacter(from: .controlCharacters) == nil else { return nil }
        return name
    }
}
