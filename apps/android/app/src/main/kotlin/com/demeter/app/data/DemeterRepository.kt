package com.demeter.app.data

import androidx.room.withTransaction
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

    /**
     * Returns the ids of the account's automatic imports, now deleted too, so their Undo
     * notifications can be cleared: their summaries are part of the account's history.
     */
    suspend fun deleteAccount(id: String): List<String> {
        db.accountDao().delete(id)
        db.evidenceDao().deleteForAccount(id)
        db.reminderDao().deleteRulesForAccount(id)
        db.bridgeDao().deleteLinksForAccount(id)
        val importIds = db.inboxDao().importIdsForAccount(id)
        db.inboxDao().deleteImportRecordsForAccount(id)
        db.reminderDao().deleteEventsForAccount(id)
        logEvent(null, null, "account_deleted", "You removed a tool and its history.")
        return importIds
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
                    SourceType.MANUAL -> "You typed in $label."
                    SourceType.PASTE -> "$label updated from text you pasted."
                    SourceType.SCREENSHOT -> "$label updated from a screenshot."
                    SourceType.BRIDGE -> "$label updated from your Mac."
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
                    "$label now resets ${TimeFormat.span(shift.abs())} ${if (shift.isNegative) "earlier" else "later"} than before.",
                )
            }
        }
        // Saving real numbers to an example turns it into the user's own:
        // "Claude (sample)" becomes "Claude".
        db.accountDao().account(accountId)?.let { acct ->
            if (acct.nickname.endsWith(SampleData.SUFFIX)) {
                val adopted = acct.nickname.removeSuffix(SampleData.SUFFIX)
                db.accountDao().upsert(acct.copy(nickname = adopted))
                // Its other windows still hold fabricated figures. Once the account is the user's,
                // they would read as the user's own numbers — so they go. A window the user
                // edited is no longer sample data and stays.
                val stale = db.evidenceDao().latestWindowsOnce()
                    .filter { it.accountId == accountId && it.windowId != id && it.note == SampleData.NOTE }
                stale.forEach {
                    db.evidenceDao().insert(
                        it.copy(
                            rowId = 0,
                            deleted = true,
                            observedAtEpochSec = Instant.now().epochSecond,
                            note = SampleData.ADOPTION_TOMBSTONE_NOTE,
                        ),
                    )
                }
                logEvent(
                    accountId, null, "sample_adopted",
                    "$adopted now holds your own numbers. Its examples were removed.",
                )
            }
        }
        return id to rowId
    }

    /**
     * Reverts an automatic import without rewriting history: each window it touched gets a
     * new row restoring the evidence that was current before (or a tombstone if the import
     * created the window) — but only while the import's reading is still the window's
     * latest. A window that newer evidence has replaced since is left alone, so a late tap
     * on an old notification never brings back an older reading (see [ImportEvidence.undoRow]).
     * Returns false, changing nothing, if it was already undone, does not exist, its account is
     * gone, or newer evidence has replaced it on every window.
     */
    suspend fun undoImport(importId: String): Boolean = db.withTransaction {
        val inbox = db.inboxDao()
        val record = inbox.importRecord(importId)
        if (record == null || record.undone || db.accountDao().account(record.accountId) == null) {
            return@withTransaction false
        }
        val undoneRowIds = inbox.undoneEvidenceRowIds().flatMap(ImportEvidence::rowIds).toSet()
        val rowIds = ImportEvidence.rowIds(record.evidenceRowIdsCsv)
        val takenBack = rowIds.toMutableSet()
        var restored = 0
        var kept = 0
        for (rowId in rowIds) {
            val imported = db.evidenceDao().byRowId(rowId) ?: continue
            val rows = db.evidenceDao().historyForAccount(imported.accountId).first()
                .filter { it.windowId == imported.windowId }
            takenBack += ImportEvidence.copiesOf(rows, rowId)
            val restore = ImportEvidence.undoRow(rows, rowId, undoneRowIds)
            if (restore == null) {
                kept++
            } else {
                db.evidenceDao().insert(restore)
                restored++
            }
        }
        // Nothing to take back: the import stays as it was, so the caller can say so truthfully.
        if (restored == 0) return@withTransaction false
        // Listing the copies too keeps this reading out of every window's reset history.
        inbox.upsertImportRecord(record.copy(undone = true, evidenceRowIdsCsv = takenBack.sorted().joinToString(",")))
        val message = when {
            kept == 0 -> "Update undone: ${record.summary}."
            else -> "Update partly undone: ${record.summary}. " +
                "$kept limit${if (kept == 1) "" else "s"} kept the newer number saved since."
        }
        logEvent(record.accountId, null, "import_undone", message)
        true
    }

    suspend fun deleteWindow(accountId: String, windowId: String) {
        val latest = db.evidenceDao().latestForWindow(windowId) ?: return
        db.evidenceDao().insert(
            // An explicit note, so a removal can never be mistaken for an Undo tombstone.
            latest.copy(rowId = 0, deleted = true, observedAtEpochSec = Instant.now().epochSecond, note = "Removed by you"),
        )
        logEvent(accountId, windowId, "window_removed", "${latest.label} removed.")
    }

    // ---- automatic imports (Screenshot Inbox) ----

    fun pendingImports(): Flow<List<PendingImportEntity>> = db.inboxDao().pending()

    // ---- Mac bridge ----

    fun bridgePairings(): Flow<List<BridgePairingEntity>> = db.bridgeDao().pairings()

    fun bridgeLinks(): Flow<List<BridgeWindowLinkEntity>> = db.bridgeDao().links()

    /**
     * True when the user removed the window on purpose. A tombstone an Undo wrote (the undone
     * import had created the window) is not a removal: the window simply has no reading yet.
     */
    suspend fun windowWasRemoved(windowId: String): Boolean =
        db.evidenceDao().latestForWindow(windowId)?.let {
            it.deleted && it.note != UNDO_TOMBSTONE_NOTE && it.note != SampleData.ADOPTION_TOMBSTONE_NOTE
        } == true

    suspend fun pendingImport(id: String): PendingImportEntity? = db.inboxDao().pendingById(id)

    suspend fun queueForReview(pending: PendingImportEntity) = db.inboxDao().upsertPending(pending)

    /** Forgets the pictures in Review whose limits have all reset since. Returns how many still wait. */
    suspend fun dropResetPending(): Int {
        val pending = db.inboxDao().pending().first()
        val waiting = ImportCodec.stillWaiting(pending, Instant.now()).map { it.id }
        pending.filter { it.id !in waiting }.forEach { db.inboxDao().deletePending(it.id) }
        return waiting.size
    }

    suspend fun discardPending(id: String) = db.inboxDao().deletePending(id)

    /** What applying a screenshot from Review did. */
    sealed interface ReviewOutcome {
        data class Applied(val record: ImportRecordEntity) : ReviewOutcome

        /** Every window already had newer evidence: the screenshot left Review with nothing changed. */
        data class NothingNewer(val accountId: String) : ReviewOutcome

        /** The provider already has as many accounts as Demeter tracks; the screenshot still waits. */
        data object AccountLimit : ReviewOutcome

        /** Already applied or discarded (a second tap), reset since, or nothing was read to apply. */
        data object Gone : ReviewOutcome
    }

    /** Applies a screenshot waiting in Review to [accountId], as confirmed evidence. */
    suspend fun applyReviewed(pendingId: String, accountId: String): ReviewOutcome =
        applyReviewed(pendingId) { accountId }

    /** Applies a screenshot waiting in Review to a new account for [provider]. */
    suspend fun applyReviewedAsNewAccount(pendingId: String, provider: Provider): ReviewOutcome =
        applyReviewed(pendingId) {
            if (canAddAccount(provider)) addAccount(provider, provider.displayLabel) else null
        }

    /**
     * Claiming the waiting screenshot and writing its evidence happen in one transaction: a
     * double tap applies it once (the second finds it gone), and an apply cut short leaves it
     * waiting instead of half-applied.
     *
     * @param account the account to apply to, or null when none may be added.
     */
    private suspend fun applyReviewed(pendingId: String, account: suspend () -> String?): ReviewOutcome =
        db.withTransaction {
            val inbox = db.inboxDao()
            val pending = inbox.pendingById(pendingId) ?: return@withTransaction ReviewOutcome.Gone
            // Limits that have reset while the picture waited are not saved.
            val windows = ImportCodec.stillWaiting(listOf(pending), Instant.now()).flatMap { ImportCodec.decode(it.windowsJson) }
            // Review only offers Discard for these; never create an account with nothing to put in it.
            if (windows.isEmpty()) return@withTransaction ReviewOutcome.Gone
            val accountId = account() ?: return@withTransaction ReviewOutcome.AccountLimit
            if (inbox.claimPending(pendingId) == 0) return@withTransaction ReviewOutcome.Gone
            val record = applyImport(
                accountId = accountId,
                windows = windows,
                capturedAt = Instant.ofEpochSecond(pending.capturedAtEpochSec),
                source = SourceType.SCREENSHOT,
                confirmation = ConfirmationState.INDIVIDUALLY_CONFIRMED,
            )
            if (record != null) {
                ReviewOutcome.Applied(record)
            } else {
                logEvent(
                    accountId, null, "import_skipped_newer",
                    "A screenshot changed nothing: these numbers, or newer ones, were already saved.",
                )
                ReviewOutcome.NothingNewer(accountId)
            }
        }

    /**
     * Applies parsed usage windows to [accountId] as evidence observed at [capturedAt].
     * Windows match existing ones as [ImportEvidence.match] says; anything new becomes a new window. A window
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
        // An example's made-up numbers never count as newer than a real picture.
        val existing = db.evidenceDao().latestWindowsOnce()
            .filter { it.accountId == accountId && it.note != SampleData.NOTE }.map { it.toDomain() }
        val written = mutableListOf<Long>()
        val labels = mutableListOf<String>()
        for (w in windows) {
            val match = ImportEvidence.match(w, windows, existing)
            if (match != null && match.observedAt.isAfter(capturedAt)) continue
            val capacity = when {
                w.exhausted -> CapacityState.Exhausted
                w.remainingPercent != null -> CapacityState.Known(w.remainingPercent)
                else -> CapacityState.UnknownLimit()
            }
            // The same reading again (one screenshot saved twice, or applied once already) adds nothing.
            if (match != null && ImportEvidence.isRepeat(match, capturedAt, capacity, w.resetAt)) continue
            val (_, rowId) = recordEvidenceRow(
                accountId = accountId,
                windowId = match?.id,
                label = w.label,
                // A window already tracked keeps its kind: the parser's guess from a label must
                // not turn the user's 5-hour session into a weekly window, or back.
                kind = match?.kind ?: w.kind,
                capacity = capacity,
                resetAt = w.resetAt,
                duration = match?.windowDuration ?: w.kind.defaultDuration,
                source = source,
                note = if (source == SourceType.PASTE) "From pasted text" else "Imported from a screenshot",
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
        val from = if (source == SourceType.PASTE) "text you pasted" else "your screenshot"
        logEvent(accountId, null, "screenshot_imported", "Updated from $from: ${record.summary}.")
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
        logEvent(rule.accountId, rule.windowId, "rule_saved", if (rule.enabled) "Reminders set: ${TimeFormat.leadsDescription(rule.leadMinutes)}." else "Reminders turned off.")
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
            "Demeter set reminders for $label by itself. Change them any time.",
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
