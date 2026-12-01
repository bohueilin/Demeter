package com.demeter.app.platform.capture

import androidx.room.withTransaction
import com.demeter.app.DemeterApp
import com.demeter.app.platform.NotificationHelper
import com.demeter.app.platform.widget.UsageWidget

/** Undo for one automatic import, shared by its notification's action and the in-app list. */
object ImportUndo {

    /**
     * An import can be undone only while every reading it wrote is still its window's latest
     * row. Undo writes the pre-import reading back on top, so once anything newer has landed
     * on one of those windows (a later screenshot, the Mac, a typed update, or the user
     * removing the window), undoing would bury newer evidence under older.
     */
    fun stillLatest(evidenceRowIdsCsv: String, latestRowIds: Set<Long>): Boolean =
        evidenceRowIdsCsv.split(',').mapNotNull { it.trim().toLongOrNull() }.all { it in latestRowIds }

    /** Undoes [importId] if it is still the latest; its notification goes either way. */
    suspend fun undo(app: DemeterApp, importId: String): Boolean {
        val db = app.container.db
        // One transaction, so no new reading can land between the check and the restore.
        val undone = db.withTransaction {
            val record = db.inboxDao().importRecord(importId)
            val latest = db.evidenceDao().latestWindowsOnce().mapTo(HashSet()) { it.rowId }
            record != null && stillLatest(record.evidenceRowIdsCsv, latest) &&
                app.container.repository.undoImport(importId)
        }
        if (undone) {
            app.container.reconciler.reconcile("inbox")
            UsageWidget.refresh(app)
        }
        NotificationHelper.cancel(app, NotificationHelper.importTag(importId))
        return undone
    }
}
