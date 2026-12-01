package com.demeter.app.platform.capture

import com.demeter.app.DemeterApp
import com.demeter.app.bridge.BridgeProtocol
import com.demeter.app.bridge.BridgeWindow
import com.demeter.app.bridge.OpenResult
import com.demeter.app.bridge.PairingProposal
import com.demeter.app.bridge.PinnedBridge
import com.demeter.app.data.BridgePairingEntity
import com.demeter.app.data.BridgeWindowLinkEntity
import com.demeter.app.data.InboxLedgerEntity
import com.demeter.domain.model.CapacityState
import com.demeter.domain.model.ConfirmationState
import com.demeter.domain.model.Provider
import com.demeter.domain.model.SourceType
import com.demeter.domain.model.WindowKind
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Reads what a paired Mac bridge delivers into the granted bridge folder: a pairing proposal
 * (trusted only after the user compares fingerprints) and the latest signed snapshot. Each
 * accepted window becomes ordinary evidence (source "Your Mac") observed at the time the Mac
 * read it. Newer evidence of any kind — a manual entry, a screenshot — always wins.
 */
object BridgeInbox {

    const val SOURCE = "BRIDGE"

    /** Unchanged values are re-recorded at most this often, to keep evidence age honest. */
    private val REFRESH_UNCHANGED_AFTER: Duration = Duration.ofMinutes(30)

    data class Result(
        val windowsUpdated: Int = 0,
        val pairingWaiting: Boolean = false,
        val rejected: String? = null,
        val grantLost: Boolean = false,
    ) {
        fun describe(): String? = when {
            grantLost -> "Bridge folder access was lost"
            rejected != null -> "A snapshot from your Mac was ignored"
            windowsUpdated > 0 -> "$windowsUpdated window${if (windowsUpdated == 1) "" else "s"} updated from your Mac"
            else -> null
        }
    }

    /** A bridge window Demeter couldn't link on its own; the Automatic capture screen asks. */
    data class Unlinked(val windowKey: String, val provider: Provider, val label: String, val windowMinutes: Int?)

    /** A pairing file in the folder whose key is not pinned yet — waiting for the fingerprint check. */
    suspend fun pendingProposal(app: DemeterApp, settings: CaptureSettings): PairingProposal? {
        val tree = settings.bridgeTree ?: return null
        return proposalIn(app, FolderGrants.list(app, tree) ?: return null)
    }

    private suspend fun proposalIn(app: DemeterApp, children: List<FolderGrants.Child>): PairingProposal? {
        val file = children.firstOrNull { it.name == BridgeProtocol.PAIRING_FILE } ?: return null
        val proposal = FolderGrants.readText(app, file.uri)?.let { BridgeProtocol.parsePairing(it).getOrNull() } ?: return null
        val pinned = app.container.db.bridgeDao().pairingsOnce()
        return proposal.takeIf { p -> pinned.none { it.bridgeId == p.bridgeId && it.keyId == p.keyId } }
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
            "Paired with ${proposal.name} (fingerprint ${proposal.fingerprint}).",
        )
    }

    suspend fun unpair(app: DemeterApp, bridgeId: String) {
        val dao = app.container.db.bridgeDao()
        val name = dao.pairing(bridgeId)?.name ?: "your Mac"
        dao.deletePairing(bridgeId)
        dao.deleteLinksFor(bridgeId)
        app.container.repository.logEvent(null, null, "bridge_unpaired", "Unpaired from $name. Its windows keep their last values.")
    }

    /** The user's answer for a window Demeter couldn't place: link it into [accountId]. */
    suspend fun link(app: DemeterApp, settings: CaptureSettings, unlinked: Unlinked, accountId: String) {
        val pairing = app.container.db.bridgeDao().pairingsOnce().firstOrNull() ?: return
        val bridgeId = pairing.bridgeId
        val kind = kindFor(unlinked.windowMinutes)
        val sameKind = app.container.repository.latestWindowsOnce()
            .filter { it.accountId == accountId && it.kind == kind }.singleOrNull()
        app.container.db.bridgeDao().upsertLink(
            BridgeWindowLinkEntity(
                windowKey = unlinked.windowKey,
                bridgeId = bridgeId,
                accountId = accountId,
                windowId = sameKind?.id ?: UUID.randomUUID().toString(),
                label = sameKind?.label ?: unlinked.label,
                linkedAtEpochSec = Instant.now().epochSecond,
            ),
        )
        settings.bridgeUnlinkedJson = encodeUnlinked(
            decodeUnlinked(settings.bridgeUnlinkedJson).filterNot { it.windowKey == unlinked.windowKey },
        )
        // Re-read the current snapshot so the newly linked window fills in right away. Its seq
        // was already accepted, so allow that one seq again — it is the same signed file, and
        // windows already applied are skipped as unchanged.
        app.container.db.bridgeDao().upsertPairing(pairing.copy(lastSeq = (pairing.lastSeq - 1).coerceAtLeast(0)))
        app.container.db.inboxDao().clearLedger(SOURCE)
    }

    suspend fun scan(app: DemeterApp, settings: CaptureSettings): Result {
        val tree = settings.bridgeTree ?: return Result()
        if (!FolderGrants.isGranted(app, tree)) return Result(grantLost = true)
        val children = FolderGrants.list(app, tree) ?: return Result(grantLost = true)
        val dao = app.container.db.bridgeDao()
        val inbox = app.container.db.inboxDao()
        val pairings = dao.pairingsOnce()
        val pairingWaiting = proposalIn(app, children) != null

        val snapshotFile = children.firstOrNull { it.name == BridgeProtocol.SNAPSHOT_FILE }
            ?: return Result(pairingWaiting = pairingWaiting)
        // Until the user has compared fingerprints there is no key to trust, and snapshots
        // signed by the new key would only produce rejection noise.
        if (pairings.isEmpty() || pairingWaiting) return Result(pairingWaiting = pairingWaiting)
        val ledgerKey = ScreenshotInbox.ledgerKey(snapshotFile.documentId)
        // The same file bytes were already judged: re-opening them would only log a "replay".
        if (inbox.ledgerEntry(SOURCE, ledgerKey)?.lastModifiedEpochMs == snapshotFile.lastModifiedMs) {
            return Result(pairingWaiting = pairingWaiting)
        }
        val json = FolderGrants.readText(app, snapshotFile.uri) ?: return Result(pairingWaiting = pairingWaiting)
        val now = Instant.now()
        fun ledger(outcome: String) = InboxLedgerEntity(
            source = SOURCE,
            documentId = ledgerKey,
            lastModifiedEpochMs = snapshotFile.lastModifiedMs,
            processedAtEpochSec = now.epochSecond,
            outcome = outcome,
            importId = null,
        )

        val pinned = pairings.map { PinnedBridge(it.bridgeId, it.keyId, it.publicKeyB64, it.lastSeq) }
        return when (val opened = BridgeProtocol.open(json, pinned, now)) {
            is OpenResult.Rejected -> {
                inbox.upsertLedger(ledger("REJECTED"))
                app.container.repository.logEvent(null, null, "bridge_rejected", "A snapshot from your Mac was ignored: ${opened.reason}")
                Result(pairingWaiting = pairingWaiting, rejected = opened.reason)
            }
            is OpenResult.Accepted -> {
                val snapshot = opened.snapshot
                val pairing = pairings.first { it.bridgeId == snapshot.bridgeId }
                var updated = 0
                val unlinked = mutableListOf<Unlinked>()
                for (w in snapshot.windows) {
                    when (val outcome = applyWindow(app, pairing, w, now)) {
                        is WindowOutcome.Written -> updated++
                        is WindowOutcome.NeedsLink -> unlinked += outcome.unlinked
                        WindowOutcome.Skipped -> Unit
                    }
                }
                dao.upsertPairing(
                    pairing.copy(
                        lastSeq = snapshot.seq,
                        lastIssuedAtEpochSec = snapshot.issuedAt.epochSecond,
                        lastCheckedAtEpochSec = now.epochSecond,
                        lastStatus = snapshot.collectors.joinToString(" · ") { c ->
                            when (c.status) {
                                "ok" -> "${collectorName(c.id)} OK"
                                else -> "${collectorName(c.id)}: ${c.detail ?: c.status}"
                            }
                        }.ifBlank { null },
                    ),
                )
                settings.bridgeUnlinkedJson = encodeUnlinked(unlinked)
                inbox.upsertLedger(ledger("ACCEPTED"))
                Result(windowsUpdated = updated, pairingWaiting = pairingWaiting)
            }
        }
    }

    private sealed interface WindowOutcome {
        data object Written : WindowOutcome
        data object Skipped : WindowOutcome
        data class NeedsLink(val unlinked: Unlinked) : WindowOutcome
    }

    private suspend fun applyWindow(app: DemeterApp, pairing: BridgePairingEntity, w: BridgeWindow, now: Instant): WindowOutcome {
        // A Mac clock running ahead must not date evidence in the future.
        val observedAt = minOf(w.observedAt, now)
        val dao = app.container.db.bridgeDao()
        val repo = app.container.repository
        val kind = kindFor(w.windowMinutes)
        val label = labelFor(w)
        val link = dao.link(w.windowKey) ?: autoLink(app, pairing, w, kind, label)
            ?: return WindowOutcome.NeedsLink(Unlinked(w.windowKey, w.provider, label, w.windowMinutes))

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
     * Links a bridge window without asking when there is exactly one sensible target: the
     * provider's only account, and within it the only window of the same kind (or a new one).
     */
    private suspend fun autoLink(
        app: DemeterApp,
        pairing: BridgePairingEntity,
        w: BridgeWindow,
        kind: WindowKind,
        label: String,
    ): BridgeWindowLinkEntity? {
        val repo = app.container.repository
        val account = repo.accounts().first().filter { it.provider == w.provider }.singleOrNull() ?: return null
        val sameKind = repo.latestWindowsOnce().filter { it.accountId == account.id && it.kind == kind }
        if (sameKind.size > 1) return null
        val link = BridgeWindowLinkEntity(
            windowKey = w.windowKey,
            bridgeId = pairing.bridgeId,
            accountId = account.id,
            windowId = sameKind.singleOrNull()?.id ?: UUID.randomUUID().toString(),
            label = sameKind.singleOrNull()?.label ?: label,
            linkedAtEpochSec = Instant.now().epochSecond,
        )
        app.container.db.bridgeDao().upsertLink(link)
        repo.logEvent(account.id, link.windowId, "bridge_linked", "Your Mac now updates ${link.label} on ${account.nickname}.")
        return link
    }

    private fun kindFor(minutes: Int?): WindowKind = when (minutes) {
        null -> WindowKind.CUSTOM
        in 240..360 -> WindowKind.SESSION
        in 10_000..10_200 -> WindowKind.WEEKLY
        in 40_000..46_000 -> WindowKind.MONTHLY
        else -> WindowKind.CUSTOM
    }

    private fun labelFor(w: BridgeWindow): String {
        val product = when (w.collector) {
            "codex", "codex-rollout" -> "Codex"
            "claude" -> "Claude"
            else -> w.provider.displayLabel
        }
        val span = when (kindFor(w.windowMinutes)) {
            WindowKind.SESSION -> "5-hour"
            WindowKind.WEEKLY -> "weekly"
            WindowKind.MONTHLY -> "monthly"
            else -> w.windowMinutes?.let { if (it % 60 == 0) "${it / 60}-hour" else "$it-minute" } ?: "limit"
        }
        val bucket = w.limitId.takeUnless { it == "default" || it == "codex" }?.let { " ($it)" }.orEmpty()
        return "$product $span$bucket"
    }

    private fun collectorName(id: String): String = when (id) {
        "codex", "codex-rollout" -> "Codex"
        "claude" -> "Claude"
        else -> id
    }

    // ---- persistence of unlinked windows (tiny JSON in prefs) ----

    fun encodeUnlinked(list: List<Unlinked>): String = JSONArray().also { arr ->
        list.forEach {
            arr.put(
                JSONObject().put("key", it.windowKey).put("provider", it.provider.name).put("label", it.label)
                    .put("minutes", it.windowMinutes ?: JSONObject.NULL),
            )
        }
    }.toString()

    fun decodeUnlinked(json: String?): List<Unlinked> = runCatching {
        val arr = JSONArray(json ?: return emptyList())
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.getJSONObject(i)
            val provider = runCatching { Provider.valueOf(o.getString("provider")) }.getOrNull() ?: return@mapNotNull null
            Unlinked(o.getString("key"), provider, o.getString("label"), if (o.isNull("minutes")) null else o.optInt("minutes"))
        }
    }.getOrDefault(emptyList())
}
