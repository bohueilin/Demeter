package com.demeter.app.ui

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.demeter.app.DemeterApp
import com.demeter.app.data.SampleData
import com.demeter.app.data.UsageScreenParser
import com.demeter.app.platform.capture.BridgeInbox
import com.demeter.app.platform.capture.CaptureJobs
import com.demeter.app.platform.capture.CapturePass
import com.demeter.app.platform.capture.CaptureSettings
import com.demeter.app.platform.capture.FolderGrants
import com.demeter.app.platform.capture.ImportUndo
import com.demeter.app.platform.capture.PickedScreenshots
import com.demeter.app.platform.widget.UsageWidget
import com.demeter.app.platform.EmailComposer
import com.demeter.app.platform.NotificationHelper
import com.demeter.app.platform.TimeFormat
import com.demeter.domain.model.CapacityState
import com.demeter.domain.model.ConfirmationState
import com.demeter.domain.model.Provider
import com.demeter.domain.model.SourceType
import com.demeter.domain.model.WindowKind
import com.demeter.domain.reminder.ReminderDefaults
import com.demeter.domain.reminder.ReminderRule
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Duration
import java.time.Instant

class DemeterViewModel(app: Application) : AndroidViewModel(app) {

    private val container = (app as DemeterApp).container
    val repo = container.repository

    private val prefs = app.getSharedPreferences("demeter", Application.MODE_PRIVATE)

    var onboarded: Boolean
        get() = prefs.getBoolean("onboarded", false)
        set(value) = prefs.edit().putBoolean("onboarded", value).apply()

    /**
     * Destination for the notification's "Email" action and the Settings summary. Stored locally
     * only; Demeter never sends mail itself — it hands a pre-filled draft to the user's mail app.
     */
    var reminderEmail: String
        get() = prefs.getString(EmailComposer.PREF_EMAIL, "").orEmpty()
        set(value) = prefs.edit().putString(EmailComposer.PREF_EMAIL, value.trim()).apply()

    /** Builds a plain-text summary of every account and window, for the mail composer. */
    fun buildSummaryEmail(onReady: (subject: String, body: String) -> Unit) {
        viewModelScope.launch {
            val accountRows = container.db.accountDao().accounts().first()
            val latest = repo.latestWindowsOnce()
            val now = Instant.now()
            val text = buildString {
                appendLine("Demeter: what is left")
                appendLine(TimeFormat.resetLabel(now))
                appendLine()
                if (accountRows.isEmpty()) appendLine("No tools yet.")
                accountRows.forEach { a ->
                    val tool = Provider.valueOf(a.provider).displayLabel
                    appendLine(if (a.nickname.contains(tool, ignoreCase = true)) a.nickname else "${a.nickname} ($tool)")
                    val mine = com.demeter.app.ui.screens.upcoming(latest.filter { it.accountId == a.id }, now)
                    if (mine.isEmpty()) appendLine("  No current numbers")
                    mine.forEach { w ->
                        val capacity = when (val c = w.capacity) {
                            is CapacityState.Known -> "${c.remainingPercent}% left"
                            is CapacityState.Exhausted -> "used up"
                            is CapacityState.UnknownLimit -> "amount left not known"
                        }
                        // A reset the screen gave only by day is named by day, never counted to a midnight.
                        val reset = w.resetAt?.let {
                            "resets ${TimeFormat.parsedResetLabel(it, w.resetTimeShown)} " +
                                "(${TimeFormat.untilReset(it, w.resetTimeShown, now)})"
                        } ?: "no reset time yet"
                        appendLine("  • ${w.label}: $capacity, $reset (checked ${TimeFormat.agoPhrase(w.observedAt, now)})")
                    }
                    appendLine()
                }
                appendLine("These are the numbers you gave Demeter. Check the tool itself for the latest.")
            }
            onReady("What is left on my AI tools", text)
        }
    }

    /** Privacy mode: blocks screenshots and hides content in the app switcher (FLAG_SECURE). */
    val privacySecure = mutableStateOf(prefs.getBoolean("privacy_secure", false))

    fun setPrivacySecure(enabled: Boolean) {
        prefs.edit().putBoolean("privacy_secure", enabled).apply()
        privacySecure.value = enabled
        viewModelScope.launch {
            repo.logEvent(
                null, null, "privacy_mode",
                if (enabled) "Demeter is hidden in recent apps." else "Demeter shows in recent apps again.",
            )
        }
    }

    /** Adds each tool under its own name. Real tools replace any examples. */
    fun addTools(tools: List<Provider>, onAdded: (accountIds: List<String>) -> Unit) {
        viewModelScope.launch {
            removeSamples()
            onAdded(tools.filter { repo.canAddAccount(it) }.map { repo.addAccount(it, it.displayLabel) })
        }
    }

    /** Adds one more account of a tool, under the name the person gave it. Examples don't count, so they go first. */
    fun addAccount(provider: Provider, name: String, onAdded: (accountId: String) -> Unit) {
        viewModelScope.launch {
            removeSamples()
            if (repo.canAddAccount(provider)) onAdded(repo.addAccount(provider, name.trim()))
        }
    }

    fun renameAccount(accountId: String, name: String) {
        viewModelScope.launch {
            container.db.accountDao().rename(accountId, name.trim())
            UsageWidget.refresh(getApplication())
        }
    }

    fun recordEvidence(
        accountId: String,
        windowId: String?,
        label: String,
        kind: WindowKind,
        capacity: CapacityState,
        resetAt: Instant?,
        duration: Duration?,
        source: SourceType,
        // False keeps a date-only reset ("resets on October 31") date-only when it is re-saved.
        resetTimeShown: Boolean = true,
        onDone: () -> Unit = {},
    ) {
        viewModelScope.launch {
            repo.recordEvidence(
                accountId, windowId, label, kind, capacity, resetAt, duration, source, note = null,
                resetTimeShown = resetTimeShown,
            )
            container.reconciler.reconcile("evidence_change")
            UsageWidget.refresh(getApplication())
            onDone()
        }
    }

    fun saveRule(rule: ReminderRule, onDone: () -> Unit = {}) {
        viewModelScope.launch {
            repo.saveRule(rule)
            container.reconciler.reconcile("rule_change")
            UsageWidget.refresh(getApplication())
            onDone()
        }
    }

    private val quickLeadMutex = Mutex()

    /**
     * Toggles one quick-pick lead (3d/2d/1d) on a window's rule. Read-modify-write is
     * serialized behind a mutex and always reads the CURRENT persisted rule, so rapid
     * multi-select taps in the quick sheet can never drop each other's updates. Only
     * lead membership and enablement change; every other setting is preserved. A rule
     * is created with [ReminderDefaults.newRule] when none exists.
     */
    fun toggleQuickLead(accountId: String, windowId: String, leadMinutes: Int) {
        viewModelScope.launch {
            quickLeadMutex.withLock {
                val base = repo.ruleForWindow(windowId) ?: ReminderDefaults.newRule(java.util.UUID.randomUUID().toString(), accountId, windowId, emptyList())
                val armed = base.enabled && leadMinutes in base.leadMinutes
                val newLeads =
                    if (armed) base.leadMinutes.toSet() - leadMinutes
                    else base.leadMinutes.toSet() + leadMinutes
                repo.saveRule(
                    base.copy(
                        leadMinutes = newLeads.sortedDescending(),
                        enabled = newLeads.isNotEmpty(),
                    ),
                )
                container.reconciler.reconcile("rule_change")
                UsageWidget.refresh(getApplication())
            }
        }
    }

    fun deleteWindow(accountId: String, windowId: String) {
        viewModelScope.launch {
            repo.deleteWindow(accountId, windowId)
            NotificationHelper.cancelReminders(getApplication(), accountId, windowId)
            container.reconciler.reconcile("window_removed")
            UsageWidget.refresh(getApplication())
        }
    }

    fun deleteAccount(accountId: String, onDone: () -> Unit) {
        viewModelScope.launch {
            removeAccount(accountId)
            onDone()
        }
    }

    private suspend fun removeAccount(accountId: String) {
        // A pass in flight would write the account's bridge links and evidence back.
        val importIds = CapturePass.exclusive { repo.deleteAccount(accountId) }
        // Their Undo notifications show the account's name and figures: they go too.
        NotificationHelper.cancelImports(getApplication(), importIds)
        NotificationHelper.cancelReminders(getApplication(), accountId)
        container.reconciler.reconcile("account_deleted")
        // Last: the reconciler needs these rows to cancel their alarms.
        repo.reminderDao.deleteScheduledForAccount(accountId)
        UsageWidget.refresh(getApplication())
    }

    private suspend fun removeSamples() =
        repo.accounts().first().filter { it.nickname.endsWith(SampleData.SUFFIX) }.forEach { removeAccount(it.id) }

    fun seedSamples(onDone: () -> Unit = {}) {
        viewModelScope.launch {
            removeSamples()
            SampleData.seed(container.db)
            UsageWidget.refresh(getApplication())
            onDone()
        }
    }

    fun clearSamples(onDone: () -> Unit) {
        viewModelScope.launch {
            removeSamples()
            onDone()
        }
    }

    fun testNotification() {
        NotificationHelper.postTest(getApplication())
    }

    // ---- pictures the person picked or shared ----

    /** Something to tell the person once, on Today; [undo] is what its Undo button takes back. */
    data class Message(val text: String, val undo: List<PickedScreenshots.Saved> = emptyList())

    val message = mutableStateOf<Message?>(null)

    /** How many reads are under way, so a screen can say "Reading…". */
    val picturesReading = mutableIntStateOf(0)

    /** Reads [uris] with the same care as the watched folder, then reports what became of them. */
    fun readPictures(uris: List<Uri>, accountId: String? = null, onDone: (PickedScreenshots.Outcome) -> Unit) {
        viewModelScope.launch {
            picturesReading.intValue++
            val outcome = try {
                PickedScreenshots.read(getApplication(), uris, accountId)
            } finally {
                picturesReading.intValue--
            }
            message.value = outcome.message()?.let { Message(it, outcome.saved) }
            onDone(outcome)
        }
    }

    /** Newest first and one at a time: undoing an older picture does nothing while a newer one stands. */
    fun undo(saved: List<PickedScreenshots.Saved>) {
        viewModelScope.launch {
            saved.asReversed().forEach { if (it.isNew) removeAccount(it.accountId) else ImportUndo.undo(getApplication(), it.importId) }
        }
    }

    /** Saves several limits read from text the person pasted. */
    fun savePasted(accountId: String, limits: List<UsageScreenParser.ParsedWindow>, onDone: () -> Unit) {
        viewModelScope.launch {
            val saved = repo.applyImport(accountId, limits, Instant.now(), SourceType.PASTE, ConfirmationState.BULK_CONFIRMED)
            container.reconciler.reconcile("evidence_change")
            UsageWidget.refresh(getApplication())
            message.value = if (saved == null) {
                Message("Demeter already had these numbers.")
            } else {
                val name = repo.accounts().first().first { it.id == accountId }.nickname
                Message("$name updated.", listOf(PickedScreenshots.Saved(saved.importId, accountId, name, isNew = false)))
            }
            onDone()
        }
    }

    /** Exports all local data as JSON text through the system share sheet. No secrets exist to leak. */
    fun exportData(onReady: (String) -> Unit) {
        viewModelScope.launch {
            val json = org.json.JSONObject().apply {
                put("app", "Demeter")
                put("exportedAt", Instant.now().toString())
                put("note", "These are the numbers you gave Demeter, not official figures from the providers.")
                put(
                    "accounts",
                    org.json.JSONArray().also { arr ->
                        container.db.accountDao().accounts().first().forEach { a ->
                            arr.put(
                                org.json.JSONObject()
                                    .put("nickname", a.nickname)
                                    .put("provider", a.provider)
                                    .put("createdAtEpochSec", a.createdAtEpochSec),
                            )
                        }
                    },
                )
                put(
                    "latestWindows",
                    org.json.JSONArray().also { arr ->
                        repo.latestWindowsOnce().forEach { w ->
                            arr.put(
                                org.json.JSONObject()
                                    .put("label", w.label)
                                    .put("kind", w.kind.name)
                                    .put(
                                        "remainingPercent",
                                        (w.capacity as? com.demeter.domain.model.CapacityState.Known)?.remainingPercent ?: org.json.JSONObject.NULL,
                                    )
                                    .put("state", w.capacity::class.simpleName)
                                    .put("resetAt", w.resetAt?.toString() ?: org.json.JSONObject.NULL)
                                    .put("observedAt", w.observedAt.toString())
                                    .put("source", w.source.name),
                            )
                        }
                    },
                )
                put(
                    "reminderRules",
                    org.json.JSONArray().also { arr ->
                        repo.rulesOnce().forEach { r ->
                            arr.put(
                                org.json.JSONObject()
                                    .put("leadMinutes", r.leadMinutes.joinToString(","))
                                    .put("evidencePolicy", r.evidencePolicy.name)
                                    .put("remindWhenUnknown", r.remindWhenUnknown)
                                    .put("enabled", r.enabled),
                            )
                        }
                    },
                )
            }
            repo.logEvent(null, null, "export", "You exported your data.")
            onReady(json.toString(2))
        }
    }

    /** Deletes everything: cancels all platform alarms, clears every table, and forgets the reminder email. */
    fun deleteAllData(onDone: () -> Unit = {}) {
        viewModelScope.launch {
            // Waits out any capture pass in flight: it works from rows it read before the wipe
            // and would otherwise write the Mac pairing, evidence and settings straight back.
            CapturePass.exclusive {
                repo.reminderDao.activeScheduled().forEach { container.alarmScheduler.cancel(it.requestCode) }
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    container.db.clearAllTables()
                }
                // "Delete all data" must mean all of it — the saved email address is personal data too.
                prefs.edit().remove(EmailComposer.PREF_EMAIL).remove("privacy_secure").apply()
                privacySecure.value = false
                // Capture settings and folder grants go too: nothing keeps watching after a wipe.
                capture.screenshotTree?.let { FolderGrants.release(getApplication(), it) }
                capture.bridgeUri?.let { FolderGrants.release(getApplication(), it) }
                capture.clear()
                CaptureJobs.schedule(getApplication())
                // Posted notifications show nicknames and figures (and offer an Undo for data
                // that no longer exists), so they go with everything else.
                androidx.core.app.NotificationManagerCompat.from(getApplication()).cancelAll()
            }
            captureChanged()
            UsageWidget.refresh(getApplication())
            repo.logEvent(null, null, "deleted_all", "You deleted all data.")
            onDone()
        }
    }

    // ---- automatic capture ----

    val capture = CaptureSettings(app)

    /** Bumped whenever capture settings change, so screens re-read the (unobservable) prefs. */
    val captureVersion = mutableIntStateOf(0)

    private fun captureChanged() {
        captureVersion.intValue++
    }

    /** Turns the Screenshot Inbox on for [treeUri]; only screenshots taken from now on count. */
    fun enableScreenshotInbox(treeUri: Uri, onResult: (Boolean) -> Unit) {
        val app = getApplication<Application>()
        if (!FolderGrants.persist(app, treeUri)) {
            onResult(false)
            return
        }
        capture.screenshotTree?.takeIf { it != treeUri }?.let { FolderGrants.release(app, it) }
        capture.screenshotTree = treeUri
        capture.screenshotSinceMs = System.currentTimeMillis()
        CaptureJobs.schedule(app)
        captureChanged()
        viewModelScope.launch {
            repo.logEvent(
                null, null, "capture_enabled",
                "Demeter now reads new screenshots in ${FolderGrants.displayPath(treeUri)}.",
            )
        }
        onResult(true)
    }

    fun disableScreenshotInbox() {
        val app = getApplication<Application>()
        viewModelScope.launch {
            // Waits out a pass in flight, which could otherwise import a screenshot it had
            // already read after the user said stop.
            CapturePass.exclusive {
                capture.screenshotTree?.let { FolderGrants.release(app, it) }
                capture.screenshotTree = null
                // Nothing should be left that could name the screenshots Demeter looked at: their
                // ledger rows go, and so does the key behind them — unless the Mac bridge still
                // keys its own file's row with it, which would then read its last snapshot again.
                container.db.inboxDao().clearLedger(com.demeter.app.platform.capture.ScreenshotInbox.SOURCE)
                if (capture.bridgeUri == null) com.demeter.app.platform.capture.ScreenshotInbox.forgetLedgerKey()
            }
            CaptureJobs.schedule(app)
            captureChanged()
            repo.logEvent(null, null, "capture_disabled", "Demeter stopped reading new screenshots.")
        }
    }

    /** Off: every screenshot Demeter recognises waits for the person to say yes. */
    fun setAutoApply(enabled: Boolean) {
        capture.autoApply = enabled
        captureChanged()
    }

    fun dismissCaptureNudge() {
        capture.captureNudgeDismissed = true
        captureChanged()
    }

    fun dismissReminderNudge() {
        capture.reminderNudgeDismissed = true
        captureChanged()
    }

    /** Only affects windows tracked from now on; existing rules are never touched. */
    fun setAutoReminders(enabled: Boolean) {
        capture.autoReminders = enabled
        captureChanged()
    }

    // ---- Mac bridge ----

    /** [source] is the Mac's one file, or the folder it fills over a cable. */
    fun chooseBridge(source: Uri) {
        val app = getApplication<DemeterApp>()
        if (!FolderGrants.persist(app, source)) {
            message.value = Message("Android didn't keep access to that. Please choose it again.")
            return
        }
        capture.bridgeUri?.takeIf { it != source }?.let { FolderGrants.release(app, it) }
        capture.bridgeUri = source
        CaptureJobs.schedule(app)
        captureChanged()
        viewModelScope.launch {
            repo.logEvent(null, null, "bridge_folder", "Demeter now reads your Mac's numbers from ${FolderGrants.displayPath(source)}.")
            CapturePass.run(app, "manual")
            captureChanged()
        }
    }

    suspend fun loadBridgeProposal(): com.demeter.app.bridge.PairingProposal? =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            BridgeInbox.pendingProposal(getApplication(), capture)
        }

    // Pairing changes wait for any capture pass in flight: a pass still holding the old
    // pairings must not write a just-removed pairing or its links back.

    fun confirmBridgePairing(proposal: com.demeter.app.bridge.PairingProposal) {
        val app = getApplication<DemeterApp>()
        viewModelScope.launch {
            CapturePass.exclusive { BridgeInbox.confirmPairing(app, proposal) }
            CapturePass.run(app, "manual")
            captureChanged()
        }
    }

    fun unpairBridge(bridgeId: String) {
        val app = getApplication<DemeterApp>()
        viewModelScope.launch {
            CapturePass.exclusive { BridgeInbox.unpair(app, capture, bridgeId) }
            captureChanged()
        }
    }

    /**
     * Links (or re-links) a bridge window to [target]; a new account is made only if one is picked.
     * [seen] is the link the picker showed — null for a question not answered yet.
     */
    fun linkBridgeWindow(
        question: BridgeInbox.Unlinked,
        target: BridgeInbox.LinkTarget,
        seen: com.demeter.app.data.BridgeWindowLinkEntity?,
    ) {
        val app = getApplication<DemeterApp>()
        viewModelScope.launch {
            CapturePass.exclusive { BridgeInbox.link(app, capture, question, target, seen) }
            // The answered question goes now, not after the pass that fills its window in.
            captureChanged()
            CapturePass.run(app, "manual")
            captureChanged()
        }
    }

    /** "Don't track this" for a bridge window no account is linked to yet. */
    fun ignoreBridgeWindow(question: BridgeInbox.Unlinked) {
        val app = getApplication<DemeterApp>()
        viewModelScope.launch {
            CapturePass.exclusive { BridgeInbox.ignore(app, capture, question) }
            captureChanged()
        }
    }

    /** "Track it again": the window's question comes back from the current snapshot. */
    fun trackBridgeWindowAgain(windowKey: String) {
        val app = getApplication<DemeterApp>()
        viewModelScope.launch {
            CapturePass.exclusive { BridgeInbox.trackAgain(app, capture, windowKey) }
            captureChanged()
            CapturePass.run(app, "manual")
            captureChanged()
        }
    }

    /** Turns the Mac bridge off: unpairs every Mac, drops its questions and stops reading its file. */
    fun disableBridge() {
        val app = getApplication<DemeterApp>()
        viewModelScope.launch {
            CapturePass.exclusive {
                container.db.bridgeDao().pairingsOnce().forEach { BridgeInbox.unpair(app, capture, it.bridgeId) }
                capture.bridgeUnlinkedJson = null
                capture.bridgeIgnoredKeys = emptySet()
                capture.bridgeUri?.let { FolderGrants.release(app, it) }
                capture.bridgeUri = null
                container.db.inboxDao().clearLedger(BridgeInbox.SOURCE)
                // The last inbox off: the ledger key has nothing left to match.
                if (capture.screenshotTree == null) com.demeter.app.platform.capture.ScreenshotInbox.forgetLedgerKey()
            }
            CaptureJobs.schedule(app)
            captureChanged()
            repo.logEvent(null, null, "bridge_disabled", "Demeter stopped reading your Mac's numbers.")
        }
    }

    /** Runs a capture pass now and reports what it did in one plain sentence. */
    fun runCaptureNow(onDone: (String) -> Unit) {
        val app = getApplication<DemeterApp>()
        viewModelScope.launch {
            val summary = CapturePass.run(app, "manual")
            captureChanged()
            onDone(summary.describe() ?: "Nothing new.")
        }
    }

    /**
     * Screenshot imports since [sinceEpochSec] that Undo would still change, newest first,
     * each dated by when its numbers were read.
     */
    fun recentAutomaticUpdates(sinceEpochSec: Long): kotlinx.coroutines.flow.Flow<List<com.demeter.app.platform.capture.ImportUndo.Recent>> =
        kotlinx.coroutines.flow.combine(
            container.db.recentImportsDao().notUndoneSince(sinceEpochSec),
            container.db.evidenceDao().latestWindows(),
        ) { imports, latest ->
            val evidence = container.db.evidenceDao()
            val written = imports.flatMap { com.demeter.app.data.ImportEvidence.rowIds(it.evidenceRowIdsCsv) }
                .mapNotNull { evidence.byRowId(it) }
                .associateBy { it.rowId }
            com.demeter.app.platform.capture.ImportUndo.undoable(
                imports, written, latest.associateBy { it.windowId }, repo.latestWindowsOnce(),
            )
        }

    /**
     * The in-app Undo for an automatic update — the notification's Undo can be dismissed, or
     * never posted when notifications are off. Same path as the notification action.
     */
    fun undoAutomaticUpdate(importId: String) {
        viewModelScope.launch { ImportUndo.undo(getApplication(), importId) }
    }

    /** Applies a reviewed screenshot to [accountId], as confirmed evidence. */
    fun applyPending(
        pendingId: String,
        accountId: String,
        onDone: (com.demeter.app.data.DemeterRepository.ReviewOutcome) -> Unit = {},
    ) {
        viewModelScope.launch { finishReview(repo.applyReviewed(pendingId, accountId), onDone) }
    }

    /** Creates an account for [provider] from a reviewed screenshot, then applies it there. */
    fun applyPendingAsNewAccount(
        pendingId: String,
        provider: Provider,
        onDone: (com.demeter.app.data.DemeterRepository.ReviewOutcome) -> Unit = {},
    ) {
        viewModelScope.launch { finishReview(repo.applyReviewedAsNewAccount(pendingId, provider), onDone) }
    }

    private suspend fun finishReview(
        outcome: com.demeter.app.data.DemeterRepository.ReviewOutcome,
        onDone: (com.demeter.app.data.DemeterRepository.ReviewOutcome) -> Unit,
    ) {
        if (outcome is com.demeter.app.data.DemeterRepository.ReviewOutcome.Applied) {
            container.reconciler.reconcile("inbox")
            UsageWidget.refresh(getApplication())
        }
        clearReviewNotificationIfDone()
        onDone(outcome)
    }

    fun discardPending(pendingId: String) {
        viewModelScope.launch {
            repo.discardPending(pendingId)
            repo.logEvent(null, null, "import_discarded", "A screenshot waiting for a look was discarded.")
            clearReviewNotificationIfDone()
        }
    }

    /** "Needs a quick look" must not linger once nothing waits in Review. */
    private suspend fun clearReviewNotificationIfDone() {
        if (repo.dropResetPending() == 0) NotificationHelper.cancelNeedsReview(getApplication())
    }

    fun logPermissionResult(granted: Boolean) {
        // A refusal is an answer, so Today doesn't ask again. The bell still says when reminders can't appear.
        if (!granted) dismissReminderNudge()
        viewModelScope.launch {
            repo.logEvent(
                null, null, "notification_permission",
                if (granted) {
                    "Notifications were allowed."
                } else {
                    "Notifications were not allowed, so reminders can't appear. You can allow them in Android Settings."
                },
            )
        }
    }
}
