package com.demeter.app.data

import com.demeter.app.platform.TimeFormat
import com.demeter.domain.model.CadencePolicy
import com.demeter.domain.model.CapacityState
import com.demeter.domain.model.ConfirmationState
import com.demeter.domain.model.CyclePolicy
import com.demeter.domain.model.MonitoredAccount
import com.demeter.domain.model.Provider
import com.demeter.domain.model.ResetCadence
import com.demeter.domain.model.SourceType
import com.demeter.domain.model.UsageWindow
import com.demeter.domain.model.WindowKind
import com.demeter.domain.model.WindowState
import com.demeter.domain.reminder.EvidencePolicy
import com.demeter.domain.reminder.ReminderDefaults
import com.demeter.domain.reminder.ReminderRule
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

const val MAX_ACCOUNTS_PER_PROVIDER = 3

/**
 * @param autoReminders read each time a window is first recorded: when true, a new weekly or
 *   monthly window gets [ReminderDefaults] without the user setting anything up.
 */
class DemeterRepository(
    private val db: DemeterDb,
    private val autoReminders: () -> Boolean = { false },
) {

    // ---- mapping ----

    private fun AccountEntity.toDomain() = MonitoredAccount(
        id = id,
        provider = Provider.valueOf(provider),
        nickname = nickname,
        createdAt = Instant.ofEpochSecond(createdAtEpochSec),
    )

    private fun WindowEvidenceEntity.toDomain() = UsageWindow(
        id = windowId,
        accountId = accountId,
        label = label,
        kind = WindowKind.valueOf(kind),
        capacity = when (capacityType) {
            "EXHAUSTED" -> CapacityState.Exhausted
            "UNKNOWN" -> CapacityState.UnknownLimit()
            else -> CapacityState.Known(remainingPercent ?: 0)
        },
        resetAt = resetAtEpochSec?.let(Instant::ofEpochSecond),
        windowDuration = durationMinutes?.let(Duration::ofMinutes),
        observedAt = Instant.ofEpochSecond(observedAtEpochSec),
        source = SourceType.valueOf(source),
        confirmation = ConfirmationState.valueOf(confirmation),
        resetTimeShown = resetTimeShown,
    )

    private fun ReminderRuleEntity.toDomain() = ReminderRule(
        id = id,
        accountId = accountId,
        windowId = windowId,
        leadMinutes = leadMinutesCsv.split(',').filter { it.isNotBlank() }.map { it.trim().toInt() },
        evidencePolicy = EvidencePolicy.valueOf(evidencePolicy),
        remindWhenUnknown = remindWhenUnknown,
        minRemainingPercent = minRemainingPercent,
        quietStartMinuteOfDay = quietStartMinuteOfDay,
        quietEndMinuteOfDay = quietEndMinuteOfDay,
        enabled = enabled,
    )

    // ---- accounts ----

    fun accounts(): Flow<List<MonitoredAccount>> =
        db.accountDao().accounts().map { list -> list.map { it.toDomain() } }

    fun accountFlow(id: String): Flow<MonitoredAccount?> =
        db.accountDao().accountFlow(id).map { it?.toDomain() }

    suspend fun canAddAccount(provider: Provider): Boolean =
        db.accountDao().countForProvider(provider.name) < MAX_ACCOUNTS_PER_PROVIDER

    suspend fun addAccount(provider: Provider, nickname: String): String {
        val id = UUID.randomUUID().toString()
        db.accountDao().upsert(
            AccountEntity(id, provider.name, nickname.trim(), Instant.now().epochSecond),
        )
        return id
    }

    suspend fun deleteAccount(id: String) {
        db.accountDao().delete(id)
        db.evidenceDao().deleteForAccount(id)
        db.reminderDao().deleteRulesForAccount(id)
        db.bridgeDao().deleteLinksForAccount(id)
        logEvent(id, null, "account_deleted", "Account and its local history were deleted.")
    }

    // ---- evidence (append-only) ----

    fun latestWindows(): Flow<List<UsageWindow>> =
        db.evidenceDao().latestWindows().map { list -> list.map { it.toDomain() } }

    suspend fun latestWindowsOnce(): List<UsageWindow> =
        db.evidenceDao().latestWindowsOnce().map { it.toDomain() }

    suspend fun latestForWindow(windowId: String): UsageWindow? =
        db.evidenceDao().latestForWindow(windowId)?.takeIf { !it.deleted }?.toDomain()

    fun historyForAccount(accountId: String): Flow<List<UsageWindow>> =
        db.evidenceDao().historyForAccount(accountId).map { list -> list.map { it.toDomain() } }

    // ---- reset cadence (the Reset Schedule Engine's inputs) ----

    /**
     * Every window's latest evidence paired with how its reset recurs. Screens and the
     * reconciler call [WindowState.at] with their own clock to get the current cycle.
     */
    fun windowStates(): Flow<List<WindowState>> =
        combine(
            db.accountDao().accounts(),
            db.evidenceDao().latestWindows(),
            db.evidenceDao().resetHistory(),
        ) { accounts, latest, history -> toStates(accounts, latest, history) }

    suspend fun windowStatesOnce(): List<WindowState> =
        toStates(
            db.accountDao().accounts().first(),
            db.evidenceDao().latestWindowsOnce(),
            db.evidenceDao().resetHistoryOnce(),
        )

    suspend fun windowStateFor(windowId: String): WindowState? =
        windowStatesOnce().firstOrNull { it.window.id == windowId }

    private fun toStates(
        accounts: List<AccountEntity>,
        latest: List<WindowEvidenceEntity>,
        history: List<ResetPoint>,
    ): List<WindowState> {
        val providerOf = accounts.associate { it.id to runCatching { Provider.valueOf(it.provider) }.getOrNull() }
        val resetsOf = history.groupBy({ it.windowId }, { Instant.ofEpochSecond(it.resetAtEpochSec) })
        return latest.map { row ->
            val window = row.toDomain()
            val provider = providerOf[window.accountId]
            val cadence = if (provider == null) {
                ResetCadence.UNKNOWN
            } else {
                CadencePolicy.cadenceFor(provider, window, resetsOf[window.id].orEmpty())
            }
            WindowState(window, cadence)
        }
    }

    /** Records new evidence for a window (new windowId = new window). Never updates in place. */
    suspend fun recordEvidence(
        accountId: String,
        windowId: String?,
        label: String,
        kind: WindowKind,
        capacity: CapacityState,
        resetAt: Instant?,
        duration: Duration?,
        source: SourceType,
        note: String?,
        observedAt: Instant = Instant.now(),
        confirmation: ConfirmationState = ConfirmationState.USER_EDITED,
        quiet: Boolean = false,
        resetTimeShown: Boolean = true,
    ): String = recordEvidenceRow(
        accountId, windowId, label, kind, capacity, resetAt, duration, source, note,
        observedAt, confirmation, quiet, resetTimeShown,
    ).first

    /**
     * As [recordEvidence], also returning the inserted rowId so an automatic import can be
     * undone. [observedAt] is when the evidence was true (a screenshot's capture time, a
     * bridge snapshot's read time), never merely when Demeter processed it. [quiet] skips
     * the "usage updated" audit line for unchanged background refreshes. [resetTimeShown] is
     * false when the screen gave only the reset's date ([resetAt] is then local midnight).
     */
    suspend fun recordEvidenceRow(
        accountId: String,
        windowId: String?,
        label: String,
        kind: WindowKind,
        capacity: CapacityState,
        resetAt: Instant?,
        duration: Duration?,
        source: SourceType,
        note: String?,
        observedAt: Instant = Instant.now(),
        confirmation: ConfirmationState = ConfirmationState.USER_EDITED,
        quiet: Boolean = false,
        resetTimeShown: Boolean = true,
    ): Pair<String, Long> {
        val id = windowId ?: UUID.randomUUID().toString()
        val previous = windowId?.let { windowStateFor(it) }
        // A bridge link arrives with its window id already chosen, so "new" means no rows yet.
        val firstRow = windowId == null || db.evidenceDao().latestForWindow(windowId) == null
        val rowId = db.evidenceDao().insert(
            WindowEvidenceEntity(
                windowId = id,
                accountId = accountId,
                label = label,
                kind = kind.name,
                capacityType = when (capacity) {
                    is CapacityState.Exhausted -> "EXHAUSTED"
                    is CapacityState.UnknownLimit -> "UNKNOWN"
                    is CapacityState.Known -> "KNOWN"
                },
                remainingPercent = (capacity as? CapacityState.Known)?.remainingPercent,
                resetAtEpochSec = resetAt?.epochSecond,
                durationMinutes = (duration ?: kind.defaultDuration)?.toMinutes(),
                observedAtEpochSec = observedAt.epochSecond,
                source = source.name,
                confirmation = confirmation.name,
                note = note,
                resetTimeShown = resetTimeShown,
            ),
        )
        if (!quiet) {
            logEvent(
                accountId, id, "evidence_recorded",
                when (source) {
                    SourceType.MANUAL -> "Usage entered by hand."
                    SourceType.PASTE -> "Usage updated from pasted text."
                    SourceType.SCREENSHOT -> "Usage updated from a screenshot."
                    SourceType.BRIDGE -> "Usage updated from your Mac."
                },
            )
        }
        if (firstRow) addDefaultReminder(accountId, id, kind, label)
        // A fixed weekly reset that moved is worth saying out loud: projections now follow
        // the new anchor, and the user should know why their countdown changed. Two date-only
        // readings compare by calendar date, so a daylight saving change is not a move.
        val prevReset = previous?.window?.resetAt
        if (previous != null && prevReset != null && resetAt != null) {
            val dateOnly = !previous.window.resetTimeShown && !resetTimeShown
            CyclePolicy.anchorShift(prevReset, previous.cadence, resetAt, dateOnly, ZoneId.systemDefault())?.let { shift ->
                logEvent(
                    accountId, id, "reset_moved",
                    "${label}'s reset moved ${if (shift.isNegative) "earlier" else "later"} by " +
                        "${TimeFormat.span(shift.abs())} — projections now follow the new time.",
                )
            }
        }
        // Recording your own evidence adopts a sample account: "(sample)" marks
        // fabricated seed data, and from this update on the account holds yours —
        // so "Personal (sample)" becomes just "Personal".
        db.accountDao().account(accountId)?.let { acct ->
            if (acct.nickname.endsWith(" (sample)")) {
                val adopted = acct.nickname.removeSuffix(" (sample)")
                db.accountDao().upsert(acct.copy(nickname = adopted))
                logEvent(
                    accountId, null, "sample_adopted",
                    "Renamed to \"$adopted\" — this account now holds your own evidence.",
                )
            }
        }
        return id to rowId
    }

    /**
     * Reverts an automatic import without rewriting history: each window it touched gets a
     * new row restoring the evidence that was current before (or a tombstone if the import
     * created the window). Returns false if it was already undone or does not exist.
     */
    suspend fun undoImport(importId: String): Boolean {
        val inbox = db.inboxDao()
        val record = inbox.importRecord(importId) ?: return false
        if (record.undone) return false
        val rowIds = record.evidenceRowIdsCsv.split(',').mapNotNull { it.trim().toLongOrNull() }
        for (rowId in rowIds) {
            val imported = db.evidenceDao().byRowId(rowId) ?: continue
            val before = db.evidenceDao().previousFor(imported.windowId, rowId)
            val restore = if (before != null && !before.deleted) {
                before.copy(rowId = 0, note = "Restored — automatic import undone")
            } else {
                imported.copy(rowId = 0, deleted = true, note = "Removed — automatic import undone")
            }
            db.evidenceDao().insert(restore)
        }
        inbox.upsertImportRecord(record.copy(undone = true))
        logEvent(record.accountId, null, "import_undone", "Automatic import undone: ${record.summary}.")
        return true
    }

    suspend fun deleteWindow(accountId: String, windowId: String) {
        val latest = db.evidenceDao().latestForWindow(windowId) ?: return
        db.evidenceDao().insert(
            latest.copy(rowId = 0, deleted = true, observedAtEpochSec = Instant.now().epochSecond),
        )
        logEvent(accountId, windowId, "window_removed", "Usage window removed.")
    }

    // ---- automatic imports (Screenshot Inbox) ----

    fun pendingImports(): Flow<List<PendingImportEntity>> = db.inboxDao().pending()

    fun inboxImportedSince(source: String, sinceEpochSec: Long): Flow<Int> =
        db.inboxDao().importedSince(source, sinceEpochSec)

    // ---- Mac bridge ----

    fun bridgePairings(): Flow<List<BridgePairingEntity>> = db.bridgeDao().pairings()

    fun bridgeLinks(): Flow<List<BridgeWindowLinkEntity>> = db.bridgeDao().links()

    /** True when the window's latest row is a tombstone: the user removed it on purpose. */
    suspend fun windowWasRemoved(windowId: String): Boolean =
        db.evidenceDao().latestForWindow(windowId)?.deleted == true

    suspend fun pendingImport(id: String): PendingImportEntity? = db.inboxDao().pendingById(id)

    suspend fun queueForReview(pending: PendingImportEntity) = db.inboxDao().upsertPending(pending)

    suspend fun discardPending(id: String) = db.inboxDao().deletePending(id)

    /**
     * Applies parsed usage windows to [accountId] as evidence observed at [capturedAt].
     * Windows match existing ones by label; anything new becomes a new window. A window
     * whose current evidence is NEWER than the capture is left alone — an old screenshot
     * must never overwrite fresher evidence. Returns the import record (for Undo), or null
     * when nothing was written.
     */
    suspend fun applyImport(
        accountId: String,
        windows: List<UsageScreenParser.ParsedWindow>,
        capturedAt: Instant,
        source: SourceType,
        confirmation: ConfirmationState,
    ): ImportRecordEntity? {
        val existing = latestWindowsOnce().filter { it.accountId == accountId }
        val written = mutableListOf<Long>()
        val labels = mutableListOf<String>()
        for (w in windows) {
            val match = existing.firstOrNull { it.label.equals(w.label, ignoreCase = true) }
            if (match != null && match.observedAt.isAfter(capturedAt)) continue
            val capacity = when {
                w.exhausted -> CapacityState.Exhausted
                w.remainingPercent != null -> CapacityState.Known(w.remainingPercent)
                else -> CapacityState.UnknownLimit()
            }
            val (_, rowId) = recordEvidenceRow(
                accountId = accountId,
                windowId = match?.id,
                label = w.label,
                kind = w.kind,
                capacity = capacity,
                resetAt = w.resetAt,
                duration = w.kind.defaultDuration,
                source = source,
                note = "Imported from a screenshot",
                observedAt = capturedAt,
                confirmation = confirmation,
                quiet = true,
                resetTimeShown = w.resetTimeShown,
            )
            written += rowId
            labels += when (capacity) {
                is CapacityState.Known -> "${w.label} ${capacity.remainingPercent}% left"
                is CapacityState.Exhausted -> "${w.label} used up"
                is CapacityState.UnknownLimit -> w.label
            }
        }
        if (written.isEmpty()) return null
        val record = ImportRecordEntity(
            importId = UUID.randomUUID().toString(),
            createdAtEpochSec = Instant.now().epochSecond,
            source = source.name,
            accountId = accountId,
            evidenceRowIdsCsv = written.joinToString(","),
            summary = labels.joinToString(" · "),
            undone = false,
        )
        db.inboxDao().upsertImportRecord(record)
        logEvent(accountId, null, "screenshot_imported", "Updated from your screenshot: ${record.summary}.")
        return record
    }

    // ---- reminder rules ----

    fun rules(): Flow<List<ReminderRule>> =
        db.reminderDao().rules().map { list -> list.map { it.toDomain() } }

    suspend fun rulesOnce(): List<ReminderRule> =
        db.reminderDao().rulesOnce().map { it.toDomain() }

    suspend fun ruleForWindow(windowId: String): ReminderRule? =
        db.reminderDao().ruleForWindow(windowId)?.toDomain()

    suspend fun ruleById(id: String): ReminderRule? = db.reminderDao().rule(id)?.toDomain()

    suspend fun saveRule(rule: ReminderRule) {
        db.reminderDao().upsertRule(
            ReminderRuleEntity(
                id = rule.id,
                accountId = rule.accountId,
                windowId = rule.windowId,
                leadMinutesCsv = rule.leadMinutes.joinToString(","),
                evidencePolicy = rule.evidencePolicy.name,
                remindWhenUnknown = rule.remindWhenUnknown,
                minRemainingPercent = rule.minRemainingPercent,
                quietStartMinuteOfDay = rule.quietStartMinuteOfDay,
                quietEndMinuteOfDay = rule.quietEndMinuteOfDay,
                enabled = rule.enabled,
            ),
        )
        logEvent(rule.accountId, rule.windowId, "rule_saved", if (rule.enabled) "Reminder rule saved." else "Reminder rule saved (off).")
    }

    /**
     * A brand-new weekly or monthly window gets a day's notice and an at-reset note, so
     * tracking an allowance is enough to be reminded about it. Never touches a window that
     * already has a rule — the user's own choices always win.
     */
    private suspend fun addDefaultReminder(accountId: String, windowId: String, kind: WindowKind, label: String) {
        if (!autoReminders()) return
        if (db.reminderDao().ruleForWindow(windowId) != null) return
        val rule = ReminderDefaults.ruleFor(UUID.randomUUID().toString(), accountId, windowId, kind) ?: return
        saveRule(rule)
        logEvent(
            accountId, windowId, "auto_reminder",
            "Reminders set for $label: ${TimeFormat.leadsDescription(rule.leadMinutes)}. Change them any time.",
        )
    }

    // ---- scheduled reminders + audit ----

    val reminderDao: ReminderDao get() = db.reminderDao()

    suspend fun logEvent(accountId: String?, windowId: String?, type: String, message: String) {
        db.reminderDao().insertEvent(
            ReminderEventEntity(
                atEpochSec = Instant.now().epochSecond,
                accountId = accountId,
                windowId = windowId,
                type = type,
                message = message,
            ),
        )
    }
}
