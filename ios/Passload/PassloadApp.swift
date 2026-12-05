import SwiftUI
import UIKit
import UniformTypeIdentifiers
import VisionKit

private let privacyURL = URL(string: "https://github.com/mertioz/passload/blob/main/PRIVACY.md")!

private enum Copy {
    static let languages = ["fr": "fr-FR", "en": "en-US", "es": "es-ES", "de": "de-DE", "ja": "ja-JP", "zh": "zh-CN"]
    static func read(_ locale: String) -> [String: String] {
        guard let url = Bundle.main.url(forResource: locale, withExtension: "json", subdirectory: "Languages"),
              let data = try? Data(contentsOf: url) else { return [:] }
        return (try? JSONDecoder().decode([String: String].self, from: data)) ?? [:]
    }
    static let english = read("en-US")
    static let selected = read(languages[Locale.current.language.languageCode?.identifier ?? "en"] ?? "en-US")
}

func L(_ key: String) -> String { Copy.selected[key] ?? Copy.english[key] ?? key }

@main @MainActor struct PassloadApp: App {
    @AppStorage("night") private var night = false
    @State private var settings = false
    @StateObject private var shares = PublicShares()

    var body: some Scene {
        WindowGroup {
            ZStack(alignment: .topLeading) {
                WebRTCEngine(model: shares)
                    .frame(width: 1, height: 1)
                    .allowsHitTesting(false)
                    .accessibilityHidden(true)
                TabView {
                    page(L("Send")) { SendPage(shares: shares) }
                        .tabItem { Label(L("Send"), systemImage: "arrow.up.doc") }
                    page(L("MyComputer")) { ComputerPage() }
                        .tabItem { Label(L("ComputerTab"), systemImage: "desktopcomputer") }
                    page(L("Receive")) { ReceivePage() }
                        .tabItem { Label(L("Receive"), systemImage: "arrow.down.doc") }
                }
            }
            .preferredColorScheme(night ? .dark : .light)
            .tint(night ? Color(red: 0.73, green: 0.88, blue: 0.78) : Color(red: 0.14, green: 0.34, blue: 0.25))
            .sheet(isPresented: $settings) {
                NavigationStack {
                    Form {
                        Picker(L("Theme"), selection: $night) {
                            Text(L("DayTheme")).tag(false)
                            Text(L("NightTheme")).tag(true)
                        }
                        Link(L("PrivacyPolicy"), destination: privacyURL)
                        if let url = Bundle.main.url(forResource: "LICENSE", withExtension: nil),
                           let license = try? String(contentsOf: url, encoding: .utf8) {
                            let archiveLicense = Bundle.main.url(forResource: "LICENSE-ZIPFoundation", withExtension: "txt")
                                .flatMap { try? String(contentsOf: $0, encoding: .utf8) }
                            NavigationLink(L("SoftwareLicenses")) {
                                ScrollView { Text([license, archiveLicense].compactMap { $0 }.joined(separator: "\n\n"))
                                    .font(.footnote.monospaced()).padding() }
                                    .navigationTitle(L("SoftwareLicenses"))
                            }
                        }
                    }
                    .navigationTitle(L("Settings"))
                    .toolbar { ToolbarItem(placement: .cancellationAction) { Button(L("Close")) { settings = false } } }
                }
                .preferredColorScheme(night ? .dark : .light)
            }
        }
    }

    private func page<Content: View>(_ title: String, @ViewBuilder content: () -> Content) -> some View {
        NavigationStack {
            content()
                .navigationTitle(title)
                .toolbar {
                    ToolbarItem(placement: .primaryAction) {
                        Button { settings = true } label: { Image(systemName: "slider.horizontal.3") }
                            .accessibilityLabel(L("Settings"))
                    }
                }
        }
    }
}

private struct SendPage: View {
    @ObservedObject var shares: PublicShares
    @State private var files: [URL] = []
    @State private var importing = false
    @State private var name = ""
    @State private var description = ""
    @State private var duration = 3600
    @State private var error: String?

    var body: some View {
        Form {
            Section(L("ShareFiles")) {
                Button(L("AddFiles")) { importing = true }
                ForEach(files, id: \.self) { Text($0.lastPathComponent).lineLimit(1) }
                    .onDelete { files.remove(atOffsets: $0) }
                TextField(L("LinkName"), text: $name)
                TextField(L("Description"), text: $description, axis: .vertical).lineLimit(1...4)
                Picker(L("Expiration"), selection: $duration) {
                    Text(L("FifteenMinutes")).tag(900)
                    Text(L("OneHour")).tag(3600)
                    Text(L("OneDay")).tag(86_400)
                }
                Button(L(shares.preparing ? "CreatingLink" : "CreateLink")) {
                    Task {
                        do {
                            try await shares.create(files: files, name: name, description: description, duration: duration)
                            files = []; name = ""; description = ""
                        } catch { self.error = error.localizedDescription }
                    }
                }
                .disabled(files.isEmpty || shares.preparing || !shares.ready)
                if let failure = shares.loadError { Text(failure).font(.footnote).foregroundStyle(.secondary) }
            }
            if !shares.active.isEmpty {
                Section(L("ActiveLinks")) {
                    Text(L("IosKeepOpen")).font(.footnote).foregroundStyle(.secondary)
                    ForEach(shares.active) { link in
                        VStack(alignment: .leading, spacing: 10) {
                            Text(link.name).font(.headline)
                            Text(link.expiry, style: .relative).font(.footnote).foregroundStyle(.secondary)
                            ViewThatFits(in: .horizontal) {
                                HStack { linkActions(link) }
                                VStack(alignment: .leading) { linkActions(link) }
                            }
                            .buttonStyle(.borderless)
                        }
                        .padding(.vertical, 4)
                    }
                }
            }
        }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.item], allowsMultipleSelection: true) { result in
            switch result {
            case .success(let urls): files = adding(urls, to: files, limit: 64)
            case .failure(let failure): error = failure.localizedDescription
            }
        }
        .alert(L("Unavailable"), isPresented: Binding(get: { error != nil }, set: { if !$0 { error = nil } })) {
            Button(L("Close"), role: .cancel) { }
        } message: { Text(error ?? "") }
    }

    @ViewBuilder private func linkActions(_ link: PublicShareLink) -> some View {
        ShareLink(item: link.url) { Label(L("ShareLink"), systemImage: "square.and.arrow.up") }
        Button(L("CopyLink")) { UIPasteboard.general.url = link.url }
        Button(L("StopSharing"), role: .destructive) { shares.stop(link.id) }
    }
}

private struct ComputerPage: View {
    @State private var computers = ComputerKeys.read()
    @State private var selection: String?
    @State private var code = ""
    @State private var localAddress = ""
    @State private var text = ""
    @State private var files: [URL] = []
    @State private var importing = false
    @State private var scanning = false
    @State private var rename = false
    @State private var renameValue = ""
    @State private var forget = false
    @State private var busy = false
    @State private var status: String?

    private var selected: PairedComputer? { computers.first(where: { $0.id == selection }) ?? computers.first }

    var body: some View {
        Form {
            if let computer = selected {
                Section(L("SendToComputer")) {
                    Picker(L("MyComputer"), selection: Binding(get: { computer.id }, set: { selection = $0 })) {
                        ForEach(computers) { Text($0.name).tag($0.id) }
                    }
                    TextField(L("DeviceMessageHint"), text: $text, axis: .vertical).lineLimit(2...5)
                    Button(L("AddFiles")) { importing = true }
                    ForEach(files, id: \.self) { Text($0.lastPathComponent).lineLimit(1) }
                        .onDelete { files.remove(atOffsets: $0) }
                    Button(L(busy ? "DeviceSending" : "SendToComputer")) { send(computer) }
                        .disabled(busy || files.isEmpty && text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    Button(L("RenameDevice")) { renameValue = computer.name; rename = true }
                    Button(L("ForgetDevice"), role: .destructive) { forget = true }
                }
                .disabled(busy)
            }
            if computers.count < 8 {
                Section(L("PairDevice")) {
                    Text(L("PhonePairHint")).foregroundStyle(.secondary)
                    TextField(L("PairCode"), text: $code)
                        .textInputAutocapitalization(.characters).autocorrectionDisabled()
                    TextField(L("IosLocalAddress"), text: $localAddress)
                        .keyboardType(.numbersAndPunctuation).autocorrectionDisabled()
                    if DataScannerViewController.isSupported && DataScannerViewController.isAvailable {
                        Button(L("ScanPairQr")) { scanning = true }
                    }
                    Button(L(busy ? "Pairing" : "PairDevice")) { pair() }
                        .disabled(busy || code.isEmpty)
                }
                .disabled(busy)
            }
            if let status { Text(status).foregroundStyle(.secondary).accessibilityAddTraits(.updatesFrequently) }
        }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.item], allowsMultipleSelection: true) { result in
            switch result {
            case .success(let urls): files = adding(urls, to: files, limit: 64)
            case .failure(let error): status = error.localizedDescription
            }
        }
        .sheet(isPresented: $scanning) {
            NavigationStack {
                QRReader { value in code = value; scanning = false }
                    .navigationTitle(L("ScanPairQr"))
                    .toolbar { ToolbarItem(placement: .cancellationAction) { Button(L("Cancel")) { scanning = false } } }
            }
        }
        .alert(L("RenameDevice"), isPresented: $rename) {
            TextField(L("DeviceName"), text: $renameValue)
            Button(L("Save")) { applyName() }
            Button(L("Cancel"), role: .cancel) { }
        }
        .confirmationDialog(L("ForgetDevice"), isPresented: $forget, titleVisibility: .visible) {
            Button(L("ForgetDevice"), role: .destructive) {
                guard let id = selected?.id else { return }
                save(computers.filter { $0.id != id })
            }
        }
    }

    private func pair() {
        let address = localAddress.trimmingCharacters(in: .whitespacesAndNewlines)
        if !address.isEmpty && !DirectSocket.canConnect(address) { status = L("IosLocalAddressInvalid"); return }
        busy = true
        status = L("Pairing")
        Task {
            defer { busy = false }
            do {
                let device = try await DeviceTransport().pair(code: code, localAddress: address.isEmpty ? nil : address)
                if save([device] + computers.filter { $0.secret != device.secret }) {
                    selection = device.id
                    code = ""
                    localAddress = ""
                    status = L("DevicePaired")
                }
            } catch { status = error.localizedDescription }
        }
    }

    private func send(_ computer: PairedComputer) {
        busy = true
        status = L("DeviceSending")
        Task {
            defer { busy = false }
            do {
                try await DeviceTransport().send(to: computer, text: text, files: files)
                text = ""
                files = []
                status = L("DeviceSent")
            } catch { status = error.localizedDescription }
        }
    }

    private func applyName() {
        let name = String(renameValue.trimmingCharacters(in: .whitespacesAndNewlines).prefix(80))
        guard !name.isEmpty, let id = selected?.id else { return }
        save(computers.map { computer in
            var computer = computer
            if computer.id == id { computer.name = name }
            return computer
        })
    }

    @discardableResult private func save(_ values: [PairedComputer]) -> Bool {
        do { try ComputerKeys.save(values); computers = values; return true }
        catch { status = error.localizedDescription; return false }
    }
}

private struct ReceivePage: View {
    @Environment(\.openURL) private var openURL
    @State private var input = ""

    private var link: URL? {
        let string = input.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let parts = URLComponents(string: string), parts.scheme == "https", parts.host != nil,
              parts.user == nil, parts.password == nil, let address = parts.url else { return nil }
        return address
    }

    var body: some View {
        Form {
            Section(L("SenderLink")) {
                TextField(L("SenderLink"), text: $input, axis: .vertical)
                    .keyboardType(.URL).textInputAutocapitalization(.never).autocorrectionDisabled()
                Button(L("OpenLink")) { if let link { openURL(link) } }.disabled(link == nil)
            }
        }
    }
}

private func adding(_ urls: [URL], to existing: [URL], limit: Int) -> [URL] {
    var result = existing
    for url in urls where !result.contains(url) && result.count < limit { result.append(url) }
    return result
}

private struct QRReader: UIViewControllerRepresentable {
    let read: (String) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(read) }

    func makeUIViewController(context: Context) -> DataScannerViewController {
        let scanner = DataScannerViewController(recognizedDataTypes: [.barcode(symbologies: [.qr])],
                                                qualityLevel: .balanced, recognizesMultipleItems: false)
        scanner.delegate = context.coordinator
        return scanner
    }

    func updateUIViewController(_ controller: DataScannerViewController, context: Context) {
        if !controller.isScanning { try? controller.startScanning() }
    }

    static func dismantleUIViewController(_ controller: DataScannerViewController, coordinator: Coordinator) {
        controller.stopScanning()
    }

    final class Coordinator: NSObject, DataScannerViewControllerDelegate {
        let read: (String) -> Void
        init(_ read: @escaping (String) -> Void) { self.read = read }

        func dataScanner(_ dataScanner: DataScannerViewController, didAdd addedItems: [RecognizedItem], allItems: [RecognizedItem]) {
            for case .barcode(let code) in addedItems {
                guard let value = code.payloadStringValue, (try? DeviceTransport.pairingCode(value)) != nil else { continue }
                dataScanner.stopScanning()
                read(value)
                return
            }
        }
    }
}
