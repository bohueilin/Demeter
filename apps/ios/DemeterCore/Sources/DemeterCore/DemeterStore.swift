import Foundation

public enum DemeterStoreError: Error, Equatable {
    /// The file is there but can't be read. It is left as it is.
    case unreadable
    /// A newer Demeter wrote the file. It is left as it is; this app needs an update.
    case newerVersion
}

/// Demeter's one JSON file, shared by the app, its widget and its share extension.
///
/// They are separate processes, so every read and every change holds a lock on a second file beside
/// it (saving replaces the first). iOS ends an app that is suspended while it holds a lock: keep the
/// work inside `update` to changing the data, and read pictures before it.
public struct DemeterStore: Sendable {
    public let url: URL

    /// - Parameter url: the JSON file, in a folder that exists. No file yet means no data yet.
    public init(url: URL) {
        self.url = url
    }

    public func read() throws -> DemeterData {
        try locked(LOCK_SH) { try load() }
    }

    /// Reads the latest data, changes it and saves it in one step. Saves nothing when `change` throws
    /// or the file can't be read.
    @discardableResult
    public func update<Result>(_ change: (inout DemeterData) throws -> Result) throws -> Result {
        try locked(LOCK_EX) {
            let before = try load()
            var data = before
            let result = try change(&data)
            if data != before { try JSONEncoder().encode(data).write(to: url, options: .atomic) }
            return result
        }
    }

    private func load() throws -> DemeterData {
        let json: Data
        do {
            json = try Data(contentsOf: url)
        } catch CocoaError.fileReadNoSuchFile {
            return DemeterData()
        } catch {
            throw DemeterStoreError.unreadable
        }
        // The version first: a newer file may not fit today's types at all.
        struct Header: Decodable { let version: Int }
        guard let header = try? JSONDecoder().decode(Header.self, from: json) else { throw DemeterStoreError.unreadable }
        if header.version > DemeterData.currentVersion { throw DemeterStoreError.newerVersion }
        guard let data = try? JSONDecoder().decode(DemeterData.self, from: json) else { throw DemeterStoreError.unreadable }
        return data
    }

    private func locked<Result>(_ mode: Int32, _ work: () throws -> Result) throws -> Result {
        let file = open(url.path + ".lock", O_CREAT | O_RDWR | O_CLOEXEC, 0o600)
        guard file >= 0 else { throw POSIXError(POSIXError.Code(rawValue: errno) ?? .EIO) }
        defer { close(file) } // also lets go of the lock
        while flock(file, mode) != 0 {
            guard errno == EINTR else { throw POSIXError(POSIXError.Code(rawValue: errno) ?? .EIO) }
        }
        return try work()
    }
}
