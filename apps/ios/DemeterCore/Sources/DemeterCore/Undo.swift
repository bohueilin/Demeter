import Foundation

/// An import Undo would still change.
public struct RecentImport: Equatable, Identifiable, Sendable {
    public let id: String
    public let nickname: String
    public let summary: String
    /// When its numbers were true, which can be days before they were saved.
    public let readAt: Date
    /// The limits still showing its numbers.
    public let windows: [UsageWindow]

    /// "Checked 2 days ago: Weekly limit 76% left (has reset since)"
    public func describe(now: Date, zone: TimeZone = .current) -> String {
        Words.imported(summary, readAt: readAt, now: now, zone: zone)
            + (windows.contains { $0.resetHasPassed(now: now, zone: zone) } ? " (has reset since)" : "")
    }
}

extension DemeterData {

    /// The imports saved since `start` that Undo would still change, newest first.
    public func recentImports(since start: Date, zone: TimeZone = .current) -> [RecentImport] {
        let latest = latestReadings
        return imports.reversed().filter { !$0.undone && $0.createdAt >= start }.compactMap { record in
            let written = readings.filter { record.rowIds.contains($0.rowId) }
            let showing = latest.filter { current in
                written.contains { $0.window.id == current.window.id && ImportEvidence.sameReading($0, current) }
            }
            guard !showing.isEmpty, let readAt = written.map(\.window.observedAt).min(),
                  let nickname = account(record.accountId)?.nickname else { return nil }
            return RecentImport(
                id: record.id, nickname: nickname, summary: record.summary, readAt: readAt, windows: showing.map { $0.window(in: zone) }
            )
        }
    }

    /// Takes back what a batch of pictures saved, and any tool added for them. Newest first, since
    /// undoing an older picture does nothing while a newer one stands.
    public mutating func undo(_ saved: [PicturesOutcome.Saved], now: Date = Date()) {
        for one in saved.reversed() {
            if one.isNew { deleteAccount(one.accountId, now: now) } else { undoImport(one.importId, now: now) }
        }
    }

    /// Puts back the numbers from before an import, or removes a limit it created. A limit with a
    /// newer number since is left alone. False, changing nothing, when there is nothing to take back.
    @discardableResult
    public mutating func undoImport(_ id: String, now: Date = Date()) -> Bool {
        guard let i = imports.firstIndex(where: { $0.id == id && !$0.undone }) else { return false }
        let record = imports[i]
        let undone = Set(imports.filter(\.undone).flatMap(\.rowIds))
        var takenBack = Set(record.rowIds)
        var restored = 0
        var kept = 0
        for rowId in record.rowIds {
            guard let imported = readings.first(where: { $0.rowId == rowId }) else { continue }
            let rows = readings.filter { $0.window.id == imported.window.id }
            takenBack.formUnion(ImportEvidence.copies(of: rowId, in: rows))
            if let restore = ImportEvidence.undoRow(rows, importedRowId: rowId, undoneRowIds: undone) {
                _ = append(restore)
                // Gone by Undo, not because the person doesn't want it: the Mac may bring it again.
                if restore.deleted { mac?.links.removeAll { $0.limitId == restore.window.id } }
                restored += 1
            } else {
                kept += 1
            }
        }
        if restored == 0 { return false }
        // The copies too, so this reading no longer counts towards how a limit's reset repeats.
        imports[i].rowIds = takenBack.sorted()
        imports[i].undone = true
        let message = kept == 0
            ? "Update undone: \(record.summary)."
            : "Update partly undone: \(record.summary). \(kept) limit\(kept == 1 ? "" : "s") kept the newer number saved since."
        log(message, accountId: record.accountId, now: now)
        return true
    }
}

/// How an import's readings compare, and how Undo takes them back.
enum ImportEvidence {

    /// The limit already holds this very reading, so saving it again would only add a duplicate.
    static func isRepeat(_ existing: UsageWindow, observedAt: Date, capacity: CapacityState, resetAt: Date?) -> Bool {
        existing.observedAt.epochSecond == observedAt.epochSecond && existing.capacity == capacity
            && existing.resetAt?.epochSecond == resetAt?.epochSecond
    }

    /// The reading to add so the limit no longer shows the imported one, or nil to leave it alone
    /// because something newer was saved since. It is the latest earlier reading that no Undo has
    /// taken back, or a deleted one when the import created the limit.
    /// - Parameter rows: every reading of the limit, oldest first.
    /// - Parameter undoneRowIds: readings of imports already undone.
    static func undoRow(_ rows: [Reading], importedRowId: Int, undoneRowIds: Set<Int>) -> Reading? {
        guard let imported = rows.first(where: { $0.rowId == importedRowId }), let latest = rows.last,
              sameReading(latest, imported) else { return nil }
        // Readings already taken back stay gone, including copies an Undo made of them.
        let takenBack = rows.filter { undoneRowIds.contains($0.rowId) || $0.rowId == importedRowId }
        let before = rows.last { row in row.rowId < importedRowId && !takenBack.contains { sameReading($0, row) } }
        if let before, !before.deleted { return before }
        var removed = imported
        removed.deleted = true
        return removed
    }

    /// Later copies of the imported reading: one an Undo put back, or the same picture saved twice.
    static func copies(of importedRowId: Int, in rows: [Reading]) -> [Int] {
        guard let imported = rows.first(where: { $0.rowId == importedRowId }) else { return [] }
        return rows.filter { $0.rowId > importedRowId && sameReading($0, imported) }.map(\.rowId)
    }

    /// The same numbers from the same kind of source, true at the same moment.
    static func sameReading(_ a: Reading, _ b: Reading) -> Bool {
        !a.deleted && !b.deleted && a.window.observedAt == b.window.observedAt && a.window.capacity == b.window.capacity
            && a.window.resetAt == b.window.resetAt && a.window.source == b.window.source
    }
}
