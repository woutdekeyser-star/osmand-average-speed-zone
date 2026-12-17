import SwiftUI
import UniformTypeIdentifiers
import ZoneEngine

/// Manage zones: add or change a zone, get the newest built-in zones from GitHub, and back up and
/// restore the zone list as CSV (the same file format as the Android app).
struct ManageZonesView: View {
    @EnvironmentObject var store: ZoneStore
    @State private var askBuiltin = false
    @State private var downloading = false
    @State private var message: String?
    @State private var importing = false
    @State private var exporting = false

    var body: some View {
        List {
            entry("Add or change a zone", "Add, change or delete a zone, save the change or report it to the moderator so it can go into the built-in list for everyone.") {
                NavigationLink("Add or change a zone", value: Route.chooser)
            }
            entry("Built-in", "Get the newest list of known trajectcontroles in Flanders from GitHub.") {
                Button(downloading ? "Downloading the built-in zones…" : "Built-in") { askBuiltin = true }.disabled(downloading)
            }
            entry("Create backup", "Save all your zones as a CSV file, in Files or anywhere the share sheet offers.") {
                Button("Create backup") { exporting = true }
            }
            entry("Restore backup", "Add zones from a CSV file, also one made by the Android app.") {
                Button("Restore backup") { importing = true }
            }
        }
        .navigationTitle("Manage zones")
        .confirmationDialog("Built-in zones", isPresented: $askBuiltin, titleVisibility: .visible) {
            Button("Update") { download(restore: false) }
            Button("Update and restore") { download(restore: true) }
        } message: {
            Text("Downloads the newest list of known trajectcontroles in Flanders (from OpenStreetMap and the Agentschap Wegen en Verkeer list) from GitHub.\n\nUpdate keeps the built-in zones you edited or deleted as they are. Update and restore also brings those back as the list has them. Your own zones always stay.")
        }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.commaSeparatedText, .plainText, .text]) { result in
            if case .success(let url) = result { ZoneImport.importFile(url) { message = $0 } }
        }
        .fileExporter(isPresented: $exporting, document: CsvDocument(text: ZoneCsv.write(store.zones)),
                      contentType: .commaSeparatedText, defaultFilename: "trajectcontrole-backup.csv") { result in
            switch result {
            case .success: message = "Backup created: \(store.zones.count) zones."
            case .failure(let e): message = "Failed: \(e.localizedDescription)"
            }
        }
        .alert(message ?? "", isPresented: Binding(get: { message != nil }, set: { if !$0 { message = nil } })) {
            Button("OK", role: .cancel) {}
        }
    }

    private func entry<V: View>(_ title: String, _ explanation: String, @ViewBuilder _ button: () -> V) -> some View {
        Section {
            button()
            Text(explanation).font(.footnote).foregroundStyle(.secondary)
        }
    }

    private func download(restore: Bool) {
        downloading = true
        Task {
            do {
                var request = URLRequest(url: ZoneStore.builtinURL, timeoutInterval: 30)
                request.cachePolicy = .reloadIgnoringLocalCacheData
                let (data, response) = try await URLSession.shared.data(for: request)
                let code = (response as? HTTPURLResponse)?.statusCode ?? 0
                guard code == 200, let csv = String(data: data, encoding: .utf8) else { throw ZoneError("GitHub answered \(code)") }
                let n = try store.updateBuiltin(csv: csv, restore: restore)
                message = "Updated: the newest built-in list has \(n) zones."
            } catch {
                message = "Download failed: \(error.localizedDescription). Check your internet connection and try again."
            }
            downloading = false
        }
    }
}

struct CsvDocument: FileDocument {
    static var readableContentTypes: [UTType] { [.commaSeparatedText] }
    var text: String

    init(text: String) { self.text = text }

    init(configuration: ReadConfiguration) throws {
        text = String(data: configuration.file.regularFileContents ?? Data(), encoding: .utf8) ?? ""
    }

    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: Data(text.utf8))
    }
}

/// Restoring a backup, as in the Android app: a backup never overwrites a zone in the list.
@MainActor
enum ZoneImport {
    static func importFile(_ url: URL, done: (String) -> Void) {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        guard let data = try? Data(contentsOf: url),
              let text = String(data: data, encoding: .utf8) ?? String(data: data, encoding: .isoLatin1) else {
            done("Failed: the file could not be read.")
            return
        }
        let result = ZoneCsv.parse(text)
        let store = ZoneStore.shared
        let current = store.zones
        var byId: [String: Zone] = [:]
        for z in current { byId[z.id] = z }
        // Zones already there (same id) are skipped, so restoring the same backup twice adds
        // nothing. Own zones keep their id unless another zone has it with other details.
        let imported: [Zone] = result.zones.compactMap { z in
            guard let there = byId[z.id] else { return z }
            if BuiltinZones.isBuiltin(z.id) || there == z { return nil }
            return z.with(id: store.newId() + "-" + z.id)
        }
        store.save(current + imported)
        var msg = "Restored \(imported.count) zones from the backup"
        msg += imported.count < result.zones.count ? "; \(result.zones.count - imported.count) were already in your list." : "."
        if !result.errors.isEmpty { msg += "\nSkipped:\n" + result.errors.prefix(5).joined(separator: "\n") }
        done(msg)
    }
}
