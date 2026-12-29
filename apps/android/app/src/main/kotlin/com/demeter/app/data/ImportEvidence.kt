package com.demeter.app.data

import com.demeter.domain.model.CapacityState
import com.demeter.domain.model.SourceType
import com.demeter.domain.model.UsageWindow
import com.demeter.domain.model.WindowKind
import java.time.Instant

/**
 * How an automatic import writes evidence and how Undo takes it back, kept apart from the
 * database so the rules can be tested on their own. Evidence is append-only: Undo never
 * deletes a row, it appends the one that should be current again — or nothing at all.
 */

/**
 * Marks a tombstone written by Undo (the import had created the window). Unlike a window the
 * user removed, it must not stop the Mac bridge from feeding that window later.
 */
const val UNDO_TOMBSTONE_NOTE = "Removed — automatic import undone"

internal object ImportEvidence {

    /** The evidence row ids an import record lists. */
    fun rowIds(csv: String): List<Long> = csv.split(',').mapNotNull { it.trim().toLongOrNull() }

    /**
     * True when [existing] already holds this reading — a pass stopped before its ledger row, or
     * a second tap in Review — so writing it again would only add a duplicate. The database
     * keeps whole seconds, so times are compared at that precision.
     */
    fun isRepeat(existing: UsageWindow, observedAt: Instant, capacity: CapacityState, resetAt: Instant?): Boolean =
        existing.observedAt.epochSecond == observedAt.epochSecond &&
            existing.capacity == capacity &&
            existing.resetAt?.epochSecond == resetAt?.epochSecond

    // How the pages name a tool's main limit. "Fable only" or "Antigravity weekly" is another limit.
    internal val MAIN_NAME = Regex(
        """(?:weekly|monthly|5[\s-]?hours?) (?:usage )?limit|codex weekly|current (?:session|usage)|all models""", RegexOption.IGNORE_CASE,
    )

    /**
     * The limit in [existing] that [parsed], one of the limits on [page], is a new number for: the
     * one with its label, or else the one the person typed in without a name. That "Weekly limit"
     * is the page's "Weekly usage limit" or "All models": the tool's only limit of that kind, still
     * under its usual name. Null when the page leaves a choice.
     */
    fun match(
        parsed: UsageScreenParser.ParsedWindow,
        page: List<UsageScreenParser.ParsedWindow>,
        existing: List<UsageWindow>,
    ): UsageWindow? {
        existing.firstOrNull { it.label.equals(parsed.label, ignoreCase = true) }?.let { return it }
        val main = page.filter { it.kind == parsed.kind && MAIN_NAME.matches(it.label) }
        val own = existing.singleOrNull { it.kind == parsed.kind } ?: return null
        val isUnnamed = own.source != SourceType.SCREENSHOT && own.label == own.kind.usualName
        // Pages call the same 5-hour limit "Current session" or "5-hour limit".
        val isRenamed = own.kind == WindowKind.SESSION && MAIN_NAME.matches(own.label)
        return own.takeIf { (isUnnamed || isRenamed) && main.singleOrNull() == parsed }
    }

    /**
     * The row to append so the window no longer shows the reading in [importedRowId], or null to
     * leave the window alone.
     *
     * Anything recorded since the import — a manual entry, your Mac, a newer screenshot — is
     * newer evidence, and an older reading must never replace it, so Undo then changes nothing.
     * Otherwise it brings back the latest earlier reading that no Undo has taken back, or
     * removes the window when the import created it.
     *
     * @param rows every row of the window, in any order.
     * @param undoneRowIds rows listed by imports already undone.
     */
    fun undoRow(rows: List<WindowEvidenceEntity>, importedRowId: Long, undoneRowIds: Set<Long>): WindowEvidenceEntity? {
        val ordered = rows.sortedBy { it.rowId }
        val imported = ordered.firstOrNull { it.rowId == importedRowId } ?: return null
        if (!isCurrent(ordered.last(), imported)) return null
        // Readings already taken back stay gone, including copies a restore made of them.
        val takenBack = ordered.filter { it.rowId in undoneRowIds || it.rowId == importedRowId }
        val before = ordered.lastOrNull { row -> row.rowId < importedRowId && takenBack.none { sameReading(it, row) } }
        return if (before != null && !before.deleted) {
            before.copy(rowId = 0, note = "Restored — automatic import undone")
        } else {
            imported.copy(rowId = 0, deleted = true, note = UNDO_TOMBSTONE_NOTE)
        }
    }

    /**
     * Later rows carrying the import's very reading (a restore's copy, or the same screenshot
     * imported twice). Undo takes these back with the import, so its reading stops counting
     * towards how a window's reset recurs.
     */
    fun copiesOf(rows: List<WindowEvidenceEntity>, importedRowId: Long): List<Long> {
        val imported = rows.firstOrNull { it.rowId == importedRowId } ?: return emptyList()
        return rows.filter { it.rowId > importedRowId && sameReading(it, imported) }.map { it.rowId }.sorted()
    }

    /**
     * True while a window's [latest] row still shows [imported]'s reading: the one rule for
     * whether Undo changes that window, used by Undo and by the list that offers it. A restore
     * that brought this very reading back (undoing a later import first) still counts.
     */
    fun isCurrent(latest: WindowEvidenceEntity?, imported: WindowEvidenceEntity): Boolean =
        latest != null && sameReading(latest, imported)

    /** The same values from the same kind of source, true at the same moment. */
    private fun sameReading(a: WindowEvidenceEntity, b: WindowEvidenceEntity): Boolean =
        !a.deleted && !b.deleted &&
            a.observedAtEpochSec == b.observedAtEpochSec &&
            a.capacityType == b.capacityType &&
            a.remainingPercent == b.remainingPercent &&
            a.resetAtEpochSec == b.resetAtEpochSec &&
            a.source == b.source
}
