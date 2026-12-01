package com.demeter.app.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "accounts")
data class AccountEntity(
    @PrimaryKey val id: String,
    val provider: String,
    val nickname: String,
    val createdAtEpochSec: Long,
)

/**
 * Append-only evidence log. Every update inserts a new row; the current state of a
 * logical window is its highest rowId. Corrections never rewrite history.
 */
@Entity(tableName = "window_evidence", indices = [Index("windowId"), Index("accountId")])
data class WindowEvidenceEntity(
    @PrimaryKey(autoGenerate = true) val rowId: Long = 0,
    val windowId: String,
    val accountId: String,
    val label: String,
    val kind: String,
    val capacityType: String, // KNOWN | EXHAUSTED | UNKNOWN
    val remainingPercent: Int?,
    val resetAtEpochSec: Long?,
    val durationMinutes: Long?,
    val observedAtEpochSec: Long,
    val source: String,
    val confirmation: String,
    val note: String?,
    val deleted: Boolean = false,
    /**
     * False when the screen gave only the reset's date: resetAtEpochSec is then that day's
     * local midnight, the earliest it can be. Rows from before v3 showed a time or were typed in.
     */
    @ColumnInfo(defaultValue = "1")
    val resetTimeShown: Boolean = true,
)

@Entity(tableName = "reminder_rules", indices = [Index(value = ["windowId"], unique = true)])
data class ReminderRuleEntity(
    @PrimaryKey val id: String,
    val accountId: String,
    val windowId: String,
    val leadMinutesCsv: String,
    val evidencePolicy: String,
    val remindWhenUnknown: Boolean,
    val minRemainingPercent: Int,
    val quietStartMinuteOfDay: Int?,
    val quietEndMinuteOfDay: Int?,
    val enabled: Boolean,
)

/**
 * Persisted logical reminder intent. The autoincrement primary key doubles as the
 * collision-free PendingIntent request code (allocation-table design). Platform
 * alarm state is derived from these rows and repairable at any time.
 */
@Entity(tableName = "scheduled_reminders", indices = [Index(value = ["logicalId"], unique = true)])
data class ScheduledReminderEntity(
    @PrimaryKey(autoGenerate = true) val requestCode: Long = 0,
    val logicalId: String,
    val ruleId: String,
    val accountId: String,
    val windowId: String,
    val leadMinutes: Int,
    val triggerAtEpochSec: Long,
    val resetAtEpochSec: Long,
    val shiftedFromEpochSec: Long?,
    val state: String, // SCHEDULED | DELIVERED | SUPPRESSED | CANCELLED | BLOCKED
    val reason: String?,
    val deliveredAtEpochSec: Long?,
)

/** Plain-language audit trail: why Demeter scheduled, delivered, suppressed, or repaired. */
@Entity(tableName = "reminder_events", indices = [Index("accountId")])
data class ReminderEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val atEpochSec: Long,
    val accountId: String?,
    val windowId: String?,
    val type: String,
    val message: String,
)

/** One window's recorded reset, in observation order — input to cadence learning. */
data class ResetPoint(
    val windowId: String,
    val resetAtEpochSec: Long,
)

/**
 * One row per file an inbox has looked at, so nothing is processed twice. Holds no image,
 * no recognised text — only the file's identity, what happened, and the import it produced.
 */
@Entity(tableName = "inbox_ledger", primaryKeys = ["source", "documentId"])
data class InboxLedgerEntity(
    val source: String, // SCREENSHOTS | BRIDGE
    val documentId: String,
    val lastModifiedEpochMs: Long,
    val processedAtEpochSec: Long,
    val outcome: String, // IMPORTED | NEEDS_REVIEW | NOT_USAGE | UNREADABLE | ACCEPTED | REJECTED
    val importId: String?,
)

/** An import Demeter would not apply on its own; it waits in Review for one tap. */
@Entity(tableName = "pending_imports")
data class PendingImportEntity(
    @PrimaryKey val id: String,
    val createdAtEpochSec: Long,
    val source: String, // SCREENSHOT
    val provider: String?, // best guess; null when the screen did not say
    val capturedAtEpochSec: Long, // when the screenshot was taken, not when it was scanned
    val windowsJson: String, // the parsed windows; see ImportCodec
    val reason: String, // plain language: why it needs a person
)

/** Evidence rows written by one automatic import, so Undo can restore what was there before. */
@Entity(tableName = "import_records")
data class ImportRecordEntity(
    @PrimaryKey val importId: String,
    val createdAtEpochSec: Long,
    val source: String,
    val accountId: String,
    val evidenceRowIdsCsv: String,
    val summary: String,
    val undone: Boolean,
)

/** A Mac bridge the user paired by confirming its key fingerprint. Holds a public key only. */
@Entity(tableName = "bridge_pairings")
data class BridgePairingEntity(
    @PrimaryKey val bridgeId: String,
    val name: String,
    val publicKeyB64: String, // SubjectPublicKeyInfo DER, base64
    val keyId: String,
    val pairedAtEpochSec: Long,
    val lastSeq: Long,
    val lastIssuedAtEpochSec: Long?,
    val lastCheckedAtEpochSec: Long?,
    val lastStatus: String?,
)

/** Maps one bridge-reported window to the Demeter account window it updates. */
@Entity(tableName = "bridge_window_links")
data class BridgeWindowLinkEntity(
    @PrimaryKey val windowKey: String,
    val bridgeId: String,
    val accountId: String,
    val windowId: String,
    val label: String,
    val linkedAtEpochSec: Long,
)
