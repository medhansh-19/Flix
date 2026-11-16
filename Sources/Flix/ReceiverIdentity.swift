import CryptoKit
import Foundation
import Security

func secureToken() throws -> String {
    var random = [UInt8](repeating: 0, count: 32)
    let status = random.withUnsafeMutableBytes { bytes in
        SecRandomCopyBytes(kSecRandomDefault, bytes.count, bytes.baseAddress!)
    }
    guard status == errSecSuccess else { throw CocoaError(.fileWriteUnknown) }
    return Data(random).base64EncodedString()
        .replacingOccurrences(of: "+", with: "-")
        .replacingOccurrences(of: "/", with: "_")
        .replacingOccurrences(of: "=", with: "")
}

func digestHex(_ digest: SHA256.Digest) -> String {
    digest.map { String(format: "%02x", $0) }.joined()
}

struct ReceiverIdentity {
    let identity: SecIdentity
    let fingerprint: String

    private struct Material: Codable {
        let key: Data
        let certificate: Data
    }

    init(directory: URL) throws {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true,
                                                attributes: [.posixPermissions: 0o700])
        let file = directory.appendingPathComponent("tls-identity.plist")
        let material: Material
        do {
            material = try PropertyListDecoder().decode(Material.self, from: Data(contentsOf: file))
        } catch let error as CocoaError where error.code == .fileReadNoSuchFile {
            material = try Self.generate(in: directory)
            try writePrivateFile(PropertyListEncoder().encode(material), to: file)
        }
        let attributes = [
            kSecAttrKeyClass: kSecAttrKeyClassPrivate,
            kSecAttrKeyType: kSecAttrKeyTypeRSA,
        ] as CFDictionary
        guard let certificate = SecCertificateCreateWithData(nil, material.certificate as CFData),
              let key = SecKeyCreateWithData(material.key as CFData, attributes, nil),
              let identity = SecIdentityCreate(nil, certificate, key)
        else { throw CocoaError(.fileReadCorruptFile) }
        self.identity = identity
        fingerprint = digestHex(SHA256.hash(data: material.certificate))
    }

    private static func generate(in directory: URL) throws -> Material {
        let attributes = [
            kSecAttrKeyType: kSecAttrKeyTypeRSA,
            kSecAttrKeySizeInBits: 2048,
        ] as CFDictionary
        guard let key = SecKeyCreateRandomKey(attributes, nil),
              let bytes = SecKeyCopyExternalRepresentation(key, nil) as Data?
        else { throw CocoaError(.fileWriteUnknown) }

        let setup = directory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: setup, withIntermediateDirectories: false,
                                                attributes: [.posixPermissions: 0o700])
        defer { try? FileManager.default.removeItem(at: setup) }

        let keyFile = setup.appendingPathComponent("key.pem")
        let certificateFile = setup.appendingPathComponent("certificate.der")
        let base64 = bytes.base64EncodedString(options: [.lineLength64Characters, .endLineWithLineFeed])
        let pem = "-----BEGIN RSA PRIVATE KEY-----\n\(base64)\n-----END RSA PRIVATE KEY-----\n"
        try writePrivateFile(Data(pem.utf8), to: keyFile)

        // Security generates the private key. The macOS openssl tool encodes and signs
        // the X.509 certificate used as this installation's pinned TLS identity.
        let process = Process()
        process.executableURL = URL(fileURLWithPath: "/usr/bin/openssl")
        process.arguments = [
            "req", "-new", "-x509", "-sha256", "-days", "3650", "-subj", "/CN=Flix",
            "-key", keyFile.path, "-outform", "DER", "-out", certificateFile.path,
        ]
        process.standardInput = FileHandle.nullDevice
        process.standardOutput = FileHandle.nullDevice
        process.standardError = FileHandle.nullDevice
        try process.run()
        process.waitUntilExit()
        guard process.terminationStatus == 0 else { throw CocoaError(.fileWriteUnknown) }
        return try Material(key: bytes, certificate: Data(contentsOf: certificateFile))
    }
}

// Write through a 0600 sibling so a permission change is never needed after publication.
func writePrivateFile(_ data: Data, to destination: URL) throws {
    let scratch = destination.deletingLastPathComponent().appendingPathComponent(UUID().uuidString)
    let descriptor = open(scratch.path, O_WRONLY | O_CREAT | O_EXCL, S_IRUSR | S_IWUSR)
    guard descriptor >= 0 else { throw CocoaError(.fileWriteUnknown) }
    defer { try? FileManager.default.removeItem(at: scratch) }
    let handle = FileHandle(fileDescriptor: descriptor, closeOnDealloc: true)
    try handle.write(contentsOf: data)
    try handle.close()
    guard rename(scratch.path, destination.path) == 0 else { throw CocoaError(.fileWriteUnknown) }
}
