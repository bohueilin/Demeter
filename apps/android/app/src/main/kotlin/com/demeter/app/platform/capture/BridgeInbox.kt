package com.demeter.app.platform.capture

import android.net.Uri
import android.os.CancellationSignal
import android.provider.DocumentsContract
import com.demeter.app.DemeterApp
import com.demeter.app.bridge.BridgeProtocol
import com.demeter.app.bridge.BridgeWindow
import com.demeter.app.bridge.CollectorHealth
import com.demeter.app.bridge.OpenResult
import com.demeter.app.bridge.PairingProposal
import com.demeter.app.bridge.PinnedBridge
import com.demeter.app.data.BridgeDao
import com.demeter.app.data.BridgePairingEntity
import com.demeter.app.data.BridgeWindowLinkEntity
import com.demeter.app.data.InboxLedgerEntity
import com.demeter.app.platform.TimeFormat
import com.demeter.domain.model.CapacityState
import com.demeter.domain.model.ConfirmationState
import com.demeter.domain.model.MonitoredAccount
import com.demeter.domain.model.Provider
import com.demeter.domain.model.SourceType
import com.demeter.domain.model.UsageWindow
import com.demeter.domain.model.WindowKind
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Reads what a paired Mac bridge delivers into the one file or the folder the user chose: a pairing
 * proposal (trusted only after the user compares its code) and the latest signed snapshot. Each
 * accepted window becomes ordinary evidence (source "Your Mac") observed at the time the Mac
 * read it. Newer evidence of any kind — a manual entry, a screenshot — always wins.
 */
object BridgeInbox {

    const val SOURCE = "BRIDGE"

    /** The Mac helper's collector for Gemini models in Google's Antigravity CLI. */
    private const val ANTIGRAVITY = "antigravity"

    /** Starts a pairing's lastStatus when the latest snapshot was refused, so the screen can flag it. */
    const val IGNORED = "Last file ignored: "

    /** Unchanged values are re-recorded at most this often, to keep evidence age honest. */
    private val REFRESH_UNCHANGED_AFTER: Duration = Duration.ofMinutes(30)

    /** How long a pass waits for a cloud app, which may have to download the file first. */
    private const val READ_LIMIT_MS = 15_000L

    data class Result(
        val windowsUpdated: Int = 0,
        val pairingWaiting: Boolean = false,
        val rejected: String? = null,
        val unreadable: Boolean = false,
    ) {
        fun describe(): String? = when {
            unreadable -> "Demeter couldn't read your Mac's numbers. Check that this phone is online, then try again"
            pairingWaiting -> "Compare your Mac's code first: open Settings, then Automatic updates"
            rejected != null -> "The last file from your Mac couldn't be used"
            windowsUpdated > 0 -> "$windowsUpdated limit${if (windowsUpdated == 1) "" else "s"} updated from your Mac"
            else -> null
        }
    }

    /** A window the Mac [bridgeId] reported that Demeter couldn't link on its own; the Automatic updates page asks. */
    data class Unlinked(
        val windowKey: String,
        val provider: Provider,
        val label: String,
        val windowMinutes: Int?,
        val bridgeId: String,
    )

    /**
     * A place a bridge window can go: an account's existing window, a new window in it
     * ([windowId] null), or a new account ([accountId] null too). [description] completes "Link to …".
     */
    data class LinkTarget(val accountId: String?, val windowId: String?, val description: String)

    /** What the Mac left for this phone: its latest snapshot, not judged yet, and the pairing it offers. */
    private class Delivery(val snapshot: String?, val pairing: PairingProposal?)

    /** Null when nothing could be read, or a cloud app didn't answer in time. */
    private suspend fun fetch(app: DemeterApp, source: Uri): Delivery? {
        val signal = CancellationSignal()
        return try {
            // A call into another app can't be interrupted, only left behind: hence not a child of this wait.
            withTimeoutOrNull(READ_LIMIT_MS) { app.appScope.async { read(app, source, signal) }.await() }
        } finally {
            signal.cancel()
        }
    }

    private fun read(app: DemeterApp, source: Uri, signal: CancellationSignal): Delivery? {
        if (!DocumentsContract.isTreeUri(source)) {
            // Only a hint, for a cloud app that keeps an older copy.
            runCatching { app.contentResolver.refresh(source, null, signal) }
            return FolderGrants.readText(app, source, signal)?.let { Delivery(it, BridgeProtocol.pairingIn(it)) }
        }
        val children = FolderGrants.list(app, source) ?: return null
        fun text(name: String) = children.firstOrNull { it.name == name }?.let { FolderGrants.readText(app, it.uri, signal) }
        val snapshot = text(BridgeProtocol.SNAPSHOT_FILE)
        // The pairing file goes first: after the Mac is set up again, it is newer than the snapshot.
        val pairing = text(BridgeProtocol.PAIRING_FILE)?.let { BridgeProtocol.parsePairing(it).getOrNull() }
            ?: snapshot?.let(BridgeProtocol::pairingIn)
        return Delivery(snapshot, pairing)
    }

    /** A pairing whose key is not pinned yet — waiting for the person to compare the code. */
    suspend fun pendingProposal(app: DemeterApp, settings: CaptureSettings): PairingProposal? {
        val pairing = fetch(app, settings.bridgeUri ?: return null)?.pairing
        return pairing?.takeIf { isNew(it, app.container.db.bridgeDao().pairingsOnce()) }
    }

    /**
     * One key, one pairing: the same key under another bridge id (a copied pairing file) would
     * show the very code the user already trusts, so it is never offered.
     */
    fun isNew(proposal: PairingProposal, pairings: List<BridgePairingEntity>): Boolean = pairings.none { it.keyId == proposal.keyId }

    /** Whether [json] is the genuine snapshot accepted last, met again: nothing new, and nothing wrong. */
    fun isLastAccepted(json: String, pinned: List<PinnedBridge>, now: Instant): Boolean =
        BridgeProtocol.open(json, pinned.map { it.copy(lastSeq = it.lastSeq - 1) }, now) is OpenResult.Accepted

    /** Says so once no paired Mac has made a new file for over 24 hours: it may just be asleep before that. */
    fun quietLine(pairings: List<BridgePairingEntity>, now: Instant, zone: ZoneId = ZoneId.systemDefault()): String? {
        val last = Instant.ofEpochSecond(pairings.maxOfOrNull { it.lastIssuedAtEpochSec ?: it.pairedAtEpochSec } ?: return null)
        if (Duration.between(last, now) <= Duration.ofHours(24)) return null
        return "No new numbers from your Mac since ${TimeFormat.pastDay(last, now, zone)}."
    }

    suspend fun confirmPairing(app: DemeterApp, proposal: PairingProposal) {
        val dao = app.container.db.bridgeDao()
        val previous = dao.pairing(proposal.bridgeId)
        dao.upsertPairing(
            BridgePairingEntity(
                bridgeId = proposal.bridgeId,
                name = proposal.name,
                publicKeyB64 = proposal.publicKeyB64,
                keyId = proposal.keyId,
                pairedAtEpochSec = Instant.now().epochSecond,
                // A new key means a fresh bridge install: its sequence starts over.
                lastSeq = if (previous?.keyId == proposal.keyId) previous.lastSeq else 0L,
                lastIssuedAtEpochSec = null,
                lastCheckedAtEpochSec = null,
                lastStatus = null,
            ),
        )
        // The snapshot may already be waiting; let the next pass read it.
        app.container.db.inboxDao().clearLedger(SOURCE)
        app.container.repository.logEvent(
            null, null, "bridge_paired",
            "Paired with ${proposal.name} (code ${proposal.fingerprint}).",
        )
    }

    suspend fun unpair(app: DemeterApp, settings: CaptureSettings, bridgeId: String) {
        val dao = app.container.db.bridgeDao()
        val name = dao.pairing(bridgeId)?.name ?: "your Mac"
        dao.deletePairing(bridgeId)
        dao.deleteLinksFor(bridgeId)
        // Its open questions go too: no answer to them could be applied any more.
        settings.bridgeUnlinkedJson = encodeUnlinked(
            decodeUnlinked(settings.bridgeUnlinkedJson).filterNot { it.bridgeId == bridgeId },
        )
        // Pairing again means saying where each window goes, the skipped ones included.
        settings.bridgeIgnoredKeys = emptySet()
        app.container.repository.logEvent(null, null, "bridge_unpaired", "Unpaired from $name. Its limits keep their last numbers.")
    }

    /**
     * The user's answer for where [question]'s window goes — a first answer ([seen] null) or a
     * change of the link [seen] the picker showed. Does nothing if the Mac that reported it is no
     * longer paired, or the answer no longer applies ([answerApplies]).
     */
    suspend fun link(app: DemeterApp, settings: CaptureSettings, question: Unlinked, target: LinkTarget, seen: BridgeWindowLinkEntity?) {
        val dao = app.container.db.bridgeDao()
        val repo = app.container.repository
        val pairing = dao.pairing(question.bridgeId) ?: return
        // "Don't track this" was the answer that got there first.
        if (question.windowKey in settings.bridgeIgnoredKeys) return
        val offered = linkTargets(
            question, repo.accounts().first(), repo.latestWindowsOnce(), dao.linksOnce(),
            canAddAccount = repo.canAddAccount(question.provider),
        )
        if (!answerApplies(seen, dao.link(question.windowKey), target, offered)) return
        val accountId = target.accountId ?: repo.addAccount(question.provider, question.provider.displayLabel)
        saveLink(app, question, accountId, target.windowId)
        settings.bridgeUnlinkedJson = encodeUnlinked(
            decodeUnlinked(settings.bridgeUnlinkedJson).filterNot { it.windowKey == question.windowKey },
        )
        // Re-read the current snapshot so the newly linked window fills in right away. Its seq
        // was already accepted, so allow that one seq again — it is the same signed file, and
        // windows already applied are skipped as unchanged.
        dao.rewindSeq(pairing.bridgeId)
        app.container.db.inboxDao().clearLedger(SOURCE)
    }

    /**
     * "Don't track this": [question]'s window is skipped on every later snapshot until "Track it
     * again". Like an answer, only for a Mac still paired and a window nothing links yet.
     */
    suspend fun ignore(app: DemeterApp, settings: CaptureSettings, question: Unlinked) {
        val dao = app.container.db.bridgeDao()
        if (dao.pairing(question.bridgeId) == null || dao.link(question.windowKey) != null) return
        settings.bridgeIgnoredKeys = settings.bridgeIgnoredKeys + question.windowKey
        settings.bridgeUnlinkedJson = encodeUnlinked(
            decodeUnlinked(settings.bridgeUnlinkedJson).filterNot { it.windowKey == question.windowKey },
        )
        app.container.repository.logEvent(null, null, "bridge_ignored", "Your Mac's ${question.label} is no longer tracked.")
    }

    /** Undoes [ignore]: the current snapshot is read again so the window's question comes back now. */
    suspend fun trackAgain(app: DemeterApp, settings: CaptureSettings, windowKey: String) {
        if (windowKey !in settings.bridgeIgnoredKeys) return
        settings.bridgeIgnoredKeys = settings.bridgeIgnoredKeys - windowKey
        val dao = app.container.db.bridgeDao()
        // The file holds the snapshot accepted last; let that one seq be read again.
        dao.pairingsOnce().maxByOrNull { it.lastIssuedAtEpochSec ?: Long.MIN_VALUE }?.let { dao.rewindSeq(it.bridgeId) }
        app.container.db.inboxDao().clearLedger(SOURCE)
        val label = questionFor(windowKey, "")?.label ?: "limit"
        app.container.repository.logEvent(null, null, "bridge_tracked", "Your Mac's $label is tracked again.")
    }

    /**
     * Whether [w] is left out of a snapshot before anything is linked or asked: the user said
     * not to track it, or its reset had already passed when the Mac read it (a cached or
     * session-log reading) — that figure is an ended cycle's, and dated at its read time it
     * would stand as the window's current state, over a newer cycle's reset.
     */
    fun skipped(w: BridgeWindow, ignored: Set<String>, now: Instant): Boolean {
        if (w.windowKey in ignored) return true
        val reset = w.resetsAt ?: return false
        return !reset.isAfter(minOf(w.observedAt, now))
    }

    /**
     * What the Mac's collectors said, in one line. An "ok" with a detail (Codex read from its
     * session log because the app-server failed) says so, rather than a bare "OK" beside the error.
     */
    fun collectorStatus(collectors: List<CollectorHealth>): String? = collectors.joinToString(" · ") { c ->
        when {
            c.status == "ok" && c.detail == null -> "${collectorName(c.id)} OK"
            else -> "${collectorName(c.id)}: ${c.detail ?: c.status}"
        }
    }.ifBlank { null }

    /**
     * Whether an answer still applies: the window's link is still the one the question was asked
     * about ([seen]; null for a first answer), and [target] is still offered (another bridge
     * window may have taken that window, or the account limit been reached). A second answer to
     * a question already answered — a tap while the first was being saved — changes nothing.
     */
    fun answerApplies(seen: BridgeWindowLinkEntity?, current: BridgeWindowLinkEntity?, target: LinkTarget, offered: List<LinkTarget>): Boolean =
        current == seen && offered.any { it.accountId == target.accountId && it.windowId == target.windowId }

    suspend fun scan(app: DemeterApp, settings: CaptureSettings): Result {
        val source = settings.bridgeUri ?: return Result()
        if (!FolderGrants.isGranted(app, source)) return Result(unreadable = true)
        val delivery = fetch(app, source) ?: return Result(unreadable = true)
        val dao = app.container.db.bridgeDao()
        val inbox = app.container.db.inboxDao()
        val pairings = dao.pairingsOnce()
        // Until the user has compared the code there is no key to trust, and snapshots
        // signed by the new key would only produce rejection noise.
        if (delivery.pairing?.let { isNew(it, pairings) } == true) return Result(pairingWaiting = true)
        val json = delivery.snapshot
        if (json == null || pairings.isEmpty()) return Result()
        // The ledger holds the content refused last, so the same refusal is reported only once.
        // Content, not the modified time: a cloud app may change that, or never set it.
        val contentKey = ScreenshotInbox.ledgerKey(json)
        if (inbox.ledgerEntry(SOURCE, contentKey) != null) return Result()
        val now = Instant.now()

        val pinned = pairings.map { PinnedBridge(it.bridgeId, it.keyId, it.publicKeyB64, it.lastSeq) }
        return when (val opened = BridgeProtocol.open(json, pinned, now)) {
            is OpenResult.Rejected -> {
                if (isLastAccepted(json, pinned, now)) return Result()
                inbox.clearLedger(SOURCE)
                inbox.upsertLedger(InboxLedgerEntity(SOURCE, contentKey, 0, now.epochSecond, "REJECTED", importId = null))
                dao.recordRejected(now.epochSecond, IGNORED + opened.reason)
                app.container.repository.logEvent(null, null, "bridge_rejected", "A file from your Mac was ignored: ${opened.reason}")
                Result(rejected = opened.reason)
            }
            is OpenResult.Accepted -> {
                val snapshot = opened.snapshot
                val pairing = pairings.first { it.bridgeId == snapshot.bridgeId }
                for (dropped in dropDuplicateLinks(dao)) {
                    app.container.repository.logEvent(
                        dropped.accountId, dropped.windowId, "bridge_unlinked",
                        "Your Mac's ${questionFor(dropped)?.label ?: "limit"} no longer updates ${dropped.label}; " +
                            "another of its limits does.",
                    )
                }
                // Two windows of one provider and length (Claude's all-models and Fable weeks)
                // could each pass for the account's window of that length: neither is placed alone.
                val perKind = snapshot.windows.groupingBy { it.provider to kindFor(it.windowMinutes) }.eachCount()
                var updated = 0
                val unlinked = mutableListOf<Unlinked>()
                val ignored = settings.bridgeIgnoredKeys
                for (w in snapshot.windows) {
                    if (skipped(w, ignored, now)) continue
                    val ambiguous = perKind.getValue(w.provider to kindFor(w.windowMinutes)) > 1
                    when (val outcome = applyWindow(app, pairing, w, readAt(w.observedAt, snapshot.issuedAt, now), ambiguous)) {
                        is WindowOutcome.Written -> updated++
                        is WindowOutcome.NeedsLink -> unlinked += outcome.unlinked
                        WindowOutcome.Skipped -> Unit
                    }
                }
                dao.recordAccepted(
                    bridgeId = pairing.bridgeId,
                    keyId = pairing.keyId,
                    seq = snapshot.seq,
                    // A Mac clock running ahead (up to the 24 hours open() allows) must not keep
                    // "last snapshot just now" showing long after the Mac stopped sending.
                    issuedAt = minOf(snapshot.issuedAt, now).epochSecond,
                    checkedAt = now.epochSecond,
                    status = collectorStatus(snapshot.collectors),
                )
                settings.bridgeUnlinkedJson = encodeUnlinked(unlinked)
                inbox.clearLedger(SOURCE)
                Result(windowsUpdated = updated)
            }
        }
    }

    /**
     * When the Mac read a number, by this phone's clock. A file from the future shows how far the
     * Mac's clock runs ahead; undated, an old reading sent again would beat a newer one made here.
     */
    fun readAt(observedAt: Instant, issuedAt: Instant, now: Instant): Instant {
        val ahead = Duration.between(now, issuedAt).coerceAtLeast(Duration.ZERO)
        return minOf(observedAt - ahead, now)
    }

    private sealed interface WindowOutcome {
        data object Written : WindowOutcome
        data object Skipped : WindowOutcome
        data class NeedsLink(val unlinked: Unlinked) : WindowOutcome
    }

    private suspend fun applyWindow(
        app: DemeterApp,
        pairing: BridgePairingEntity,
        w: BridgeWindow,
        observedAt: Instant,
        ambiguous: Boolean,
    ): WindowOutcome {
        val dao = app.container.db.bridgeDao()
        val repo = app.container.repository
        val kind = kindFor(w.windowMinutes)
        val question = Unlinked(
            w.windowKey, w.provider, labelFor(w.collector, w.provider, w.limitId, w.windowMinutes),
            w.windowMinutes, pairing.bridgeId,
        )
        val link = linkFedBy(dao, w.windowKey, pairing.bridgeId) ?: autoLink(app, question, ambiguous)
            ?: return WindowOutcome.NeedsLink(question)

        val latest = repo.latestForWindow(link.windowId)
        // The user removed this window: stop feeding it rather than resurrecting it.
        if (latest == null && repo.windowWasRemoved(link.windowId)) return WindowOutcome.Skipped
        val capacity = when (val used = w.usedPercent) {
            null -> CapacityState.UnknownLimit()
            else -> if (used >= 100.0) CapacityState.Exhausted else CapacityState.Known((100.0 - used).roundToInt().coerceIn(0, 100))
        }
        if (latest != null) {
            if (latest.observedAt.isAfter(observedAt)) return WindowOutcome.Skipped
            val unchanged = latest.capacity == capacity && latest.resetAt == w.resetsAt
            if (unchanged && Duration.between(latest.observedAt, observedAt) < REFRESH_UNCHANGED_AFTER) {
                return WindowOutcome.Skipped
            }
        }
        repo.recordEvidence(
            accountId = link.accountId,
            windowId = link.windowId,
            label = latest?.label ?: link.label,
            kind = kind,
            capacity = capacity,
            resetAt = w.resetsAt,
            duration = w.windowMinutes?.let { Duration.ofMinutes(it.toLong()) },
            source = SourceType.BRIDGE,
            note = "From ${pairing.name} · ${w.feed}",
            observedAt = observedAt,
            confirmation = ConfirmationState.UNREVIEWED,
            quiet = latest != null && latest.capacity == capacity && latest.resetAt == w.resetsAt,
        )
        return WindowOutcome.Written
    }

    /**
     * The link for [windowKey], owned by [bridgeId], whose verified snapshot reports it. A link
     * follows the Mac that feeds it — a reinstalled or new Mac paired beside the old one too —
     * so "Change" re-reads that Mac's snapshot, and unpairing the old one leaves the link alone.
     */
    suspend fun linkFedBy(dao: BridgeDao, windowKey: String, bridgeId: String): BridgeWindowLinkEntity? {
        val link = dao.link(windowKey) ?: return null
        if (link.bridgeId == bridgeId) return link
        return link.copy(bridgeId = bridgeId).also { dao.upsertLink(it) }
    }

    /**
     * Older versions could point two bridge windows at one window, which then flipped between
     * their figures on every snapshot. Keeps the earliest link to each window — in a tie, the one
     * the window is named after — and deletes and returns the rest, so their windows are asked
     * about again.
     */
    suspend fun dropDuplicateLinks(dao: BridgeDao): List<BridgeWindowLinkEntity> {
        val keepFirst = compareBy<BridgeWindowLinkEntity>({ it.linkedAtEpochSec }, { questionFor(it)?.label != it.label }, { it.windowKey })
        val dropped = dao.linksOnce().groupBy { it.windowId }.values.flatMap { it.sortedWith(keepFirst).drop(1) }
        dropped.forEach { dao.deleteLink(it.windowKey) }
        return dropped
    }

    private suspend fun autoLink(app: DemeterApp, question: Unlinked, ambiguous: Boolean): BridgeWindowLinkEntity? {
        val repo = app.container.repository
        val target = autoTarget(
            question, ambiguous, repo.accounts().first(), repo.latestWindowsOnce(),
            app.container.db.bridgeDao().linksOnce(),
        ) ?: return null
        return target.accountId?.let { saveLink(app, question, it, target.windowId) }
    }

    /** Saves that [question]'s window feeds [windowId] of [accountId], or a new window there when null. */
    private suspend fun saveLink(app: DemeterApp, question: Unlinked, accountId: String, windowId: String?): BridgeWindowLinkEntity {
        val repo = app.container.repository
        val link = BridgeWindowLinkEntity(
            windowKey = question.windowKey,
            bridgeId = question.bridgeId,
            accountId = accountId,
            windowId = windowId ?: UUID.randomUUID().toString(),
            label = windowId?.let { repo.latestForWindow(it)?.label } ?: question.label,
            linkedAtEpochSec = Instant.now().epochSecond,
        )
        app.container.db.bridgeDao().upsertLink(link)
        val nickname = app.container.db.accountDao().account(accountId)?.nickname ?: "this account"
        repo.logEvent(accountId, link.windowId, "bridge_linked", "Your Mac now updates ${link.label} on $nickname.")
        return link
    }

    /**
     * Where a bridge window goes without asking, or null when the user should choose. Only when
     * the provider has one account and that account has no window of this length but those other
     * bridge windows feed (a new one is made), or exactly one. [ambiguous]: the snapshot holds
     * another window of the same provider and length, so either could be the one meant.
     */
    fun autoTarget(
        question: Unlinked,
        ambiguous: Boolean,
        accounts: List<MonitoredAccount>,
        windows: List<UsageWindow>,
        links: List<BridgeWindowLinkEntity>,
    ): LinkTarget? {
        val account = accounts.filter { it.provider == question.provider }.singleOrNull() ?: return null
        val sameKind = windows.filter { it.accountId == account.id && it.kind == kindFor(question.windowMinutes) }
        val fedByOthers = links.filter { it.windowKey != question.windowKey }.map { it.windowId }.toSet()
        fun on(w: UsageWindow) = LinkTarget(account.id, w.id, "${w.label} on ${account.nickname}")
        // A name match settles it even between two weekly limits: Claude's "Fable" week belongs to
        // "Fable only", its all-models week to "All models".
        val name = distinctiveName(question.windowKey)
        if (name != null) {
            val named = sameKind.filter { it.label.contains(name, ignoreCase = true) }
            named.singleOrNull()?.takeIf { it.id !in fedByOthers }?.let { return on(it) }
        }
        // Antigravity's quota is not the Gemini app's: it never takes over a window it isn't named
        // after, and gets its own instead.
        if (isAntigravity(question.windowKey)) {
            return LinkTarget(account.id, null, "a new limit on ${account.nickname}")
        }
        // None here it could be: nothing to ask, whatever else the Mac reports.
        if (sameKind.all { it.id in fedByOthers }) return LinkTarget(account.id, null, "a new limit on ${account.nickname}")
        if (ambiguous) return null
        // "Custom" is every unusual length: a 24-hour limit is not the 3-hour one.
        val only = sameKind.singleOrNull()?.takeIf { it.kind != WindowKind.CUSTOM } ?: return null
        return on(only)
    }

    private fun isAntigravity(windowKey: String) = windowKey.split('/').getOrNull(1) == ANTIGRAVITY

    /** The words that single this window out among others of its length; null when it has none. */
    private fun distinctiveName(windowKey: String): String? {
        val parts = windowKey.split('/')
        if (parts.size < 4) return null
        return when (parts[1]) {
            ANTIGRAVITY -> "Antigravity"
            // Older helpers called the all-models week just "weekly".
            "claude" -> parts[2].takeUnless { it in setOf("weekly", "session", "five_hour", "seven_day", "default") }
            else -> null
        }
    }

    /**
     * Every place the user may put [question]'s window: each window of the same length that no
     * other bridge window feeds, a new window in each of the provider's accounts, and a new
     * account while [canAddAccount].
     */
    fun linkTargets(
        question: Unlinked,
        accounts: List<MonitoredAccount>,
        windows: List<UsageWindow>,
        links: List<BridgeWindowLinkEntity>,
        canAddAccount: Boolean,
    ): List<LinkTarget> {
        val kind = kindFor(question.windowMinutes)
        val fedByOthers = links.filter { it.windowKey != question.windowKey }.map { it.windowId }.toSet()
        val inAccounts = accounts.filter { it.provider == question.provider }.flatMap { account ->
            windows.filter { it.accountId == account.id && it.kind == kind && it.id !in fedByOthers }
                .map { LinkTarget(account.id, it.id, "${it.label} on ${account.nickname}") } +
                LinkTarget(account.id, null, "a new limit on ${account.nickname}")
        }
        val newAccount = LinkTarget(null, null, "a new ${question.provider.displayLabel} account")
        return if (canAddAccount) inAccounts + newAccount else inAccounts
    }

    /** Asks again where an existing link's window goes; null for a key this version can't read. */
    fun questionFor(link: BridgeWindowLinkEntity): Unlinked? = questionFor(link.windowKey, link.bridgeId)

    /** [windowKey] read back into the question it was asked as; null for a key this version can't read. */
    fun questionFor(windowKey: String, bridgeId: String): Unlinked? {
        // The key is "<provider>/<collector family>/<limit id>/<minutes or none>" (BridgeWindow.windowKey).
        val parts = windowKey.split('/')
        if (parts.size < 4) return null
        val provider = Provider.entries.firstOrNull { it.name == parts.first() } ?: return null
        val minutes = parts.last().toIntOrNull()
        val limitId = parts.subList(2, parts.size - 1).joinToString("/")
        return Unlinked(windowKey, provider, labelFor(parts[1], provider, limitId, minutes), minutes, bridgeId)
    }

    private fun kindFor(minutes: Int?): WindowKind = when (minutes) {
        null -> WindowKind.CUSTOM
        in 240..360 -> WindowKind.SESSION
        in 10_000..10_200 -> WindowKind.WEEKLY
        in 40_000..46_000 -> WindowKind.MONTHLY
        else -> WindowKind.CUSTOM
    }

    private fun labelFor(collector: String, provider: Provider, limitId: String, minutes: Int?): String {
        val product = when (collector) {
            "codex", "codex-rollout" -> "Codex"
            "claude" -> "Claude"
            ANTIGRAVITY -> "Antigravity"
            else -> provider.displayLabel
        }
        val span = when (kindFor(minutes)) {
            WindowKind.SESSION -> "5-hour"
            WindowKind.WEEKLY -> "weekly"
            WindowKind.MONTHLY -> "monthly"
            else -> minutes?.let { if (it % 60 == 0) "${it / 60}-hour" else "$it-minute" } ?: "limit"
        }
        val bucket = limitId.takeUnless { it == "default" || it == "codex" || collector == ANTIGRAVITY }?.let { " ($it)" }.orEmpty()
        return "$product $span$bucket"
    }

    private fun collectorName(id: String): String = when (id) {
        "codex", "codex-rollout" -> "Codex"
        "claude" -> "Claude"
        ANTIGRAVITY -> "Antigravity"
        else -> id
    }

    // ---- persistence of unlinked windows (tiny JSON in prefs) ----

    fun encodeUnlinked(list: List<Unlinked>): String = JSONArray().also { arr ->
        list.forEach {
            arr.put(
                JSONObject().put("key", it.windowKey).put("provider", it.provider.name).put("label", it.label)
                    .put("minutes", it.windowMinutes ?: JSONObject.NULL).put("bridge", it.bridgeId),
            )
        }
    }.toString()

    fun decodeUnlinked(json: String?): List<Unlinked> = runCatching {
        val arr = JSONArray(json ?: return emptyList())
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.getJSONObject(i)
            val provider = runCatching { Provider.valueOf(o.getString("provider")) }.getOrNull() ?: return@mapNotNull null
            // A question saved before it named its Mac can't be answered; the next snapshot asks again.
            val bridgeId = o.optString("bridge").ifEmpty { return@mapNotNull null }
            Unlinked(o.getString("key"), provider, o.getString("label"), if (o.isNull("minutes")) null else o.optInt("minutes"), bridgeId)
        }
    }.getOrDefault(emptyList())
}
