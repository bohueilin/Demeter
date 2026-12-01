package com.demeter.app.platform.capture

import com.demeter.app.DemeterApp
import com.demeter.app.data.ImportEvidence
import com.demeter.app.data.RecentImportRow
import com.demeter.app.data.WindowEvidenceEntity
import com.demeter.app.platform.NotificationHelper
import com.demeter.app.platform.TimeFormat
import com.demeter.app.platform.widget.UsageWidget
import com.demeter.domain.model.UsageWindow
import java.time.Instant
import java.time.ZoneId

/** Undo for one automatic import, shared by its notification's action and the in-app list. */
object ImportUndo {

    /** A screenshot update Undo would still change, as the in-app list shows it. */
    data class Recent(
        val importId: String,
        val nickname: String,
        val summary: String,
        /** When its numbers were true — not when it was applied, which Review can make days later. */
        val readAt: Instant,
        /** The windows still showing its reading. */
        val windows: List<UsageWindow>,
    ) {
        /** What the update recorded, dated like every card, so last cycle's figure never reads as current. */
        fun describe(now: Instant, zone: ZoneId = ZoneId.systemDefault()): String =
            "Updated ${TimeFormat.agoPhrase(readAt, now)}: $summary" +
                if (windows.any { it.resetHasPassed(now, zone) }) " — a reset has passed since" else ""
    }

    /**
     * The [imports] Undo would still change: a window they wrote still shows their reading
     * ([ImportEvidence.isCurrent], the rule Undo itself applies).
     *
     * @param written evidence rows by row id, covering every row the imports list.
     * @param latest each window's latest row, by window id.
     * @param windows each window as it is shown now.
     */
    fun undoable(
        imports: List<RecentImportRow>,
        written: Map<Long, WindowEvidenceEntity>,
        latest: Map<String, WindowEvidenceEntity>,
        windows: List<UsageWindow>,
    ): List<Recent> = imports.mapNotNull { import ->
        val rows = ImportEvidence.rowIds(import.evidenceRowIdsCsv).mapNotNull { written[it] }
        val current = rows.filter { ImportEvidence.isCurrent(latest[it.windowId], it) }.map { it.windowId }
        if (current.isEmpty()) return@mapNotNull null
        Recent(
            importId = import.importId,
            nickname = import.nickname,
            summary = import.summary,
            readAt = Instant.ofEpochSecond(rows.minOf { it.observedAtEpochSec }),
            windows = windows.filter { it.id in current },
        )
    }

    /** Undoes [importId] where newer evidence has not replaced it; its notification goes either way. */
    suspend fun undo(app: DemeterApp, importId: String): Boolean {
        val undone = app.container.repository.undoImport(importId)
        if (undone) {
            app.container.reconciler.reconcile("inbox")
            UsageWidget.refresh(app)
        }
        NotificationHelper.cancel(app, NotificationHelper.importTag(importId))
        return undone
    }
}
