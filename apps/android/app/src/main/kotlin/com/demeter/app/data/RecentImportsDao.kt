package com.demeter.app.data

import androidx.room.Dao
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** One screenshot import not undone yet, with its account's current name. */
data class RecentImportRow(
    val importId: String,
    val createdAtEpochSec: Long,
    val summary: String,
    val nickname: String,
    val evidenceRowIdsCsv: String,
)

/**
 * Read-only view behind the in-app Undo list. The notification's Undo can be dismissed, or
 * never shown when notifications are off, so the app keeps its own way back.
 */
@Dao
interface RecentImportsDao {
    // Inner join: an import into an account that has since been deleted has nothing to undo.
    // Imports a newer reading has replaced are filtered out by ImportUndo.undoable.
    @Query(
        """SELECT r.importId, r.createdAtEpochSec, r.summary, a.nickname, r.evidenceRowIdsCsv
           FROM import_records r
           JOIN accounts a ON a.id = r.accountId
           WHERE r.undone = 0 AND r.createdAtEpochSec >= :sinceEpochSec
           ORDER BY r.createdAtEpochSec DESC""",
    )
    fun notUndoneSince(sinceEpochSec: Long): Flow<List<RecentImportRow>>

    /**
     * Moves an inbox ledger row from its 2.0.0 key to the current one (see
     * ScreenshotInbox.ledgerEntry). Returns the number of rows moved: 0 or 1.
     */
    @Query("UPDATE inbox_ledger SET documentId = :key WHERE source = :source AND documentId = :legacyKey")
    suspend fun rekeyLedger(source: String, legacyKey: String, key: String): Int
}
