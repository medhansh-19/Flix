import Foundation
import Network

struct HTTPRequest {
    let method: String
    let path: String
    let headers: [String: String]
    let length: Int

    init?(header: Data) {
        guard let text = String(data: header, encoding: .ascii) else { return nil }
        let lines = text.components(separatedBy: "\r\n")
        guard let first = lines.first else { return nil }
        let request = first.split(separator: " ", omittingEmptySubsequences: false)
        guard request.count == 3, !request[0].isEmpty, request[1].hasPrefix("/"),
              request[2] == "HTTP/1.1" || request[2] == "HTTP/1.0" else { return nil }
        var headers: [String: String] = [:]
        for line in lines.dropFirst() {
            guard let colon = line.firstIndex(of: ":") else { return nil }
            let name = line[..<colon].lowercased()
            guard !name.isEmpty, name.utf8.allSatisfy({ byte in
                (97...122).contains(byte) || (48...57).contains(byte) || byte == 45
            }), headers[name] == nil else { return nil }
            headers[name] = line[line.index(after: colon)...].trimmingCharacters(in: .whitespaces)
        }
        guard headers["transfer-encoding"] == nil else { return nil }
        let textLength = headers["content-length"] ?? "0"
        guard !textLength.isEmpty, textLength.utf8.allSatisfy({ (48...57).contains($0) }),
              let length = Int(textLength) else { return nil }
        self.method = String(request[0])
        self.path = String(request[1])
        self.headers = headers
        self.length = length
    }
}

struct HTTPResponse {
    let status: Int
    let json: [String: any Sendable]

    static func error(_ status: Int, _ message: String) -> Self {
        .init(status: status, json: ["error": message])
    }

    var encoded: Data {
        let reason = switch status {
        case 100: "Continue"
        case 200: "OK"
        case 202: "Accepted"
        case 400: "Bad Request"
        case 401: "Unauthorized"
        case 404: "Not Found"
        case 409: "Conflict"
        case 410: "Gone"
        case 413: "Content Too Large"
        case 422: "Unprocessable Content"
        case 500: "Internal Server Error"
        case 503: "Service Unavailable"
        default: "Error"
        }
        let payload = (try? JSONSerialization.data(withJSONObject: json)) ?? Data("{}".utf8)
        var response = Data(("HTTP/1.1 \(status) \(reason)\r\nContent-Type: application/json\r\n"
            + "Cache-Control: no-store\r\nContent-Length: \(payload.count)\r\nConnection: close\r\n\r\n").utf8)
        response.append(payload)
        return response
    }
}

enum HTTPBody {
    case reject(HTTPResponse)
    case collect((Data) -> HTTPResponse)
    case stream(write: (Data) throws -> Void, finish: () -> HTTPResponse, abort: () -> Void)
}

// Network.framework callbacks and every invocation run on one serial queue.
final class HTTPPeer: @unchecked Sendable {
    private static let headerLimit = 8 * 1024
    private static let receiveSize = 64 * 1024
    private static let idleTimeout: TimeInterval = 15
    private static let requestTimeout: TimeInterval = 120

    let connection: NWConnection
    private let queue: DispatchQueue
    private let chooseBody: (HTTPRequest) -> HTTPBody
    private let didClose: () -> Void
    private var buffer = Data()
    private var body: HTTPBody?
    private var left = 0
    private var closed = false
    private var responding = false
    private var lastActivity = Date.now
    private let started = Date.now

    init(connection: NWConnection, queue: DispatchQueue, chooseBody: @escaping (HTTPRequest) -> HTTPBody,
         didClose: @escaping () -> Void) {
        self.connection = connection
        self.queue = queue
        self.chooseBody = chooseBody
        self.didClose = didClose
    }

    func start() {
        connection.stateUpdateHandler = { [weak self] state in
            guard let self else { return }
            switch state {
            case .ready: self.read()
            case .failed, .cancelled: self.close()
            default: break
            }
        }
        connection.start(queue: queue)
        checkTimeout()
    }

    private func checkTimeout() {
        queue.asyncAfter(deadline: .now() + 2) { [weak self] in
            guard let self, !self.closed else { return }
            let now = Date.now
            if now.timeIntervalSince(self.lastActivity) >= Self.idleTimeout ||
                now.timeIntervalSince(self.started) >= Self.requestTimeout {
                self.close()
            } else {
                self.checkTimeout()
            }
        }
    }

    func close() {
        guard !closed else { return }
        closed = true
        if case .stream(_, _, let abort) = body { abort() }
        body = nil
        connection.stateUpdateHandler = nil
        connection.cancel()
        didClose()
    }

    private func read() {
        connection.receive(minimumIncompleteLength: 1, maximumLength: Self.receiveSize) {
            [weak self] data, _, complete, error in
            guard let self, !self.closed, !self.responding else { return }
            if let data, !data.isEmpty {
                self.lastActivity = .now
                self.consume(data)
            }
            if self.responding { return }
            if complete || error != nil { self.close() }
            else { self.read() }
        }
    }

    private func consume(_ data: Data) {
        if body != nil {
            consumeBody(data)
            return
        }
        buffer.append(data)
        guard let split = buffer.range(of: Data("\r\n\r\n".utf8)) else {
            if buffer.count > Self.headerLimit { send(.error(400, "Request headers are too large.")) }
            return
        }
        guard split.lowerBound <= Self.headerLimit,
              let request = HTTPRequest(header: buffer[..<split.lowerBound]) else {
            send(.error(400, "Invalid request headers."))
            return
        }
        let firstBody = Data(buffer[split.upperBound...])
        buffer.removeAll(keepingCapacity: false)
        body = chooseBody(request)
        if case .reject(let response) = body { send(response); return }
        left = request.length
        if left > 0, request.headers["expect"]?.lowercased() == "100-continue" {
            connection.send(content: Data("HTTP/1.1 100 Continue\r\n\r\n".utf8),
                            completion: .contentProcessed { [weak self] error in
                if error != nil { self?.close() }
            })
        }
        consumeBody(firstBody)
    }

    private func consumeBody(_ data: Data) {
        guard let body else { return }
        guard data.count <= left else {
            if case .stream(_, _, let abort) = body { abort() }
            self.body = nil
            send(.error(400, "Request exceeds Content-Length."))
            return
        }
        left -= data.count
        switch body {
        case .collect(let finish):
            buffer.append(data)
            if left == 0 {
                self.body = nil
                send(finish(buffer))
            }
        case .stream(let write, let finish, let abort):
            do {
                if !data.isEmpty { try write(data) }
                if left == 0 {
                    self.body = nil
                    send(finish())
                }
            } catch {
                self.body = nil
                abort()
                send(.error(500, "Could not stage the original."))
            }
        case .reject: break
        }
    }

    private func send(_ response: HTTPResponse) {
        guard !closed, !responding else { return }
        responding = true
        connection.send(content: response.encoded, contentContext: .finalMessage, isComplete: true,
                        completion: .contentProcessed { [weak self] _ in self?.close() })
    }
}
