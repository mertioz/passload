import Foundation
import Network

final class DirectSocket: @unchecked Sendable {
    private let connection: NWConnection
    private let queue = DispatchQueue(label: "site.aymen.passload.device-direct")
    private var readiness: CheckedContinuation<Void, Error>?

    static func canConnect(_ address: String) -> Bool {
        guard let ip = IPv4Address(address) else { return false }
        let bytes = Array(ip.rawValue)
        return bytes[0] == 10 || bytes[0] == 192 && bytes[1] == 168 ||
            bytes[0] == 172 && (16...31).contains(bytes[1]) || bytes[0] == 169 && bytes[1] == 254
    }

    init?(address: String) {
        guard Self.canConnect(address) else { return nil }
        connection = NWConnection(host: NWEndpoint.Host(address), port: 47832, using: .tcp)
    }

    func open() async throws {
        try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { continuation in
                queue.async {
                    self.readiness = continuation
                    self.connection.stateUpdateHandler = { [weak self] state in
                        switch state {
                        case .ready: self?.finishConnecting(.success(()))
                        case .failed(let error): self?.finishConnecting(.failure(error))
                        case .cancelled: self?.finishConnecting(.failure(TransferError.unavailable))
                        default: break
                        }
                    }
                    self.connection.start(queue: self.queue)
                    self.queue.asyncAfter(deadline: .now() + 4) { [weak self] in
                        guard let self, self.readiness != nil else { return }
                        self.finishConnecting(.failure(TransferError.unavailable))
                        self.close()
                    }
                }
            }
        } onCancel: { close() }
    }

    private func finishConnecting(_ result: Result<Void, Error>) {
        let waiting = readiness
        readiness = nil
        waiting?.resume(with: result)
    }

    func write(_ data: Data) async throws {
        let _: Void = try await exchange { done in
            self.connection.send(content: data, completion: .contentProcessed { error in
                if let error { done(.failure(error)) }
                else { done(.success(())) }
            })
        }
    }

    func receiveFrame() async throws -> Data {
        let header = try await read(4)
        let count = header.reduce(0) { ($0 << 8) | Int($1) }
        guard (28...4124).contains(count) else { throw TransferError.invalidReply }
        return header + (try await read(count))
    }

    private func read(_ count: Int) async throws -> Data {
        try await exchange { done in
            self.connection.receive(minimumIncompleteLength: count, maximumLength: count) { data, _, _, error in
                if let error { done(.failure(error)) }
                else if let data, data.count == count { done(.success(data)) }
                else { done(.failure(TransferError.invalidReply)) }
            }
        }
    }

    private func exchange<T>(_ operation: @escaping (@escaping (Result<T, Error>) -> Void) -> Void) async throws -> T {
        try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { continuation in
                queue.async {
                    guard case .ready = self.connection.state else {
                        continuation.resume(throwing: TransferError.unavailable)
                        return
                    }
                    let timeout = DispatchWorkItem {
                        continuation.resume(throwing: TransferError.unavailable)
                        self.close()
                    }
                    var completed = false
                    let finish: (Result<T, Error>) -> Void = { result in
                        guard !completed else { return }
                        completed = true
                        timeout.cancel()
                        continuation.resume(with: result)
                    }
                    self.queue.asyncAfter(deadline: .now() + 45) {
                        guard !completed else { return }
                        completed = true
                        timeout.perform()
                    }
                    operation(finish)
                }
            }
        } onCancel: { close() }
    }

    func close() { connection.cancel() }
}

/// A bounded body for URLSession's streamed POST. Files are encrypted while the reader drains the pipe.
final class BoundUpload: NSObject, URLSessionDataDelegate, @unchecked Sendable {
    private let input: InputStream
    private let output: OutputStream
    private let writer = DispatchQueue(label: "site.aymen.passload.encrypted-upload")
    private let lock = NSLock()
    private var stopped = false
    private var bodyProvided = false
    private var waiting: CheckedContinuation<Void, Error>?
    private var log = Data()

    init(bufferSize: Int) throws {
        var source: InputStream?
        var sink: OutputStream?
        Stream.getBoundStreams(withBufferSize: bufferSize, inputStream: &source, outputStream: &sink)
        guard let source, let sink else { throw TransferError.unavailable }
        input = source
        output = sink
        super.init()
        output.open()
    }

    func start(_ task: URLSessionUploadTask) async throws {
        try await withCheckedThrowingContinuation { continuation in
            let started = lock.withLock {
                guard !stopped else { return false }
                waiting = continuation
                return true
            }
            if started { task.resume() }
            else { continuation.resume(throwing: TransferError.unavailable) }
        }
    }

    func write(_ data: Data) async throws {
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
            writer.async {
                do {
                    try data.withUnsafeBytes { bytes in
                        guard let first = bytes.bindMemory(to: UInt8.self).baseAddress else { return }
                        var offset = 0
                        var deadline = DispatchTime.now() + 45
                        while offset < bytes.count {
                            guard !self.lock.withLock({ self.stopped }), DispatchTime.now() < deadline else {
                                throw TransferError.unavailable
                            }
                            if !self.output.hasSpaceAvailable {
                                Thread.sleep(forTimeInterval: 0.01)
                                continue
                            }
                            let written = self.output.write(first.advanced(by: offset), maxLength: bytes.count - offset)
                            guard written > 0 else { throw self.output.streamError ?? TransferError.unavailable }
                            offset += written
                            deadline = DispatchTime.now() + 45
                        }
                    }
                    continuation.resume()
                } catch { continuation.resume(throwing: error) }
            }
        }
    }

    func finish() { writer.async { self.output.close() } }

    func cancel() {
        lock.withLock { stopped = true }
        finish()
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, needNewBodyStream completionHandler: @escaping (InputStream?) -> Void) {
        let stream: InputStream? = lock.withLock {
            guard !bodyProvided, !stopped else { return nil }
            bodyProvided = true
            return input
        }
        completionHandler(stream)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse,
                    completionHandler: @escaping (URLSession.ResponseDisposition) -> Void) {
        let ok = (response as? HTTPURLResponse).map { (200...299).contains($0.statusCode) } ?? false
        completionHandler(ok ? .allow : .cancel)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        if log.count + data.count > 4096 { dataTask.cancel() }
        else { log.append(data) }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        let result = lock.withLock {
            let continuation = waiting
            waiting = nil
            stopped = true
            return continuation
        }
        finish()
        if let error { result?.resume(throwing: error) }
        else if String(decoding: log, as: UTF8.self).contains("[ERROR]") { result?.resume(throwing: TransferError.unavailable) }
        else { result?.resume() }
    }
}
