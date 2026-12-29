package com.demeter.app

import com.demeter.app.data.ImportEvidence
import com.demeter.app.data.UsageScreenParser.ParsedWindow
import com.demeter.app.data.WindowEvidenceEntity
import com.demeter.domain.model.CapacityState
import com.demeter.domain.model.ConfirmationState
import com.demeter.domain.model.SourceType
import com.demeter.domain.model.UsageWindow
import com.demeter.domain.model.WindowKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class ImportEvidenceTest {

    private fun row(
        rowId: Long,
        remaining: Int,
        observedAt: Long,
        source: SourceType = SourceType.SCREENSHOT,
        deleted: Boolean = false,
        note: String? = null,
    ) = WindowEvidenceEntity(
        rowId = rowId,
        windowId = "w",
        accountId = "a",
        label = "All models",
        kind = WindowKind.WEEKLY.name,
        capacityType = "KNOWN",
        remainingPercent = remaining,
        resetAtEpochSec = 1_800_000_000,
        durationMinutes = 10_080,
        observedAtEpochSec = observedAt,
        source = source.name,
        confirmation = ConfirmationState.UNREVIEWED.name,
        note = note,
        deleted = deleted,
    )

    // Yesterday's manual entry, then two screenshot imports A (10:00) and B (14:00).
    private val yesterday = row(9, remaining = 90, observedAt = 1_000, source = SourceType.MANUAL)
    private val importA = row(10, remaining = 76, observedAt = 2_000)
    private val importB = row(11, remaining = 40, observedAt = 3_000)

    private fun copyOf(r: WindowEvidenceEntity, rowId: Long) =
        r.copy(rowId = rowId, note = "Restored — automatic import undone")

    @Test
    fun `undo restores the reading from before while the import is still current`() {
        val restore = ImportEvidence.undoRow(listOf(yesterday, importA), importedRowId = 10, undoneRowIds = emptySet())!!
        assertEquals(90, restore.remainingPercent)
        assertEquals(1_000, restore.observedAtEpochSec)
        assertEquals(0, restore.rowId) // appended, never written in place
        assertFalse(restore.deleted)
    }

    @Test
    fun `undo never puts an older reading over newer evidence`() {
        // B (or a manual entry, or your Mac) wrote after A: undoing A must leave the window alone.
        assertNull(ImportEvidence.undoRow(listOf(yesterday, importA, importB), importedRowId = 10, undoneRowIds = emptySet()))
        val mac = row(11, remaining = 55, observedAt = 2_500, source = SourceType.BRIDGE)
        assertNull(ImportEvidence.undoRow(listOf(yesterday, importA, mac), importedRowId = 10, undoneRowIds = emptySet()))
    }

    @Test
    fun `undo never removes a window that newer evidence has written to since`() {
        // A created the window; your Mac updated it afterwards.
        val mac = row(11, remaining = 55, observedAt = 2_500, source = SourceType.BRIDGE)
        assertNull(ImportEvidence.undoRow(listOf(importA, mac), importedRowId = 10, undoneRowIds = emptySet()))
    }

    @Test
    fun `undoing A then B goes back past A rather than bringing A's numbers back`() {
        assertNull(ImportEvidence.undoRow(listOf(yesterday, importA, importB), 10, emptySet()))
        val restore = ImportEvidence.undoRow(listOf(yesterday, importA, importB), importedRowId = 11, undoneRowIds = setOf(10))!!
        assertEquals(90, restore.remainingPercent)
        assertEquals(1_000, restore.observedAtEpochSec)
    }

    @Test
    fun `undoing B then A ends on the reading from before both`() {
        // Undo B restores A's reading (what was current before B) as row 12…
        val afterUndoB = listOf(yesterday, importA, importB, copyOf(importA, 12))
        // …which is still A's reading, so undoing A now takes it back too.
        val restore = ImportEvidence.undoRow(afterUndoB, importedRowId = 10, undoneRowIds = setOf(11))!!
        assertEquals(90, restore.remainingPercent)
        assertEquals(listOf(12L), ImportEvidence.copiesOf(afterUndoB, importedRowId = 10))
    }

    @Test
    fun `a reading copied from an undone import is never restored`() {
        // B then A undone (row 12 is B's undo bringing A back), then import C: undoing C skips both.
        val importC = row(13, remaining = 20, observedAt = 4_000)
        val rows = listOf(yesterday, importA, importB, copyOf(importA, 12), importC)
        val restore = ImportEvidence.undoRow(rows, importedRowId = 13, undoneRowIds = setOf(10, 11))!!
        assertEquals(90, restore.remainingPercent)
    }

    @Test
    fun `undoing the import that created a window removes it`() {
        val restore = ImportEvidence.undoRow(listOf(importA), importedRowId = 10, undoneRowIds = emptySet())!!
        assertTrue(restore.deleted)
        assertEquals(76, restore.remainingPercent)
    }

    @Test
    fun `a window removed before the import is removed again rather than brought back`() {
        val removed = yesterday.copy(rowId = 9, deleted = true)
        val restore = ImportEvidence.undoRow(listOf(yesterday.copy(rowId = 8), removed, importA), 10, emptySet())!!
        assertTrue(restore.deleted)
    }

    @Test
    fun `the same screenshot imported twice is undone in one go`() {
        val again = importA.copy(rowId = 12)
        val rows = listOf(yesterday, importA, again)
        assertEquals(90, ImportEvidence.undoRow(rows, importedRowId = 10, undoneRowIds = emptySet())!!.remainingPercent)
        assertEquals(listOf(12L), ImportEvidence.copiesOf(rows, importedRowId = 10))
    }

    @Test
    fun `row ids read back from the stored list`() {
        assertEquals(listOf(3L, 14L, 15L), ImportEvidence.rowIds("3, 14,15,"))
        assertEquals(emptyList<Long>(), ImportEvidence.rowIds(""))
    }

    private fun window(remaining: Int, observedAt: Instant, resetAt: Instant?) = UsageWindow(
        id = "w",
        accountId = "a",
        label = "All models",
        kind = WindowKind.WEEKLY,
        capacity = CapacityState.Known(remaining),
        resetAt = resetAt,
        windowDuration = null,
        observedAt = observedAt,
        source = SourceType.SCREENSHOT,
        confirmation = ConfirmationState.UNREVIEWED,
    )

    @Test
    fun `the same reading at the same moment is a repeat, not new evidence`() {
        val at = Instant.ofEpochSecond(2_000)
        val reset = Instant.ofEpochSecond(1_800_000_000)
        val stored = window(76, at, reset)
        // The database keeps whole seconds; a screenshot's time has milliseconds.
        assertTrue(ImportEvidence.isRepeat(stored, at.plusMillis(400), CapacityState.Known(76), reset.plusMillis(250)))
        assertFalse(ImportEvidence.isRepeat(stored, at, CapacityState.Known(75), reset))
        assertFalse(ImportEvidence.isRepeat(stored, at.plusSeconds(60), CapacityState.Known(76), reset))
        assertFalse(ImportEvidence.isRepeat(stored, at, CapacityState.Known(76), null))
    }

    @Test
    fun `a screenshot updates the limit the person typed in without a name`() {
        val typed = window(80, Instant.ofEpochSecond(2_000), null).copy(id = "typed", label = "Weekly limit", source = SourceType.MANUAL)
        fun row(label: String, kind: WindowKind = WindowKind.WEEKLY) = ParsedWindow(label, kind, 20, 80, null, null, exhausted = false)
        fun matched(label: String, vararg others: ParsedWindow, existing: List<UsageWindow> = listOf(typed)) =
            row(label).let { ImportEvidence.match(it, listOf(it, *others), existing)?.id }

        assertEquals("typed", matched("Weekly usage limit", row("5 hour usage limit", WindowKind.SESSION)))
        assertEquals("typed", matched("All models", row("Fable only")))
        val shortTyped = typed.copy(id = "short", label = "5-hour limit", kind = WindowKind.SESSION)
        for (label in listOf("Current session", "5 hour usage limit", "Current usage")) {
            val short = row(label, WindowKind.SESSION)
            assertEquals(label, "short", ImportEvidence.match(short, listOf(short), listOf(typed, shortTyped))?.id)
        }

        // A page that renamed its 5-hour limit still shows the same one.
        val oldName = shortTyped.copy(label = "Current session", source = SourceType.SCREENSHOT)
        val newName = row("5-hour limit", WindowKind.SESSION)
        assertEquals("short", ImportEvidence.match(newName, listOf(newName), listOf(oldName))?.id)

        // One model's or a side product's limit is another limit, even alone on a cropped page.
        for (label in listOf("Fable only", "Antigravity weekly", "Code review", "GPT-5 weekly usage limit")) assertNull(label, matched(label))
        // The page leaves a choice, or the limit has a name of its own already.
        assertNull(matched("All models", row("Weekly usage limit")))
        assertNull(matched("Weekly usage limit", existing = listOf(typed, typed.copy(id = "b", label = "Fable only"))))
        assertNull(matched("Weekly usage limit", existing = listOf(typed.copy(label = "Work"))))
        assertNull(matched("Weekly usage limit", existing = listOf(typed.copy(source = SourceType.SCREENSHOT))))
        // The same label always comes first.
        val named = typed.copy(id = "named", label = "all models", source = SourceType.SCREENSHOT)
        assertEquals("named", matched("All models", existing = listOf(typed, named)))
    }
}
