import Foundation

enum ArrivalKind: String, Codable, Sendable {
    case screenshot, link, video, document, text

    static let textByteLimit = 256 * 1024

    var label: String {
        switch self {
        case .screenshot: "Screenshot"
        case .link: "Link"
        case .video: "Video"
        case .document: "Document"
        case .text: "Text"
        }
    }

    var symbol: String {
        switch self {
        case .screenshot: "photo"
        case .link: "link"
        case .video: "film"
        case .document: "doc"
        case .text: "text.alignleft"
        }
    }

    var fileExtensions: Set<String> {
        switch self {
        case .screenshot: ["png", "jpg", "jpeg", "heic", "heif", "webp"]
        case .link: []
        case .video: ["mp4"]
        case .document: ["pdf", "txt"]
        case .text: ["txt"]
        }
    }
}

enum ArrivalContent: Sendable {
    case file(InboxFile)
    case link(URL)
    case text(InboxFile, String)

    var file: InboxFile? {
        switch self {
        case .file(let file), .text(let file, _): file
        case .link: nil
        }
    }

    var link: URL? {
        if case .link(let url) = self { url } else { nil }
    }

    var note: String? {
        if case .text(_, let note) = self { note } else { nil }
    }

    static func note(from bytes: Data) -> String? {
        guard (1...ArrivalKind.textByteLimit).contains(bytes.count) else { return nil }
        let note = String(decoding: bytes, as: UTF8.self)
        return bytes.elementsEqual(note.utf8) ? note : nil
    }

    static func webURL(from bytes: Data) -> URL? {
        guard let text = String(data: bytes, encoding: .utf8),
              !text.unicodeScalars.contains(where: { CharacterSet.whitespacesAndNewlines.contains($0) ||
                  CharacterSet.controlCharacters.contains($0) }),
              let parts = URLComponents(string: text),
              let scheme = parts.scheme?.lowercased(), ["https", "http"].contains(scheme),
              let host = parts.host, !host.isEmpty, parts.user == nil, parts.password == nil
        else { return nil }
        return parts.url
    }
}
