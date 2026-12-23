package com.demeter.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.demeter.app.DemeterApp
import com.demeter.app.data.SampleData
import com.demeter.app.platform.capture.BridgeInbox
import com.demeter.app.platform.capture.CaptureJobs
import com.demeter.app.platform.capture.CapturePass
import com.demeter.app.platform.capture.CaptureSettings
import com.demeter.app.platform.capture.FolderGrants
import com.demeter.app.platform.widget.UsageWidget
import com.demeter.app.platform.EmailComposer
import com.demeter.app.platform.NotificationHelper
import com.demeter.app.platform.TimeFormat
import com.demeter.domain.model.CapacityState
import com.demeter.domain.model.Provider
import com.demeter.domain.model.SourceType
import com.demeter.domain.model.WindowKind
import com.demeter.domain.reminder.EvidencePolicy
import com.demeter.domain.reminder.ReminderRule
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Duration
import java.time.Instant

/** Outcome of running OCR on a picked screenshot. */
sealed interface ScreenshotResult {
    /** A multi-window usage screen (e.g. Claude's Usage page) — every detected window. */
    data class Multi(val windows: List<com.demeter.app.data.UsageScreenParser.ParsedWindow>) : ScreenshotResult
    /** A single-window screen or free text — hand off to the paste-assist parser. */
    data class Single(val text: String) : ScreenshotResult
    /** The image could not be decoded or held no readable text. */
    data object Failed : ScreenshotResult
}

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
                appendLine("Demeter — usage summary")
                appendLine(TimeFormat.resetLabel(now))
                appendLine()
                if (accountRows.isEmpty()) appendLine("No accounts yet.")
                accountRows.forEach { a ->
                    val providerLabel = runCatching { Provider.valueOf(a.provider).displayLabel }
                        .getOrDefault(a.provider)
                    appendLine("$providerLabel — ${a.nickname}")
                    val mine = com.demeter.app.ui.screens.upcoming(latest.filter { it.accountId == a.id }, now)
                    if (mine.isEmpty()) appendLine("  (no upcoming reset known)")
                    mine.forEach { w ->
                        val capacity = when (val c = w.capacity) {
                            is CapacityState.Known -> "${c.remainingPercent}% left"
                            is CapacityState.Exhausted -> "used up"
                            is CapacityState.UnknownLimit -> "remaining not shown"
                        }
                        // A reset the screen gave only by day is named by day, never counted to a midnight.
                        val reset = w.resetAt?.let {
                            "resets ${TimeFormat.parsedResetLabel(it, w.resetTimeShown)} " +
                                "(${TimeFormat.untilReset(it, w.resetTimeShown, now)})"
                        } ?: "no reset time recorded"
                        appendLine("  • ${w.label}: $capacity — $reset")
                        appendLine("      updated ${TimeFormat.agoPhrase(w.observedAt, now)}")
                    }
                    appendLine()
                }
                appendLine("Figures are your own recorded evidence, not provider-authoritative numbers.")
            }
            onReady("Demeter usage summary", text)
        }
    }

    /** Privacy mode: blocks screenshots and hides content in the app switcher (FLAG_SECURE). */
    val privacySecure = androidx.compose.runtime.mutableStateOf(prefs.getBoolean("privacy_secure", false))

    fun setPrivacySecure(enabled: Boolean) {
        prefs.edit().putBoolean("privacy_secure", enabled).apply()
        privacySecure.value = enabled
        viewModelScope.launch {
            repo.logEvent(
                null, null, "privacy_mode",
                if (enabled) "Privacy mode on: app content hidden in screenshots and the app switcher." else "Privacy mode off.",
            )
        }
    }

    fun addAccount(provider: Provider, nickname: String, onResult: (String?) -> Unit) {
        viewModelScope.launch {
            if (!repo.canAddAccount(provider)) {
                onResult(null)
            } else {
                onResult(repo.addAccount(provider, nickname))
            }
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
        note: String?,
        // False keeps a date-only reset ("resets on October 31") date-only when it is re-saved.
        resetTimeShown: Boolean = true,
        onDone: () -> Unit = {},
    ) {
        viewModelScope.launch {
            repo.recordEvidence(
                accountId, windowId, label, kind, capacity, resetAt, duration, source, note,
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
     * is created with the editor's defaults when none exists.
     */
    fun toggleQuickLead(accountId: String, windowId: String, leadMinutes: Int) {
        viewModelScope.launch {
            quickLeadMutex.withLock {
                val base = repo.ruleForWindow(windowId) ?: ReminderRule(
                    id = java.util.UUID.randomUUID().toString(),
                    accountId = accountId,
                    windowId = windowId,
                    leadMinutes = emptyList(),
                    evidencePolicy = EvidencePolicy.LAST_KNOWN,
                    remindWhenUnknown = false,
                    minRemainingPercent = 10,
                    quietStartMinuteOfDay = null,
                    quietEndMinuteOfDay = null,
                    enabled = true,
                )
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

    fun deleteAccount(accountId: String, onDone: () -> Unit = {}) {
        viewModelScope.launch {
            // A pass in flight would write the account's bridge links and evidence back.
            val importIds = CapturePass.exclusive { repo.deleteAccount(accountId) }
            // Their Undo notifications show the account's name and figures: they go too.
            NotificationHelper.cancelImports(getApplication(), importIds)
            NotificationHelper.cancelReminders(getApplication(), accountId)
            container.reconciler.reconcile("account_deleted")
            UsageWidget.refresh(getApplication())
            onDone()
        }
    }

    fun seedSamples(onDone: () -> Unit = {}) {
        viewModelScope.launch {
            SampleData.seed(container.db)
            UsageWidget.refresh(getApplication())
            onDone()
        }
    }

    fun testNotification() {
        NotificationHelper.postTest(getApplication())
    }

    // ---- On-device screenshot OCR (no network, image never stored) ----

    /** Text recognized from a shared screenshot, awaiting the Import screen. */
    val pendingImport = androidx.compose.runtime.mutableStateOf<String?>(null)

    /** Monotonic token: a newer share or an explicit clear invalidates any in-flight OCR write. */
    private var importGeneration = 0L

    /** Windows detected from a screenshot, staged for the multi-window import preview. */
    var pendingWindows: List<com.demeter.app.data.UsageScreenParser.ParsedWindow> = emptyList()
        private set
    var pendingWindowsAccountId: String? = null
        private set

    /**
     * Runs on-device OCR on a user-picked screenshot. If the image is a multi-window usage
     * screen (e.g. Claude's Usage page) it returns every detected window; otherwise it returns
     * the flat recognized text for the single-window paste-assist. On-device; image never stored.
     */
    fun readScreenshot(uri: android.net.Uri, onResult: (ScreenshotResult) -> Unit) {
        viewModelScope.launch {
            val lines = runCatching {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    com.demeter.app.platform.OcrReader.readLines(getApplication(), uri)
                }
            }.getOrNull()
            if (lines == null) {
                onResult(ScreenshotResult.Failed)
                return@launch
            }
            val windows = com.demeter.app.data.UsageScreenParser.parse(lines)
            if (windows.size >= 2) {
                onResult(ScreenshotResult.Multi(windows))
            } else {
                val text = lines.sortedWith(compareBy({ it.cy }, { it.cx }))
                    .joinToString("\n") { it.text }
                    .takeIf { it.isNotBlank() }
                onResult(if (text == null) ScreenshotResult.Failed else ScreenshotResult.Single(text))
            }
        }
    }

    fun stagePendingWindows(accountId: String, windows: List<com.demeter.app.data.UsageScreenParser.ParsedWindow>) {
        pendingWindowsAccountId = accountId
        pendingWindows = windows
    }

    /**
     * Records evidence for each detected window. If a window with the same label already exists
     * on the account, it is updated (new append-only snapshot) instead of duplicated.
     */
    fun saveDetectedWindows(
        accountId: String,
        windows: List<com.demeter.app.data.UsageScreenParser.ParsedWindow>,
        onDone: () -> Unit = {},
    ) {
        viewModelScope.launch {
            val existing = repo.latestWindowsOnce().filter { it.accountId == accountId }
            windows.forEach { w ->
                val match = existing.firstOrNull { it.label.equals(w.label, ignoreCase = true) }
                val capacity = when {
                    w.exhausted -> CapacityState.Exhausted
                    w.remainingPercent != null -> CapacityState.Known(w.remainingPercent)
                    else -> CapacityState.UnknownLimit()
                }
                repo.recordEvidence(
                    accountId = accountId,
                    windowId = match?.id,
                    label = w.label,
                    kind = w.kind,
                    capacity = capacity,
                    resetAt = w.resetAt,
                    duration = w.kind.defaultDuration,
                    source = SourceType.SCREENSHOT,
                    note = "Imported from screenshot",
                    // "Resets on October 31" gave no time: reminders must not claim midnight.
                    resetTimeShown = w.resetTimeShown,
                )
            }
            container.reconciler.reconcile("evidence_change")
            UsageWidget.refresh(getApplication())
            pendingWindows = emptyList()
            pendingWindowsAccountId = null
            onDone()
        }
    }

    /** Share-sheet entry: OCR a shared screenshot, then hand off to the Import screen. */
    fun ingestSharedImage(uri: android.net.Uri, onReady: () -> Unit) {
        val generation = ++importGeneration
        viewModelScope.launch {
            val text = runCatching {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    com.demeter.app.platform.OcrReader.readText(getApplication(), uri)
                }
            }.getOrNull().orEmpty()
            // Drop the result if a newer share (or a clear) superseded this read —
            // otherwise a slow OCR could attach screenshot A's numbers to share B.
            if (generation == importGeneration) pendingImport.value = text
            onReady()
        }
    }

    fun clearPendingImport() {
        importGeneration++
        pendingImport.value = null
    }

    /** Exports all local data as JSON text through the system share sheet. No secrets exist to leak. */
    fun exportData(onReady: (String) -> Unit) {
        viewModelScope.launch {
            val json = org.json.JSONObject().apply {
                put("app", "Demeter — AI Usage Monitor")
                put("exportedAt", Instant.now().toString())
                put("note", "All values are user-entered evidence, not provider-authoritative numbers.")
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
            repo.logEvent(null, null, "export", "Data exported as JSON through the share sheet.")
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
                prefs.edit().remove(EmailComposer.PREF_EMAIL).apply()
                // Capture settings and folder grants go too: nothing keeps watching after a wipe.
                capture.screenshotTree?.let { FolderGrants.release(getApplication(), it) }
                capture.bridgeTree?.let { FolderGrants.release(getApplication(), it) }
                capture.clear()
                CaptureJobs.schedule(getApplication())
                // Posted notifications show nicknames and figures (and offer an Undo for data
                // that no longer exists), so they go with everything else.
                androidx.core.app.NotificationManagerCompat.from(getApplication()).cancelAll()
            }
            captureChanged()
            UsageWidget.refresh(getApplication())
            repo.logEvent(null, null, "deleted_all", "All local data was deleted at the user's request.")
            onDone()
        }
    }

    // ---- automatic capture ----

    val capture = CaptureSettings(app)

    /** Bumped whenever capture settings change, so screens re-read the (unobservable) prefs. */
    val captureVersion = androidx.compose.runtime.mutableIntStateOf(0)

    private fun captureChanged() {
        captureVersion.intValue++
    }

    /** Turns the Screenshot Inbox on for [treeUri]; only screenshots taken from now on count. */
    fun enableScreenshotInbox(treeUri: android.net.Uri, onResult: (Boolean) -> Unit) {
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
                "Screenshot Inbox on for ${FolderGrants.displayPath(treeUri)}. New usage screenshots update Demeter by themselves.",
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
                if (capture.bridgeTree == null) com.demeter.app.platform.capture.ScreenshotInbox.forgetLedgerKey()
            }
            CaptureJobs.schedule(app)
            captureChanged()
            repo.logEvent(null, null, "capture_disabled", "Screenshot Inbox turned off.")
        }
    }

    fun setAutoApply(enabled: Boolean) {
        capture.autoApply = enabled
        captureChanged()
    }

    fun dismissCaptureNudge() {
        capture.captureNudgeDismissed = true
        captureChanged()
    }

    /** Only affects windows tracked from now on; existing rules are never touched. */
    fun setAutoReminders(enabled: Boolean) {
        capture.autoReminders = enabled
        captureChanged()
    }


    // ---- Mac bridge ----

    fun chooseBridgeFolder(treeUri: android.net.Uri) {
        val app = getApplication<DemeterApp>()
        if (!FolderGrants.persist(app, treeUri)) return
        capture.bridgeTree?.takeIf { it != treeUri }?.let { FolderGrants.release(app, it) }
        capture.bridgeTree = treeUri
        CaptureJobs.schedule(app)
        captureChanged()
        viewModelScope.launch {
            repo.logEvent(null, null, "bridge_folder", "Watching ${FolderGrants.displayPath(treeUri)} for your Mac's snapshots.")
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

    /** Turns the Mac bridge off: unpairs every Mac, drops its questions and stops watching the folder. */
    fun disableBridge() {
        val app = getApplication<DemeterApp>()
        viewModelScope.launch {
            CapturePass.exclusive {
                container.db.bridgeDao().pairingsOnce().forEach { BridgeInbox.unpair(app, capture, it.bridgeId) }
                capture.bridgeUnlinkedJson = null
                capture.bridgeIgnoredKeys = emptySet()
                capture.bridgeTree?.let { FolderGrants.release(app, it) }
                capture.bridgeTree = null
                container.db.inboxDao().clearLedger(BridgeInbox.SOURCE)
                // The last inbox off: the ledger key has nothing left to match.
                if (capture.screenshotTree == null) com.demeter.app.platform.capture.ScreenshotInbox.forgetLedgerKey()
            }
            CaptureJobs.schedule(app)
            captureChanged()
            repo.logEvent(null, null, "bridge_disabled", "Stopped watching for your Mac.")
        }
    }

    /** Runs a capture pass now and reports what it did in one plain sentence. */
    fun runCaptureNow(onDone: (String) -> Unit) {
        val app = getApplication<DemeterApp>()
        viewModelScope.launch {
            val summary = CapturePass.run(app, "manual")
            captureChanged()
            onDone(summary.describe() ?: "Checked — nothing new.")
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
        viewModelScope.launch { com.demeter.app.platform.capture.ImportUndo.undo(getApplication(), importId) }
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
            repo.logEvent(null, null, "import_discarded", "A screenshot waiting in Review was discarded.")
            clearReviewNotificationIfDone()
        }
    }

    /** "Needs a quick look" must not linger once nothing waits in Review. */
    private suspend fun clearReviewNotificationIfDone() {
        if (container.db.inboxDao().pendingCount() == 0) NotificationHelper.cancelNeedsReview(getApplication())
    }

    fun logPermissionResult(granted: Boolean) {
        viewModelScope.launch {
            repo.logEvent(
                null, null, "notification_permission",
                if (granted) {
                    "Notification permission granted."
                } else {
                    "Notification permission denied. Reminders and update notices can't appear until it is allowed in Settings."
                },
            )
        }
    }
}
