import SwiftUI
import UIKit
import UniformTypeIdentifiers
import VisionKit

private let privacyURL = URL(string: "https://github.com/mertioz/passload/blob/main/PRIVACY.md")!

private enum Copy {
    static let languages = ["en-US": "English", "fr-FR": "Français", "de-DE": "Deutsch",
                            "es-ES": "Español", "ja-JP": "日本語", "zh-CN": "简体中文"]
    static let catalogs = Dictionary(uniqueKeysWithValues: languages.keys.map { ($0, read($0)) })

    static func match(_ identifier: String) -> String? {
        guard let code = Locale(identifier: identifier).language.languageCode?.identifier else { return nil }
        return languages.keys.first { $0.hasPrefix(code + "-") }
    }

    static func resolve(_ selection: String?) -> String {
        selection.flatMap(match) ?? Locale.preferredLanguages.lazy.compactMap(match).first ?? "en-US"
    }

    private static func read(_ locale: String) -> [String: String] {
        guard let url = Bundle.main.url(forResource: locale, withExtension: "json", subdirectory: "Languages"),
              let data = try? Data(contentsOf: url) else { return [:] }
        return (try? JSONDecoder().decode([String: String].self, from: data)) ?? [:]
    }
}

func L(_ key: String, locale: Locale? = nil) -> String {
    let tag = Copy.resolve(locale?.identifier ?? UserDefaults.standard.string(forKey: "language"))
    return Copy.catalogs[tag]?[key] ?? Copy.catalogs["en-US"]?[key] ?? key
}

@main @MainActor struct PassloadApp: App {
    @AppStorage("language") private var language = ""
    @AppStorage("night") private var night = false
    @State private var settings = false
    @StateObject private var shares = PublicShares()

    private var locale: Locale { Locale(identifier: Copy.resolve(language)) }
    private var accent: Color {
        night ? Color(red: 160.0 / 255, green: 180.0 / 255, blue: 211.0 / 255)
              : Color(red: 82.0 / 255, green: 107.0 / 255, blue: 155.0 / 255)
    }

    var body: some Scene {
        WindowGroup {
            ZStack(alignment: .topLeading) {
                WebRTCEngine(model: shares)
                    .frame(width: 1, height: 1)
                    .allowsHitTesting(false)
                    .accessibilityHidden(true)
                TabView {
                    page(L("Send", locale: locale)) { SendPage(shares: shares) }
                        .tabItem { Label(L("Send", locale: locale), systemImage: "arrow.up.doc") }
                    page(L("MyComputer", locale: locale)) { ComputerPage() }
                        .tabItem { Label(L("ComputerTab", locale: locale), systemImage: "desktopcomputer") }
                    page(L("Receive", locale: locale)) { ReceivePage() }
                        .tabItem { Label(L("Receive", locale: locale), systemImage: "arrow.down.doc") }
                }
            }
            .preferredColorScheme(night ? .dark : .light)
            .tint(accent)
            .sheet(isPresented: $settings) {
                NavigationStack {
                    Form {
                        Picker(L("Language", locale: locale), selection: $language) {
                            Text(L("SystemLanguage", locale: locale)).tag("")
                            ForEach(Copy.languages.keys.sorted(), id: \.self) { tag in
                                Text(Copy.languages[tag, default: tag]).tag(tag)
                            }
                        }
                        .pickerStyle(.menu)
                        .accessibilityIdentifier("language-picker")
                        Picker(L("Theme", locale: locale), selection: $night) {
                            Text(L("DayTheme", locale: locale)).tag(false)
                            Text(L("NightTheme", locale: locale)).tag(true)
                        }
                        .pickerStyle(.menu)
                        .accessibilityIdentifier("theme-picker")
                        Link(L("PrivacyPolicy", locale: locale), destination: privacyURL)
                        if let url = Bundle.main.url(forResource: "LICENSE", withExtension: nil),
                           let license = try? String(contentsOf: url, encoding: .utf8) {
                            let archiveLicense = Bundle.main.url(forResource: "LICENSE-ZIPFoundation", withExtension: "txt")
                                .flatMap { try? String(contentsOf: $0, encoding: .utf8) }
                            NavigationLink(L("SoftwareLicenses", locale: locale)) {
                                ScrollView { Text([license, archiveLicense].compactMap { $0 }.joined(separator: "\n\n"))
                                    .font(.footnote.monospaced()).padding() }
                                    .navigationTitle(L("SoftwareLicenses", locale: locale))
                            }
                        }
                    }
                    .navigationTitle(L("Settings", locale: locale))
                    .toolbar {
                        ToolbarItem(placement: .cancellationAction) {
                            Button(L("Close", locale: locale)) { settings = false }
                                .accessibilityIdentifier("close-settings")
                        }
                    }
                }
                .preferredColorScheme(night ? .dark : .light)
                .tint(accent)
            }
            .environment(\.locale, locale)
        }
    }

    private func page<Content: View>(_ title: String, @ViewBuilder content: () -> Content) -> some View {
        NavigationStack {
            content()
                .navigationTitle(title)
                .toolbar {
                    ToolbarItem(placement: .primaryAction) {
                        Button { settings = true } label: { Image(systemName: "slider.horizontal.3") }
                            .accessibilityLabel(L("Settings", locale: locale))
                            .accessibilityIdentifier("open-settings")
                    }
                }
        }
    }
}

private struct SendPage: View {
    @Environment(\.locale) private var locale
    @ObservedObject var shares: PublicShares
    @State private var files: [URL] = []
    @State private var importing = false
    @State private var name = ""
    @State private var description = ""
    @State private var duration = 3600
    @State private var error: String?

    var body: some View {
        Form {
            Section(L("ShareFiles", locale: locale)) {
                Button(L("AddFiles", locale: locale)) { importing = true }
                ForEach(files, id: \.self) { Text($0.lastPathComponent).lineLimit(1) }
                    .onDelete { files.remove(atOffsets: $0) }
                TextField(L("LinkName", locale: locale), text: $name)
                TextField(L("Description", locale: locale), text: $description, axis: .vertical).lineLimit(1...4)
                Picker(L("Expiration", locale: locale), selection: $duration) {
                    Text(L("FifteenMinutes", locale: locale)).tag(900)
                    Text(L("OneHour", locale: locale)).tag(3600)
                    Text(L("OneDay", locale: locale)).tag(86_400)
                }
                Button(L(shares.preparing ? "CreatingLink" : "CreateLink", locale: locale)) {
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
                Section(L("ActiveLinks", locale: locale)) {
                    Text(L("IosKeepOpen", locale: locale)).font(.footnote).foregroundStyle(.secondary)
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
        .alert(L("Unavailable", locale: locale), isPresented: Binding(get: { error != nil }, set: { if !$0 { error = nil } })) {
            Button(L("Close", locale: locale), role: .cancel) { }
        } message: { Text(error ?? "") }
    }

    @ViewBuilder private func linkActions(_ link: PublicShareLink) -> some View {
        ShareLink(item: link.url) { Label(L("ShareLink", locale: locale), systemImage: "square.and.arrow.up") }
        Button(L("CopyLink", locale: locale)) { UIPasteboard.general.url = link.url }
        Button(L("StopSharing", locale: locale), role: .destructive) { shares.stop(link.id) }
    }
}

private struct ComputerPage: View {
    @Environment(\.locale) private var locale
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
                Section(L("SendToComputer", locale: locale)) {
                    Picker(L("MyComputer", locale: locale), selection: Binding(get: { computer.id }, set: { selection = $0 })) {
                        ForEach(computers) { Text($0.name).tag($0.id) }
                    }
                    TextField(L("DeviceMessageHint", locale: locale), text: $text, axis: .vertical).lineLimit(2...5)
                    Button(L("AddFiles", locale: locale)) { importing = true }
                    ForEach(files, id: \.self) { Text($0.lastPathComponent).lineLimit(1) }
                        .onDelete { files.remove(atOffsets: $0) }
                    Button(L(busy ? "DeviceSending" : "SendToComputer", locale: locale)) { send(computer) }
                        .disabled(busy || files.isEmpty && text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    Button(L("RenameDevice", locale: locale)) { renameValue = computer.name; rename = true }
                    Button(L("ForgetDevice", locale: locale), role: .destructive) { forget = true }
                }
                .disabled(busy)
            }
            if computers.count < 8 {
                Section(L("PairDevice", locale: locale)) {
                    Text(L("PhonePairHint", locale: locale)).foregroundStyle(.secondary)
                    TextField(L("PairCode", locale: locale), text: $code)
                        .textInputAutocapitalization(.characters).autocorrectionDisabled()
                    TextField(L("IosLocalAddress", locale: locale), text: $localAddress)
                        .keyboardType(.numbersAndPunctuation).autocorrectionDisabled()
                    if DataScannerViewController.isSupported && DataScannerViewController.isAvailable {
                        Button(L("ScanPairQr", locale: locale)) { scanning = true }
                    }
                    Button(L(busy ? "Pairing" : "PairDevice", locale: locale)) { pair() }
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
                    .navigationTitle(L("ScanPairQr", locale: locale))
                    .toolbar { ToolbarItem(placement: .cancellationAction) { Button(L("Cancel", locale: locale)) { scanning = false } } }
            }
        }
        .alert(L("RenameDevice", locale: locale), isPresented: $rename) {
            TextField(L("DeviceName", locale: locale), text: $renameValue)
            Button(L("Save", locale: locale)) { applyName() }
            Button(L("Cancel", locale: locale), role: .cancel) { }
        }
        .confirmationDialog(L("ForgetDevice", locale: locale), isPresented: $forget, titleVisibility: .visible) {
            Button(L("ForgetDevice", locale: locale), role: .destructive) {
                guard let id = selected?.id else { return }
                save(computers.filter { $0.id != id })
            }
        }
    }

    private func pair() {
        let address = localAddress.trimmingCharacters(in: .whitespacesAndNewlines)
        if !address.isEmpty && !DirectSocket.canConnect(address) { status = L("IosLocalAddressInvalid", locale: locale); return }
        busy = true
        status = L("Pairing", locale: locale)
        Task {
            defer { busy = false }
            do {
                let device = try await DeviceTransport().pair(code: code, localAddress: address.isEmpty ? nil : address)
                if save([device] + computers.filter { $0.secret != device.secret }) {
                    selection = device.id
                    code = ""
                    localAddress = ""
                    status = L("DevicePaired", locale: locale)
                }
            } catch { status = error.localizedDescription }
        }
    }

    private func send(_ computer: PairedComputer) {
        busy = true
        status = L("DeviceSending", locale: locale)
        Task {
            defer { busy = false }
            do {
                try await DeviceTransport().send(to: computer, text: text, files: files)
                text = ""
                files = []
                status = L("DeviceSent", locale: locale)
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
    @Environment(\.locale) private var locale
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
            Section(L("SenderLink", locale: locale)) {
                TextField(L("SenderLink", locale: locale), text: $input, axis: .vertical)
                    .keyboardType(.URL).textInputAutocapitalization(.never).autocorrectionDisabled()
                Button(L("OpenLink", locale: locale)) { if let link { openURL(link) } }.disabled(link == nil)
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
