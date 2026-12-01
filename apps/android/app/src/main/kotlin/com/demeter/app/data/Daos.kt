package com.demeter.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface AccountDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(account: AccountEntity)

    @Query("SELECT * FROM accounts ORDER BY createdAtEpochSec")
    fun accounts(): Flow<List<AccountEntity>>

    @Query("SELECT * FROM accounts WHERE id = :id")
    suspend fun account(id: String): AccountEntity?

    @Query("SELECT * FROM accounts WHERE id = :id")
    fun accountFlow(id: String): Flow<AccountEntity?>

    @Query("DELETE FROM accounts WHERE id = :id")
    suspend fun delete(id: String)

    @Query("SELECT COUNT(*) FROM accounts WHERE provider = :provider")
    suspend fun countForProvider(provider: String): Int
}

@Dao
interface EvidenceDao {
    @Insert
    suspend fun insert(evidence: WindowEvidenceEntity): Long

    @Query("SELECT * FROM window_evidence WHERE rowId = :rowId")
    suspend fun byRowId(rowId: Long): WindowEvidenceEntity?

    /** The row that was current for [windowId] just before [rowId] was written. */
    @Query(
        """SELECT * FROM window_evidence WHERE windowId = :windowId AND rowId < :rowId
           ORDER BY rowId DESC LIMIT 1""",
    )
    suspend fun previousFor(windowId: String, rowId: Long): WindowEvidenceEntity?

    @Query(
        """SELECT windowId, resetAtEpochSec FROM window_evidence
           WHERE deleted = 0 AND resetAtEpochSec IS NOT NULL
             AND NOT EXISTS (SELECT 1 FROM import_records r WHERE r.undone = 1
               AND (',' || r.evidenceRowIdsCsv || ',') LIKE ('%,' || window_evidence.rowId || ',%'))
           ORDER BY observedAtEpochSec, rowId""",
    )
    /** Every reset ever recorded, oldest first — minus readings an Undo took back. */
    fun resetHistory(): Flow<List<ResetPoint>>

    @Query(
        """SELECT windowId, resetAtEpochSec FROM window_evidence
           WHERE deleted = 0 AND resetAtEpochSec IS NOT NULL
             AND NOT EXISTS (SELECT 1 FROM import_records r WHERE r.undone = 1
               AND (',' || r.evidenceRowIdsCsv || ',') LIKE ('%,' || window_evidence.rowId || ',%'))
           ORDER BY observedAtEpochSec, rowId""",
    )
    suspend fun resetHistoryOnce(): List<ResetPoint>

    @Query(
        """SELECT * FROM window_evidence WHERE rowId IN
           (SELECT MAX(rowId) FROM window_evidence GROUP BY windowId)
           AND deleted = 0 ORDER BY windowId""",
    )
    fun latestWindows(): Flow<List<WindowEvidenceEntity>>

    @Query(
        """SELECT * FROM window_evidence WHERE rowId IN
           (SELECT MAX(rowId) FROM window_evidence GROUP BY windowId)
           AND deleted = 0 ORDER BY windowId""",
    )
    suspend fun latestWindowsOnce(): List<WindowEvidenceEntity>

    @Query(
        """SELECT * FROM window_evidence WHERE windowId = :windowId
           ORDER BY rowId DESC LIMIT 1""",
    )
    suspend fun latestForWindow(windowId: String): WindowEvidenceEntity?

    @Query("SELECT * FROM window_evidence WHERE accountId = :accountId ORDER BY rowId DESC")
    fun historyForAccount(accountId: String): Flow<List<WindowEvidenceEntity>>

    @Query("DELETE FROM window_evidence WHERE accountId = :accountId")
    suspend fun deleteForAccount(accountId: String)
}

@Dao
interface ReminderDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRule(rule: ReminderRuleEntity)

    @Query("SELECT * FROM reminder_rules")
    suspend fun rulesOnce(): List<ReminderRuleEntity>

    @Query("SELECT * FROM reminder_rules")
    fun rules(): Flow<List<ReminderRuleEntity>>

    @Query("SELECT * FROM reminder_rules WHERE windowId = :windowId")
    suspend fun ruleForWindow(windowId: String): ReminderRuleEntity?

    @Query("SELECT * FROM reminder_rules WHERE id = :id")
    suspend fun rule(id: String): ReminderRuleEntity?

    @Query("DELETE FROM reminder_rules WHERE accountId = :accountId")
    suspend fun deleteRulesForAccount(accountId: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertScheduled(scheduled: ScheduledReminderEntity): Long

    @Query("SELECT * FROM scheduled_reminders WHERE state = 'SCHEDULED'")
    suspend fun activeScheduled(): List<ScheduledReminderEntity>

    @Query("SELECT * FROM scheduled_reminders WHERE logicalId = :logicalId")
    suspend fun scheduledByLogicalId(logicalId: String): ScheduledReminderEntity?

    @Query("SELECT * FROM scheduled_reminders WHERE requestCode = :requestCode")
    suspend fun scheduledByRequestCode(requestCode: Long): ScheduledReminderEntity?

    /**
     * Moves a reminder out of SCHEDULED. Guarded, so when the reconciler and an alarm reach the
     * same row together, a DELIVERED row is never rewritten as CANCELLED (or the reverse).
     */
    @Query(
        """UPDATE scheduled_reminders SET state = :state, reason = :reason, deliveredAtEpochSec = :deliveredAt
           WHERE requestCode = :requestCode AND state = 'SCHEDULED'""",
    )
    suspend fun updateScheduledState(requestCode: Long, state: String, reason: String?, deliveredAt: Long?)

    /**
     * Schedules a reminder again that was cancelled before it ever reached the user. Returns
     * the number of rows changed: 0 when [logicalId] was delivered, suppressed or blocked.
     */
    @Query(
        """UPDATE scheduled_reminders SET state = 'SCHEDULED', reason = NULL, deliveredAtEpochSec = NULL,
           ruleId = :ruleId, triggerAtEpochSec = :triggerAt, resetAtEpochSec = :resetAt, shiftedFromEpochSec = :shiftedFrom
           WHERE logicalId = :logicalId AND state = 'CANCELLED'""",
    )
    suspend fun reviveCancelled(logicalId: String, ruleId: String, triggerAt: Long, resetAt: Long, shiftedFrom: Long?): Int

    /** Moves a still-scheduled reminder to the time the policy now plans for it. */
    @Query(
        """UPDATE scheduled_reminders SET triggerAtEpochSec = :triggerAt, shiftedFromEpochSec = :shiftedFrom
           WHERE requestCode = :requestCode AND state = 'SCHEDULED'""",
    )
    suspend fun retimeScheduled(requestCode: Long, triggerAt: Long, shiftedFrom: Long?)

    @Query("SELECT * FROM scheduled_reminders WHERE accountId = :accountId ORDER BY triggerAtEpochSec DESC LIMIT 20")
    fun scheduledForAccount(accountId: String): Flow<List<ScheduledReminderEntity>>

    @Query("SELECT * FROM scheduled_reminders WHERE state = 'SCHEDULED' AND accountId = :accountId ORDER BY triggerAtEpochSec LIMIT 1")
    fun nextScheduledForAccount(accountId: String): Flow<ScheduledReminderEntity?>

    @Insert
    suspend fun insertEvent(event: ReminderEventEntity)

    @Query("SELECT * FROM reminder_events ORDER BY id DESC LIMIT 100")
    fun events(): Flow<List<ReminderEventEntity>>

    @Query("SELECT * FROM reminder_events WHERE accountId = :accountId ORDER BY id DESC LIMIT 50")
    fun eventsForAccount(accountId: String): Flow<List<ReminderEventEntity>>
}

@Dao
interface InboxDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLedger(entry: InboxLedgerEntity)

    /**
     * Moves an inbox ledger row from its 2.0.0 key to the current one (see
     * ScreenshotInbox.ledgerEntry). Returns the number of rows moved: 0 or 1.
     */
    @Query("UPDATE inbox_ledger SET documentId = :key WHERE source = :source AND documentId = :legacyKey")
    suspend fun rekeyLedger(source: String, legacyKey: String, key: String): Int

    @Query("SELECT * FROM inbox_ledger WHERE source = :source AND documentId = :documentId")
    suspend fun ledgerEntry(source: String, documentId: String): InboxLedgerEntity?

    @Query("SELECT documentId FROM inbox_ledger WHERE source = :source")
    suspend fun ledgerKeys(source: String): List<String>

    @Query("DELETE FROM inbox_ledger WHERE source = :source AND documentId = :documentId")
    suspend fun deleteLedgerRow(source: String, documentId: String)

    @Query("SELECT COUNT(*) FROM inbox_ledger WHERE source = :source AND outcome = 'IMPORTED' AND processedAtEpochSec >= :sinceEpochSec")
    fun importedSince(source: String, sinceEpochSec: Long): Flow<Int>

    @Query("DELETE FROM inbox_ledger WHERE source = :source")
    suspend fun clearLedger(source: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPending(pending: PendingImportEntity)

    @Query("SELECT * FROM pending_imports ORDER BY capturedAtEpochSec DESC")
    fun pending(): Flow<List<PendingImportEntity>>

    @Query("SELECT * FROM pending_imports WHERE id = :id")
    suspend fun pendingById(id: String): PendingImportEntity?

    @Query("DELETE FROM pending_imports WHERE id = :id")
    suspend fun deletePending(id: String)

    /** Takes a waiting screenshot out of Review; 0 means someone else already did. */
    @Query("DELETE FROM pending_imports WHERE id = :id")
    suspend fun claimPending(id: String): Int

    @Query("SELECT COUNT(*) FROM pending_imports")
    suspend fun pendingCount(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertImportRecord(record: ImportRecordEntity)

    @Query("SELECT * FROM import_records WHERE importId = :importId")
    suspend fun importRecord(importId: String): ImportRecordEntity?

    /** The evidence rows of every import already undone, one comma-separated list per import. */
    @Query("SELECT evidenceRowIdsCsv FROM import_records WHERE undone = 1")
    suspend fun undoneEvidenceRowIds(): List<String>

    @Query("SELECT importId FROM import_records WHERE accountId = :accountId")
    suspend fun importIdsForAccount(accountId: String): List<String>

    @Query("DELETE FROM import_records WHERE accountId = :accountId")
    suspend fun deleteImportRecordsForAccount(accountId: String)
}

@Dao
interface BridgeDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPairing(pairing: BridgePairingEntity)

    // Ordered, so nothing depends on SQLite's row order (REPLACE moves a row to the end).
    @Query("SELECT * FROM bridge_pairings ORDER BY pairedAtEpochSec, bridgeId")
    fun pairings(): Flow<List<BridgePairingEntity>>

    @Query("SELECT * FROM bridge_pairings ORDER BY pairedAtEpochSec, bridgeId")
    suspend fun pairingsOnce(): List<BridgePairingEntity>

    @Query("SELECT * FROM bridge_pairings WHERE bridgeId = :bridgeId")
    suspend fun pairing(bridgeId: String): BridgePairingEntity?

    @Query("DELETE FROM bridge_pairings WHERE bridgeId = :bridgeId")
    suspend fun deletePairing(bridgeId: String)

    /** An UPDATE, not an upsert: if the user unpaired meanwhile, the pairing stays gone. */
    @Query(
        """UPDATE bridge_pairings SET lastSeq = :seq, lastIssuedAtEpochSec = :issuedAt,
           lastCheckedAtEpochSec = :checkedAt, lastStatus = :status
           WHERE bridgeId = :bridgeId AND keyId = :keyId""",
    )
    suspend fun recordAccepted(bridgeId: String, keyId: String, seq: Long, issuedAt: Long, checkedAt: Long, status: String?)

    /** Every pairing shares the one snapshot file, so a rejection is news for all of them. */
    @Query("UPDATE bridge_pairings SET lastCheckedAtEpochSec = :checkedAt, lastStatus = :status")
    suspend fun recordRejected(checkedAt: Long, status: String)

    /** Lets the last accepted snapshot be read once more. */
    @Query("UPDATE bridge_pairings SET lastSeq = MAX(lastSeq - 1, 0) WHERE bridgeId = :bridgeId")
    suspend fun rewindSeq(bridgeId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLink(link: BridgeWindowLinkEntity)

    @Query("SELECT * FROM bridge_window_links")
    fun links(): Flow<List<BridgeWindowLinkEntity>>

    @Query("SELECT * FROM bridge_window_links")
    suspend fun linksOnce(): List<BridgeWindowLinkEntity>

    @Query("SELECT * FROM bridge_window_links WHERE windowKey = :windowKey")
    suspend fun link(windowKey: String): BridgeWindowLinkEntity?

    @Query("DELETE FROM bridge_window_links WHERE windowKey = :windowKey")
    suspend fun deleteLink(windowKey: String)

    @Query("DELETE FROM bridge_window_links WHERE bridgeId = :bridgeId")
    suspend fun deleteLinksFor(bridgeId: String)

    @Query("DELETE FROM bridge_window_links WHERE accountId = :accountId")
    suspend fun deleteLinksForAccount(accountId: String)
}
