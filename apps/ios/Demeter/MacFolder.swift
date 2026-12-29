import BackgroundTasks
import DemeterCore
import Foundation

/// The folder in iCloud Drive that the Mac writes to. The person chooses it once; iCloud does the rest.
enum MacFolder {
    static let refreshTask = "com.demeter.app.mac"
    private static let bookmark = "macFolder"

    enum Problem: Error {
        case cannotOpen, noFile, tooSlow

        var message: String {
            switch self {
            case .cannotOpen: "Demeter can't open the folder. Choose it again."
            case .noFile: "There is no file from your Mac in this folder. Choose the one named Demeter in iCloud Drive. If your Mac was only just set up, wait a few minutes."
            case .tooSlow: "The file from your Mac didn't arrive. Check your internet connection, then try again."
            }
        }
    }

    static var isChosen: Bool { UserDefaults.standard.data(forKey: bookmark) != nil }

    static func choose(_ folder: URL) throws {
        let isScoped = folder.startAccessingSecurityScopedResource()
        defer { if isScoped { folder.stopAccessingSecurityScopedResource() } }
        UserDefaults.standard.set(try folder.bookmarkData(), forKey: bookmark)
    }

    static func forget() { UserDefaults.standard.removeObject(forKey: bookmark) }

    /// The Mac's file, in its newest version if iCloud has it within a few seconds.
    static func read() async throws(Problem) -> Data {
        var isStale = false
        guard let saved = UserDefaults.standard.data(forKey: bookmark),
              let folder = try? URL(resolvingBookmarkData: saved, bookmarkDataIsStale: &isStale) else { throw .cannotOpen }
        let isScoped = folder.startAccessingSecurityScopedResource()
        defer { if isScoped { folder.stopAccessingSecurityScopedResource() } }
        if isStale { try? choose(folder) }

        let file = folder.appending(path: MacFile.name)
        // Asked for even when a copy is here, as that may be an old one.
        try? FileManager.default.startDownloadingUbiquitousItem(at: file)
        for _ in 0..<16 where isWaiting(file) { try? await Task.sleep(for: .milliseconds(250)) }
        do {
            return try await coordinatedRead(file)
        } catch CocoaError.fileReadNoSuchFile {
            throw .noFile
        } catch CocoaError.fileReadNoPermission {
            throw .cannotOpen
        } catch {
            throw .tooSlow
        }
    }

    /// Whether iCloud knows of a version that isn't here yet.
    private static func isWaiting(_ file: URL) -> Bool {
        var file = file
        file.removeAllCachedResourceValues()
        let status = try? file.resourceValues(forKeys: [.ubiquitousItemDownloadingStatusKey]).ubiquitousItemDownloadingStatus
        return status.map { $0 != .current } ?? false
    }

    /// Never on the main thread, since it waits for iCloud. Without a connection that could be for ever,
    /// so it is given up after a few seconds.
    private static func coordinatedRead(_ file: URL) async throws -> Data {
        try await withCheckedThrowingContinuation { done in
            DispatchQueue.global(qos: .userInitiated).async {
                let coordinator = NSFileCoordinator()
                let giveUp = DispatchWorkItem { coordinator.cancel() }
                DispatchQueue.global().asyncAfter(deadline: .now() + 6, execute: giveUp)
                var failure: NSError?
                var result: Result<Data, any Error>?
                coordinator.coordinate(readingItemAt: file, error: &failure) { url in result = Result { try Data(contentsOf: url) } }
                giveUp.cancel()
                done.resume(with: result ?? .failure(failure ?? CocoaError(.fileReadUnknown)))
            }
        }
    }

    /// Asks iOS to wake Demeter for the next read. When it does is up to iOS, and never if the person
    /// turned Background App Refresh off.
    static func askForNextRead() {
        let request = BGAppRefreshTaskRequest(identifier: refreshTask)
        request.earliestBeginDate = .now + 6 * 3_600
        try? BGTaskScheduler.shared.submit(request)
    }
}
