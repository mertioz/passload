import CryptoKit
import Foundation
import Network
import Security

enum TransferError: LocalizedError {
    case code, unavailable, invalidReply, emptySelection, fileUnavailable, storage

    var errorDescription: String? {
        switch self {
        case .code: L("InvalidPairCode")
        case .unavailable: L("ConnectionUnavailable")
        case .invalidReply: L("InvalidReply")
        case .emptySelection: L("DeviceSelectionTooLarge")
        case .fileUnavailable: L("PickingFailed")
        case .storage: L("Unavailable")
        }
    }
}

struct PairedComputer: Identifiable, Codable, Equatable {
    var id: String
    var name: String
    var secret: String
    var localAddress: String?
}

enum ComputerKeys {
    private static let item: [String: Any] = [
        kSecClass as String: kSecClassGenericPassword,
        kSecAttrService as String: "site.aymen.passload",
        kSecAttrAccount as String: "computers"
    ]

    static func read() -> [PairedComputer] {
        var query = item
        query[kSecReturnData as String] = true
        var result: CFTypeRef?
        guard SecItemCopyMatching(query as CFDictionary, &result) == errSecSuccess,
              let data = result as? Data else { return [] }
        return (try? JSONDecoder().decode([PairedComputer].self, from: data)) ?? []
    }

    static func save(_ computers: [PairedComputer]) throws {
        var value: [String: Any] = [kSecValueData as String: try JSONEncoder().encode(computers)]
        let updated = SecItemUpdate(item as CFDictionary, value as CFDictionary)
        if updated == errSecItemNotFound {
            value.merge(item) { _, latest in latest }
            value[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            guard SecItemAdd(value as CFDictionary, nil) == errSecSuccess else { throw TransferError.storage }
        } else if updated != errSecSuccess {
            throw TransferError.storage
        }
    }
}

struct DeviceTransport {
    private let relay = URL(string: "https://ppng.io/passload-devices-v1/")!
    private static let chunkSize = 256 * 1024
    private static let controlLimit = 4096

    private struct Hello: Encodable { let id: String; let kind: String; let name: String }
    private struct Reply: Decodable { let kind: String; let name: String?; let secret: String?; let challenge: String? }
    private struct Manifest: Encodable { let text: String; let files: [String] }
    private struct Receipt: Decodable { let ok: Bool }

    private final class NoRedirect: NSObject, URLSessionTaskDelegate {
        func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                        newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
            completionHandler(nil)
        }
    }

    private static let session: URLSession = {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.httpShouldSetCookies = false
        configuration.timeoutIntervalForRequest = 45
        configuration.timeoutIntervalForResource = 60 * 60
        return URLSession(configuration: configuration, delegate: NoRedirect(), delegateQueue: nil)
    }()

    static func pairingCode(_ input: String) throws -> String {
        var code = input.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        if code.hasPrefix("PASSLOAD-PAIR:") { code.removeFirst(14) }
        code = code.filter { !$0.isWhitespace && $0 != "-" }
            .replacingOccurrences(of: "O", with: "0")
            .replacingOccurrences(of: "I", with: "1")
            .replacingOccurrences(of: "L", with: "1")
        guard code.count == 16, code.allSatisfy({ "0123456789ABCDEFGHJKMNPQRSTVWXYZ".contains($0) }) else {
            throw TransferError.code
        }
        return code
    }

    func pair(code: String, localAddress: String?) async throws -> PairedComputer {
        let root = Data(try Self.pairingCode(code).utf8)
        let id = randomID()
        let (reply, local) = try await hello(root: root, id: id, kind: "pair", name: "iPhone", address: localAddress)
        defer { local?.close() }
        guard reply.kind == "paired", let name = reply.name, !name.isEmpty, let secret = reply.secret,
              Data(hex: secret)?.count == 32 else { throw TransferError.invalidReply }
        return PairedComputer(id: id, name: name, secret: secret, localAddress: localAddress)
    }

    func send(to computer: PairedComputer, text: String, files: [URL]) async throws {
        guard files.count <= 64, text.utf16.count <= 32_000,
              !files.isEmpty || !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            throw TransferError.emptySelection
        }
        let manifest = try JSONEncoder().encode(Manifest(text: text, files: files.map(\.lastPathComponent)))
        guard manifest.count <= Self.chunkSize, let root = Data(hex: computer.secret), root.count == 32 else {
            throw TransferError.invalidReply
        }
        let id = randomID()
        // The desktop gives the sender 35 seconds to start after returning its challenge.
        // Stream encrypted frames as the files are read so a large selection starts promptly.
        let (reply, local) = try await hello(root: root, id: id, kind: "send", name: "", address: computer.localAddress)
        defer { local?.close() }
        guard reply.kind == "ready", let challenge = reply.challenge, Data(hex: challenge)?.count == 16 else {
            throw TransferError.invalidReply
        }
        let route = "data/\(id)/\(challenge)"
        let receipt = "receipt/\(id)/\(challenge)"
        let key = derive(root, route)
        let result: Receipt
        if let local {
            try await writePayload(manifest: manifest, files: files, key: key) { try await local.write($0) }
            result = try JSONDecoder().decode(Receipt.self, from: open(try await local.receiveFrame(), key: derive(root, receipt)))
        } else {
            try await uploadPayload(manifest: manifest, files: files, key: key, url: endpoint(root, route))
            result = try await readReply(Receipt.self, root: root, route: receipt)
        }
        guard result.ok else { throw TransferError.unavailable }
    }

    private func hello(root: Data, id: String, kind: String, name: String, address: String?) async throws -> (Reply, DirectSocket?) {
        let payload = try JSONEncoder().encode(Hello(id: id, kind: kind, name: name))
        let frame = try seal(payload, key: derive(root, "hello"), sequence: 0)
        let response = "reply/\(id)"
        if let address, let local = DirectSocket(address: address) {
            do {
                try await local.open()
                try await local.write(derive(root, "lan").withUnsafeBytes { Data($0) } + frame)
                let reply = try open(try await local.receiveFrame(), key: derive(root, response))
                return (try JSONDecoder().decode(Reply.self, from: reply), local)
            } catch {
                local.close()
                try Task.checkCancellation()
            }
        }
        var request = URLRequest(url: endpoint(root, "hello"))
        request.httpMethod = "POST"
        request.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")
        request.httpBody = frame
        let log = try await responseBytes(request, limit: 4096)
        guard String(decoding: log, as: UTF8.self).range(of: "[ERROR]") == nil else { throw TransferError.unavailable }
        return (try await readReply(Reply.self, root: root, route: response), nil)
    }

    private func uploadPayload(manifest: Data, files: [URL], key: SymmetricKey, url: URL) async throws {
        // A bound stream lets URLSession send encrypted frames as they are read from Photos/Files.
        // It avoids a second full-size copy and starts delivering while the desktop is waiting.
        let pipe = try BoundUpload(bufferSize: 128 * 1024)
        defer { pipe.cancel() }
        let configuration = URLSessionConfiguration.ephemeral
        configuration.httpShouldSetCookies = false
        configuration.timeoutIntervalForRequest = 45
        configuration.timeoutIntervalForResource = 60 * 60
        let session = URLSession(configuration: configuration, delegate: pipe, delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")
        let task = session.uploadTask(withStreamedRequest: request)
        try await withTaskCancellationHandler {
            async let written: Void = {
                do {
                    try await writePayload(manifest: manifest, files: files, key: key) { try await pipe.write($0) }
                    pipe.finish()
                } catch {
                    pipe.cancel()
                    task.cancel()
                    throw error
                }
            }()
            try await pipe.start(task)
            try await written
        } onCancel: {
            pipe.cancel()
            task.cancel()
        }
    }

    private func writePayload(manifest: Data, files: [URL], key: SymmetricKey,
                              write: (Data) async throws -> Void) async throws {
        try await write(seal(manifest, key: key, sequence: 0))
        var sequence: UInt32 = 1
        for file in files {
            let access = file.startAccessingSecurityScopedResource()
            defer { if access { file.stopAccessingSecurityScopedResource() } }
            let reader = try FileHandle(forReadingFrom: file)
            defer { try? reader.close() }
            while let chunk = try reader.read(upToCount: Self.chunkSize), !chunk.isEmpty {
                try Task.checkCancellation()
                guard sequence < UInt32(Int32.max) else { throw TransferError.fileUnavailable }
                try await write(seal(chunk, key: key, sequence: sequence))
                sequence += 1
            }
            guard sequence < UInt32(Int32.max) else { throw TransferError.fileUnavailable }
            try await write(seal(Data(), key: key, sequence: sequence))
            sequence += 1
        }
    }

    private func endpoint(_ root: Data, _ route: String) -> URL {
        let key = derive(root, "relay/" + route)
        return relay.appendingPathComponent(key.withUnsafeBytes { Data($0).hex })
    }

    private func readReply<T: Decodable>(_ type: T.Type, root: Data, route: String) async throws -> T {
        let bytes = try await responseBytes(URLRequest(url: endpoint(root, route)), limit: Self.controlLimit + 32)
        return try JSONDecoder().decode(type, from: open(bytes, key: derive(root, route)))
    }

    private func responseBytes(_ request: URLRequest, limit: Int) async throws -> Data {
        let (bytes, result) = try await Self.session.bytes(for: request)
        guard let response = result as? HTTPURLResponse, (200...299).contains(response.statusCode) else {
            throw TransferError.unavailable
        }
        var frame = Data(capacity: limit)
        for try await byte in bytes {
            guard frame.count < limit else { throw TransferError.invalidReply }
            frame.append(byte)
        }
        return frame
    }

    private func derive(_ root: Data, _ purpose: String) -> SymmetricKey {
        SymmetricKey(data: Data(HMAC<SHA256>.authenticationCode(for: Data("passload/device/v1/\(purpose)".utf8),
                                                               using: SymmetricKey(data: root))))
    }

    private func seal(_ data: Data, key: SymmetricKey, sequence: UInt32) throws -> Data {
        let box = try AES.GCM.seal(data, using: key, authenticating: Data(bigEndian: sequence))
        guard let combined = box.combined else { throw TransferError.invalidReply }
        return Data(bigEndian: UInt32(combined.count)) + combined
    }

    private func open(_ frame: Data, key: SymmetricKey) throws -> Data {
        guard frame.count >= 32, frame.count <= Self.controlLimit + 32,
              Data(frame.prefix(4)).uint32 == frame.count - 4 else { throw TransferError.invalidReply }
        return try AES.GCM.open(AES.GCM.SealedBox(combined: frame.dropFirst(4)), using: key, authenticating: Data(bigEndian: 0))
    }

    private func randomID() -> String { SymmetricKey(size: .bits128).withUnsafeBytes { Data($0).hex } }
}

private extension Data {
    init(bigEndian value: UInt32) {
        var value = value.bigEndian
        self = Swift.withUnsafeBytes(of: &value) { Data($0) }
    }

    init?(hex: String) {
        let bytes = Array(hex.utf8)
        guard bytes.count.isMultiple(of: 2), !bytes.isEmpty else { return nil }
        var result = Data(capacity: bytes.count / 2)
        for index in stride(from: 0, to: bytes.count, by: 2) {
            guard let byte = UInt8(String(decoding: bytes[index...index + 1], as: UTF8.self), radix: 16) else { return nil }
            result.append(byte)
        }
        self = result
    }

    var hex: String { map { String(format: "%02x", $0) }.joined() }
    var uint32: Int { reduce(0) { ($0 << 8) | Int($1) } }
}
