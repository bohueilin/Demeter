import Foundation
import Testing
@testable import DemeterCore

private let now = at("2026-07-13T18:00:00Z")

final class DemeterStoreTests {
    private let folder = FileManager.default.temporaryDirectory.appending(path: "demeter-\(UUID().uuidString)")
    private let store: DemeterStore

    init() throws {
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        store = DemeterStore(url: folder.appending(path: "demeter.json"))
    }

    deinit { try? FileManager.default.removeItem(at: folder) }

    @Test("no file yet is no data yet, and reading creates none")
    func empty() throws {
        #expect(try store.read() == DemeterData())
        #expect(!FileManager.default.fileExists(atPath: store.url.path))
    }

    @Test("everything saved is read back the same")
    func roundTrip() throws {
        let saved = try store.update { data in
            data.addSamples(now: now)
            _ = data.savePictures([Picture(lines: Screens.claude, capture: .init(at: now + 0.7))], now: now + 0.3, zone: .gmt)
            _ = data.savePictures([Picture(lines: Screens.chatgpt, capture: nil)], now: now + 0.3, zone: .gmt)
            return data
        }
        #expect(saved.pending.count == 1)
        #expect(try store.read() == saved)
    }

    @Test("writers at the same time never lose each other's change")
    func concurrentWriters() async throws {
        let url = store.url
        try await withThrowingTaskGroup(of: Void.self) { group in
            for i in 0..<40 {
                // Each with a store of its own, as separate processes have.
                group.addTask { try DemeterStore(url: url).update { $0.log("change \(i)", now: now) } }
            }
            try await group.waitForAll()
        }
        let data = try store.read()
        #expect(Set(data.history.map(\.message)) == Set((0..<40).map { "change \($0)" }))
        #expect(data.history.map(\.id) == Array(1...40))
    }

    @Test("a file that can't be read is reported and left as it is", arguments: ["", "{", "{}", #"{"version":1,"accounts":"?"}"#])
    func corrupt(_ content: String) throws {
        try expectKept(content, .unreadable)
    }

    @Test("a newer version's file is reported and left as it is")
    func newer() throws {
        try expectKept(#"{"version":2,"somethingNew":[]}"#, .newerVersion)
    }

    private func expectKept(_ content: String, _ error: DemeterStoreError) throws {
        try Data(content.utf8).write(to: store.url)
        #expect(throws: error) { try store.read() }
        #expect(throws: error) { try store.update { $0.deleteAll(now: now) } }
        #expect(try String(contentsOf: store.url, encoding: .utf8) == content)
    }

    @Test("a change that fails saves nothing")
    func failedChange() throws {
        struct Failure: Error {}
        try store.update { $0.log("kept", now: now) }
        #expect(throws: Failure.self) {
            try store.update { data in
                data.log("lost", now: now)
                throw Failure()
            }
        }
        #expect(try store.read().history.map(\.message) == ["kept"])
    }
}
