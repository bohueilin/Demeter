package com.demeter.app

import com.demeter.app.data.RecentImportRow
import com.demeter.app.data.WindowEvidenceEntity
import com.demeter.app.platform.capture.ImportUndo
import com.demeter.domain.model.CapacityState
import com.demeter.domain.model.ConfirmationState
import com.demeter.domain.model.SourceType
import com.demeter.domain.model.UsageWindow
import com.demeter.domain.model.WindowKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

/** Which screenshot updates the in-app list offers to undo, and how it dates them. */
class ImportUndoTest {

    private val utc = ZoneId.of("UTC")
    private val monday9 = Instant.parse("2026-11-30T09:00:00Z")
    private val monday11 = Instant.parse("2026-11-30T11:00:00Z")

    private fun row(rowId: Long, remaining: Int, observedAt: Instant, windowId: String = "w", resetAt: Instant = monday11) =
        WindowEvidenceEntity(
            rowId = rowId,
            windowId = windowId,
            accountId = "a",
            label = "Current session",
            kind = WindowKind.SESSION.name,
            capacityType = "KNOWN",
            remainingPercent = remaining,
            resetAtEpochSec = resetAt.epochSecond,
            durationMinutes = 300,
            observedAtEpochSec = observedAt.epochSecond,
            source = SourceType.SCREENSHOT.name,
            confirmation = ConfirmationState.UNREVIEWED.name,
            note = null,
        )

    private fun window(r: WindowEvidenceEntity) = UsageWindow(
        id = r.windowId,
        accountId = r.accountId,
        label = r.label,
        kind = WindowKind.SESSION,
        capacity = CapacityState.Known(r.remainingPercent!!),
        resetAt = Instant.ofEpochSecond(r.resetAtEpochSec!!),
        windowDuration = null,
        observedAt = Instant.ofEpochSecond(r.observedAtEpochSec),
        source = SourceType.SCREENSHOT,
        confirmation = ConfirmationState.UNREVIEWED,
    )

    private fun import(id: String, csv: String, appliedAt: Instant = monday9) =
        RecentImportRow(id, appliedAt.epochSecond, "Current session 76% left", "Work", csv)

    /** The imports the list offers, given every evidence row and which one is each window's latest. */
    private fun listed(imports: List<RecentImportRow>, rows: List<WindowEvidenceEntity>, vararg latest: WindowEvidenceEntity) =
        ImportUndo.undoable(
            imports,
            written = rows.associateBy { it.rowId },
            latest = latest.associateBy { it.windowId },
            windows = latest.map(::window),
        ).map { it.importId }

    // A wrote row 10 (76% left), B wrote row 11 (40% left) on the same window.
    private val a = row(10, remaining = 76, observedAt = monday9)
    private val b = row(11, remaining = 40, observedAt = monday9.plusSeconds(3_600))

    @Test
    fun `an import whose reading is still on screen can be undone`() {
        assertEquals(listOf("A"), listed(listOf(import("A", "10")), listOf(a), a))
    }

    @Test
    fun `an import newer evidence has replaced drops off`() {
        // Undo would bury B under something older — an older reading never overwrites newer evidence.
        assertEquals(emptyList<String>(), listed(listOf(import("A", "10")), listOf(a, b), b))
    }

    @Test
    fun `after undoing a later import, the earlier one is back on screen and can be undone`() {
        // Undoing B appended row 12, a copy of A's reading: the card shows A's 76% again.
        val restoredA = a.copy(rowId = 12, note = "Restored — automatic import undone")
        assertEquals(listOf("A"), listed(listOf(import("A", "10")), listOf(a, b, restoredA), restoredA))
    }

    @Test
    fun `an import is listed while any window it wrote still shows it`() {
        // Undo then takes back the window still showing it and keeps the newer numbers on the other.
        val other = row(20, remaining = 50, observedAt = monday9, windowId = "x")
        val newerOther = row(21, remaining = 30, observedAt = monday11, windowId = "x")
        assertEquals(listOf("A"), listed(listOf(import("A", "10,20")), listOf(a, other, newerOther), a, newerOther))
    }

    @Test
    fun `a window removed since the import drops off`() {
        assertEquals(emptyList<String>(), listed(listOf(import("A", "10")), listOf(a)))
    }

    @Test
    fun `an update applied days later is dated by when its numbers were read`() {
        // Read Monday 09:00 (reset at 11:00), applied from Review on Wednesday.
        val wednesday = Instant.parse("2026-12-02T09:00:00Z")
        val update = ImportUndo.undoable(
            listOf(import("A", "10", appliedAt = wednesday)),
            written = mapOf(10L to a),
            latest = mapOf("w" to a),
            windows = listOf(window(a)),
        ).single()
        val line = update.describe(now = wednesday, zone = utc)
        assertTrue(line, line.startsWith("Updated 2d ago: Current session 76% left"))
        // Last cycle's figure never reads as current.
        assertTrue(line, line.endsWith("a reset has passed since"))
        assertEquals("Updated 1h ago: Current session 76% left", update.describe(now = monday9.plusSeconds(3_600), zone = utc))
    }
}
