import CryptoKit
import SwiftUI
import UIKit
import WebKit
import ZIPFoundation

struct PublicShareLink: Identifiable {
    let id: String
    let name: String
    let expiry: Date
    let url: URL
}

struct PreparedShare: Sendable {
    struct File: Sendable {
        let url: URL
        let name: String
        let size: Int64
    }

    let directory: URL
    let files: [File]
    let archive: File?

    static func prepare(_ urls: [URL]) throws -> PreparedShare {
        let manager = FileManager.default
        let directory = manager.temporaryDirectory.appendingPathComponent("passload-share-\(UUID().uuidString)", isDirectory: true)
        let stored = directory.appendingPathComponent("files", isDirectory: true)
        try manager.createDirectory(at: stored, withIntermediateDirectories: true)
        do {
            var files = [File]()
            var used = Set<String>()
            for url in urls {
                try Task.checkCancellation()
                let access = url.startAccessingSecurityScopedResource()
                defer { if access { url.stopAccessingSecurityScopedResource() } }
                let metadata = try url.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey, .fileSizeKey])
                guard metadata.isRegularFile == true, metadata.isSymbolicLink != true, let size = metadata.fileSize else {
                    throw TransferError.fileUnavailable
                }
                let sourceName = url.lastPathComponent.replacingOccurrences(of: "\\", with: "_")
                let base = String((sourceName as NSString).deletingPathExtension.prefix(40))
                let originalExtension = String((sourceName as NSString).pathExtension.prefix(12))
                let suffix = originalExtension.isEmpty ? "" : ".\(originalExtension)"
                var name = base + suffix
                var number = 1
                while !used.insert(name.lowercased()).inserted {
                    number += 1
                    name = "\(base) (\(number))\(suffix)"
                }
                let path = stored.appendingPathComponent(name)
                try manager.copyItem(at: url, to: path)
                files.append(File(url: path, name: name, size: Int64(size)))
            }
            var archive: File?
            if files.count > 1 {
                let output = directory.appendingPathComponent("Passload.zip")
                try manager.zipItem(at: stored, to: output, shouldKeepParent: false, compressionMethod: .none)
                guard let size = try output.resourceValues(forKeys: [.fileSizeKey]).fileSize else {
                    throw TransferError.fileUnavailable
                }
                archive = File(url: output, name: "Passload.zip", size: Int64(size))
            }
            return PreparedShare(directory: directory, files: files, archive: archive)
        } catch {
            try? manager.removeItem(at: directory)
            throw error
        }
    }
}

@MainActor final class PublicShares: NSObject, ObservableObject, WKScriptMessageHandler, WKNavigationDelegate {
    @Published private(set) var ready = false
    @Published private(set) var preparing = false
    @Published private(set) var active = [PublicShareLink]()
    @Published private(set) var loadError: String?
    private weak var browser: WKWebView?
    private var server: LoopbackFiles?
    private var origin: URL?
    private var pending: [String: CheckedContinuation<Void, Error>] = [:]
    private var roots: [String: URL] = [:]
    private var invitations: [String: URL] = [:]
    private var expiration: [String: Task<Void, Never>] = [:]

    private struct Manifest: Encodable {
        struct Item: Encodable { let id: Int; let name: String; let size: Int64 }
        let name: String
        let description: String?
        let expiresAt: String
        let files: [Item]
    }

    func attach(_ view: WKWebView) {
        browser = view
        do {
            let server = try LoopbackFiles()
            self.server = server
            server.start { [weak self] result in
                Task { @MainActor in
                    guard let self else { return }
                    switch result {
                    case .success(let url):
                        self.origin = url
                        self.browser?.load(URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData))
                    case .failure(let error): self.loadError = error.localizedDescription
                    }
                }
            }
        } catch { loadError = error.localizedDescription }
    }

    func create(files: [URL], name: String, description: String, duration: Int) async throws {
        guard ready, let server, !preparing, !files.isEmpty, files.count <= 64 else { throw TransferError.unavailable }
        preparing = true
        defer { preparing = false }
        let prepared = try await Task.detached(priority: .userInitiated) { try PreparedShare.prepare(files) }.value
        let token = SymmetricKey(size: .bits256).withUnsafeBytes { Data($0).url64 }
        roots[token] = prepared.directory
        let expiry = Date().addingTimeInterval(TimeInterval(duration))
        let fallback = prepared.files[0].name + (prepared.files.count > 1 ? " +\(prepared.files.count - 1)" : "")
        let enteredName = String(name.trimmingCharacters(in: .whitespacesAndNewlines).prefix(120))
        let enteredDescription = String(description.trimmingCharacters(in: .whitespacesAndNewlines).prefix(1200))
        let label = enteredName.isEmpty ? fallback : enteredName
        do {
            let manifest = Manifest(name: label, description: enteredDescription.isEmpty ? nil : enteredDescription,
                                    expiresAt: expiry.ISO8601Format(), files: prepared.files.enumerated().map { index, file in
                Manifest.Item(id: index, name: file.name, size: file.size)
            })
            server.add(token: token, expires: expiry, files: prepared.files, manifest: try JSONEncoder().encode(manifest), archive: prepared.archive)
            try await withCheckedThrowingContinuation { continuation in
                pending[token] = continuation
                command("passloadPrepare", [token, Int64(expiry.timeIntervalSince1970 * 1000)])
                Task { @MainActor [weak self] in
                    try? await Task.sleep(nanoseconds: 20_000_000_000)
                    self?.pending.removeValue(forKey: token)?.resume(throwing: TransferError.unavailable)
                }
            }
            guard let url = invitations.removeValue(forKey: token) else { throw TransferError.invalidReply }
            active.insert(PublicShareLink(id: token, name: label, expiry: expiry, url: url), at: 0)
            UIApplication.shared.isIdleTimerDisabled = true
            expiration[token] = Task { @MainActor [weak self] in
                do { try await Task.sleep(nanoseconds: UInt64(duration) * 1_000_000_000) }
                catch { return }
                self?.stop(token)
            }
        } catch {
            stop(token)
            throw error
        }
    }

    func stop(_ token: String) {
        expiration.removeValue(forKey: token)?.cancel()
        pending.removeValue(forKey: token)?.resume(throwing: CancellationError())
        invitations.removeValue(forKey: token)
        server?.remove(token: token)
        command("passloadStop", [token])
        if let root = roots.removeValue(forKey: token) { try? FileManager.default.removeItem(at: root) }
        active.removeAll { $0.id == token }
        UIApplication.shared.isIdleTimerDisabled = !active.isEmpty
    }

    private func command(_ function: String, _ arguments: [Any]) {
        guard let data = try? JSONSerialization.data(withJSONObject: arguments),
              let json = String(data: data, encoding: .utf8) else { return }
        browser?.evaluateJavaScript("window.\(function).apply(null, \(json))", completionHandler: nil)
    }

    func webView(_ webView: WKWebView, decidePolicyFor navigation: WKNavigationAction,
                 decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
        decisionHandler(navigation.request.url == origin ? .allow : .cancel)
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        loadError = error.localizedDescription
    }

    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) {
        ready = false
        for id in Array(roots.keys) { stop(id) }
        if let origin { webView.load(URLRequest(url: origin, cachePolicy: .reloadIgnoringLocalCacheData)) }
    }

    func userContentController(_ controller: WKUserContentController, didReceive message: WKScriptMessage) {
        guard message.frameInfo.isMainFrame, message.frameInfo.securityOrigin.host == "127.0.0.1",
              let origin, message.frameInfo.securityOrigin.port == origin.port,
              let body = message.body as? [String: Any], let operation = body["op"] as? String else { return }
        if operation == "boot" { ready = true; loadError = nil; return }
        guard let token = body["token"] as? String, roots[token] != nil else { return }
        switch operation {
        case "invite":
            guard let room = body["room"] as? String, room.count == 87, let key = body["key"] as? String, key.count == 43,
                  let until = body["until"] as? NSNumber else { return }
            invitations[token] = URL(string: "https://transfer.aymen.site/#p2.\(room).\(key).\(until.int64Value)")
        case "online": pending.removeValue(forKey: token)?.resume()
        case "failed": pending.removeValue(forKey: token)?.resume(throwing: TransferError.unavailable)
        default: break
        }
    }
}

struct WebRTCEngine: UIViewRepresentable {
    let model: PublicShares

    func makeUIView(context: Context) -> WKWebView {
        let configuration = WKWebViewConfiguration()
        configuration.websiteDataStore = .nonPersistent()
        configuration.userContentController.add(model, name: "passload")
        let view = WKWebView(frame: .zero, configuration: configuration)
        view.navigationDelegate = model
        model.attach(view)
        return view
    }

    func updateUIView(_ uiView: WKWebView, context: Context) { }

    static func dismantleUIView(_ uiView: WKWebView, coordinator: ()) {
        uiView.configuration.userContentController.removeScriptMessageHandler(forName: "passload")
    }
}

private extension Data {
    var url64: String { base64EncodedString().replacingOccurrences(of: "=", with: "")
        .replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_") }
}
