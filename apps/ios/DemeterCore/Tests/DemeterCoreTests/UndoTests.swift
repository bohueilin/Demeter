import Foundation
import Testing
@testable import DemeterCore

/// How Undo picks the reading to put back.
struct ImportEvidenceTests {
    private func row(_ rowId: Int, remaining: Int, observedAt: Double, source: SourceType = .screenshot, deleted: Bool = false) -> Reading {
        Reading(
            rowId: rowId,
            window: UsageWindow(
                id: "w", accountId: "a", label: "All models", kind: .weekly, capacity: .known(remainingPercent: remaining),
                resetAt: epoch(1_800_000_000), observedAt: epoch(observedAt), source: source, confirmation: .unreviewed
            ),
            deleted: deleted
        )
    }

    // Yesterday's manual entry, then two screenshot imports A (10:00) and B (14:00).
    private var yesterday: Reading { row(9, remaining: 90, observedAt: 1_000, source: .manual) }
    private var importA: Reading { row(10, remaining: 76, observedAt: 2_000) }
    private var importB: Reading { row(11, remaining: 40, observedAt: 3_000) }

    private func copy(_ reading: Reading, _ rowId: Int, deleted: Bool = false) -> Reading {
        var copy = reading
        copy.rowId = rowId
        copy.deleted = deleted
        return copy
    }

    @Test("undo restores the reading from before while the import is still current")
    func restores() throws {
        let restore = try #require(ImportEvidence.undoRow([yesterday, importA], importedRowId: 10, undoneRowIds: []))
        #expect(restore.window == yesterday.window)
        #expect(!restore.deleted)
    }

    @Test("undo never puts an older reading over newer evidence")
    func newerEvidence() {
        // B (or a manual entry) wrote after A: undoing A must leave the limit alone.
        #expect(ImportEvidence.undoRow([yesterday, importA, importB], importedRowId: 10, undoneRowIds: []) == nil)
        let typed = row(11, remaining: 55, observedAt: 2_500, source: .manual)
        #expect(ImportEvidence.undoRow([yesterday, importA, typed], importedRowId: 10, undoneRowIds: []) == nil)
    }

    @Test("undo never removes a limit that newer evidence has written to since")
    func neverRemovesUpdated() {
        // A created the limit; text pasted afterwards updated it.
        let pasted = row(11, remaining: 55, observedAt: 2_500, source: .paste)
        #expect(ImportEvidence.undoRow([importA, pasted], importedRowId: 10, undoneRowIds: []) == nil)
    }

    @Test("undoing A then B goes back past A rather than bringing A's numbers back")
    func undoAThenB() {
        #expect(ImportEvidence.undoRow([yesterday, importA, importB], importedRowId: 10, undoneRowIds: []) == nil)
        let restore = ImportEvidence.undoRow([yesterday, importA, importB], importedRowId: 11, undoneRowIds: [10])
        #expect(restore?.window == yesterday.window)
    }

    @Test("undoing B then A ends on the reading from before both")
    func undoBThenA() {
        // Undo B restores A's reading (what was current before B) as row 12…
        let afterUndoB = [yesterday, importA, importB, copy(importA, 12)]
        // …which is still A's reading, so undoing A now takes it back too.
        #expect(ImportEvidence.undoRow(afterUndoB, importedRowId: 10, undoneRowIds: [11])?.window == yesterday.window)
        #expect(ImportEvidence.copies(of: 10, in: afterUndoB) == [12])
    }

    @Test("a reading copied from an undone import is never restored")
    func undoneCopies() {
        // B then A undone (row 12 is B's undo bringing A back), then import C: undoing C skips both.
        let importC = row(13, remaining: 20, observedAt: 4_000)
        let rows = [yesterday, importA, importB, copy(importA, 12), importC]
        #expect(ImportEvidence.undoRow(rows, importedRowId: 13, undoneRowIds: [10, 11])?.window == yesterday.window)
    }

    @Test("undoing the import that created a limit removes it")
    func removesCreated() {
        let restore = ImportEvidence.undoRow([importA], importedRowId: 10, undoneRowIds: [])
        #expect(restore?.deleted == true)
        #expect(restore?.window.percentLeft == 76)
    }

    @Test("a limit removed before the import is removed again rather than brought back")
    func removedBefore() {
        let rows = [copy(yesterday, 8), copy(yesterday, 9, deleted: true), importA]
        #expect(ImportEvidence.undoRow(rows, importedRowId: 10, undoneRowIds: [])?.deleted == true)
    }

    @Test("the same screenshot imported twice is undone in one go")
    func importedTwice() {
        let rows = [yesterday, importA, copy(importA, 12)]
        #expect(ImportEvidence.undoRow(rows, importedRowId: 10, undoneRowIds: [])?.window == yesterday.window)
        #expect(ImportEvidence.copies(of: 10, in: rows) == [12])
    }

    @Test("the same reading at the same moment is a repeat, not new evidence")
    func repeats() {
        let stored = row(1, remaining: 76, observedAt: 2_000).window
        let (seen, reset) = (epoch(2_000), epoch(1_800_000_000))
        // Saved dates keep whole seconds; a screenshot's time has milliseconds.
        #expect(ImportEvidence.isRepeat(stored, observedAt: seen + 0.4, capacity: .known(remainingPercent: 76), resetAt: reset + 0.25))
        #expect(!ImportEvidence.isRepeat(stored, observedAt: seen, capacity: .known(remainingPercent: 75), resetAt: reset))
        #expect(!ImportEvidence.isRepeat(stored, observedAt: seen + 60, capacity: .known(remainingPercent: 76), resetAt: reset))
        #expect(!ImportEvidence.isRepeat(stored, observedAt: seen, capacity: .known(remainingPercent: 76), resetAt: nil))
    }
}

/// Which updates the list offers to undo, how it dates them, and what undoing does to the data.
struct ImportUndoTests {
    private let monday9 = at("2026-11-30T09:00:00Z")
    private let monday11 = at("2026-11-30T11:00:00Z")
    private var data = DemeterData()
    private let work: String

    init() {
        work = data.addAccount(.anthropic, name: "Work", now: at("2026-11-29T09:00:00Z"))!
    }

    private func row(_ label: String, _ left: Int) -> ParsedWindow {
        ParsedWindow(label: label, kind: .session, usedPercent: 100 - left, remainingPercent: left, reset: ParsedReset(at: monday11, timeShown: true))
    }

    @discardableResult
    private mutating func save(_ rows: [ParsedWindow], read: Date, savedAt: Date? = nil) -> String {
        data.applyImport(
            rows, to: work, observedAt: read, source: .screenshot, confirmation: .unreviewed, now: savedAt ?? read, zone: .gmt
        )!.id
    }

    private var offered: [String] { data.recentImports(since: epoch(0)).map(\.id) }
    private var left: [String: Int?] {
        Dictionary(uniqueKeysWithValues: data.windowStates(zone: .gmt).map { ($0.window.label, $0.window.percentLeft) })
    }

    @Test("an import whose reading is still on screen can be undone")
    mutating func stillOnScreen() {
        let a = save([row("Current session", 76)], read: monday9)
        #expect(offered == [a])
        #expect(data.recentImports(since: monday9 + 1).isEmpty)
    }

    @Test("an import newer evidence has replaced drops off, and is back once that is undone")
    mutating func replaced() {
        let a = save([row("Current session", 76)], read: monday9)
        let b = save([row("Current session", 40)], read: monday9 + hours(1))
        #expect(offered == [b])
        let tooEarly = data.undoImport(a, now: monday11)
        #expect(!tooEarly)
        let undidb = data.undoImport(b, now: monday11)
        #expect(undidb)
        #expect(left == ["Current session": 76])
        #expect(offered == [a])
        let undida = data.undoImport(a, now: monday11)
        #expect(undida)
        #expect(left.isEmpty)
        #expect(offered.isEmpty)
    }

    @Test("a 5-hour limit the page has renamed is still the same limit")
    mutating func renamedSession() {
        _ = save([row("Current session", 76)], read: monday9)
        _ = save([row("5-hour limit", 40)], read: monday9 + hours(1))
        #expect(left == ["5-hour limit": 40])
    }

    @Test("an import is listed while any limit it wrote still shows it, and undone only there")
    mutating func partly() {
        let a = save([row("Current session", 76), row("Other", 50)], read: monday9)
        let b = save([row("Other", 30)], read: monday9 + hours(1))
        #expect(offered == [b, a])
        let undida = data.undoImport(a, now: monday11)
        #expect(undida)
        #expect(left == ["Other": 30])
        #expect(data.history.last?.message == "Update partly undone: Current session 76% left · Other 50% left. "
            + "1 limit kept the newer number saved since.")
    }

    @Test("a limit removed since the import drops off")
    mutating func removed() {
        save([row("Current session", 76)], read: monday9)
        data.deleteWindow(data.windowStates(zone: .gmt)[0].window.id, now: monday11)
        #expect(offered.isEmpty)
        #expect(left.isEmpty)
    }

    @Test("an update applied days later is dated by when its numbers were read")
    mutating func dated() {
        // Read Monday 09:00 (reset at 11:00), saved on Wednesday.
        let wednesday = at("2026-12-02T09:00:00Z")
        save([row("Current session", 76)], read: monday9, savedAt: wednesday)
        let update = data.recentImports(since: monday11).single
        #expect(update.nickname == "Work")
        // Last cycle's figure never reads as current.
        #expect(update.describe(now: wednesday, zone: .gmt) == "Checked 2 days ago: Current session 76% left (has reset since)")
        #expect(update.describe(now: monday9 + hours(1), zone: .gmt) == "Checked 1h ago: Current session 76% left")
    }
}
