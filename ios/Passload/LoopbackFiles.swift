import Foundation
import Network

/// Serves only this app's bundled WebRTC engine and the files selected for a live share.
/// Binding to 127.0.0.1 keeps the HTTP endpoints out of the local network.
final class LoopbackFiles: @unchecked Sendable {
    enum Content {
        case bytes(Data)
        case file(URL, Int64)
        var length: Int64 {
            switch self {
            case .bytes(let data): Int64(data.count)
            case .file(_, let size): size
            }
        }
    }

    struct Resource {
        var content: Content
        var mime: String
        var expires: Date = .distantFuture
    }

    private let queue = DispatchQueue(label: "site.aymen.passload.web-engine")
    private let listener: NWListener
    private var resources: [String: Resource] = [:]
    private var clients = Set<ObjectIdentifier>()

    init() throws {
        let parameters = NWParameters.tcp
        parameters.requiredLocalEndpoint = .hostPort(host: .ipv4(IPv4Address("127.0.0.1")!), port: .any)
        listener = try NWListener(using: parameters)
        for (name, mime) in ["index.html": "text/html; charset=utf-8", "bridge.js": "text/javascript",
                             "host.js": "text/javascript", "wire.js": "text/javascript", "pipe.js": "text/javascript",
                             "socket-meeting.js": "text/javascript", "language.js": "text/javascript", "locales.json": "application/json"] {
            guard let url = Bundle.main.url(forResource: name, withExtension: nil, subdirectory: "Engine") else {
                throw TransferError.fileUnavailable
            }
            resources["/engine/" + name] = Resource(content: .bytes(try Data(contentsOf: url)), mime: mime)
        }
        listener.newConnectionHandler = { [weak self] connection in self?.accept(connection) ?? connection.cancel() }
    }

    func start(onReady: @escaping (Result<URL, Error>) -> Void) {
        listener.stateUpdateHandler = { [weak self] state in
            switch state {
            case .ready:
                if let port = self?.listener.port?.rawValue, let url = URL(string: "http://127.0.0.1:\(port)/engine/index.html") {
                    onReady(.success(url))
                }
            case .failed(let error): onReady(.failure(error))
            default: break
            }
        }
        listener.start(queue: queue)
    }

    func add(token: String, expires: Date, files: [PreparedShare.File], manifest: Data, archive: PreparedShare.File?) {
        queue.sync {
            let prefix = "/s/\(token)/"
            resources[prefix + "manifest"] = Resource(content: .bytes(manifest), mime: "application/json", expires: expires)
            for (index, file) in files.enumerated() {
                resources[prefix + "files/\(index)"] = Resource(content: .file(file.url, file.size),
                                                                 mime: "application/octet-stream", expires: expires)
            }
            if let archive {
                resources[prefix + "all.zip"] = Resource(content: .file(archive.url, archive.size), mime: "application/zip", expires: expires)
            }
        }
    }

    func remove(token: String) {
        queue.sync {
            let prefix = "/s/\(token)/"
            resources = resources.filter { !$0.key.hasPrefix(prefix) }
        }
    }

    private func accept(_ client: NWConnection) {
        guard clients.count < 24 else { client.cancel(); return }
        let id = ObjectIdentifier(client)
        clients.insert(id)
        client.stateUpdateHandler = { [weak self, weak client] state in
            switch state {
            case .failed, .cancelled: self?.clients.remove(id); client?.cancel()
            default: break
            }
        }
        client.start(queue: queue)
        let guardTime = DispatchWorkItem { [weak client] in client?.cancel() }
        queue.asyncAfter(deadline: .now() + 6, execute: guardTime)
        readRequest(client, bytes: Data(), deadline: guardTime)
    }

    private func readRequest(_ client: NWConnection, bytes: Data, deadline: DispatchWorkItem) {
        client.receive(minimumIncompleteLength: 1, maximumLength: 8192) { [weak self] data, _, complete, error in
            guard let self, error == nil, let data else { client.cancel(); return }
            let all = bytes + data
            guard all.count <= 8192 else { client.cancel(); return }
            if let end = all.range(of: Data("\r\n\r\n".utf8)) {
                deadline.cancel()
                self.respond(client, headers: String(decoding: all[..<end.lowerBound], as: UTF8.self))
            } else if complete { client.cancel() }
            else { self.readRequest(client, bytes: all, deadline: deadline) }
        }
    }

    private func respond(_ client: NWConnection, headers: String) {
        let lines = headers.components(separatedBy: "\r\n")
        let request = lines.first?.split(separator: " ") ?? []
        let host = "host: 127.0.0.1:\(listener.port?.rawValue ?? 0)"
        guard request.count == 3, request[0] == "GET", lines.dropFirst().contains(where: { $0.lowercased() == host }),
              let resource = resources[String(request[1])], resource.expires > Date() else {
            let body = Data("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".utf8)
            client.send(content: body, completion: .contentProcessed { _ in client.cancel() })
            return
        }
        let path = String(request[1])
        let header = Data("HTTP/1.1 200 OK\r\nContent-Type: \(resource.mime)\r\nContent-Length: \(resource.content.length)\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nConnection: close\r\n\r\n".utf8)
        switch resource.content {
        case .bytes(let bytes):
            client.send(content: header + bytes, completion: .contentProcessed { _ in client.cancel() })
        case .file(let url, let size):
            guard let reader = try? FileHandle(forReadingFrom: url) else { client.cancel(); return }
            client.send(content: header, completion: .contentProcessed { [weak self] error in
                if let self, error == nil { self.sendFile(client, path: path, reader: reader, remaining: size) }
                else { try? reader.close(); client.cancel() }
            })
        }
    }

    private func sendFile(_ client: NWConnection, path: String, reader: FileHandle, remaining: Int64) {
        guard remaining > 0, let resource = resources[path], resource.expires > Date(),
              let block = try? reader.read(upToCount: Int(min(remaining, 256 * 1024))), !block.isEmpty else {
            try? reader.close()
            client.cancel()
            return
        }
        client.send(content: block, completion: .contentProcessed { [weak self] error in
            if let self, error == nil {
                self.sendFile(client, path: path, reader: reader, remaining: remaining - Int64(block.count))
            } else { try? reader.close(); client.cancel() }
        })
    }

    deinit { listener.cancel() }
}
