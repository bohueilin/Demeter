package com.demeter.app.platform.capture

import com.demeter.app.DemeterApp
import com.demeter.app.data.ImportCodec
import com.demeter.app.data.InboxLedgerEntity
import com.demeter.app.data.PendingImportEntity
import com.demeter.app.data.ScreenImporter
import com.demeter.app.platform.NotificationHelper
import com.demeter.app.platform.OcrReader
import com.demeter.domain.model.ConfirmationState
import com.demeter.domain.model.SourceType
import kotlinx.coroutines.flow.first
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * Watches the Screenshots folder the user granted. Each new image is read on-device; a usage
 * screen Demeter is sure about updates its account by itself (with an Undo notification),
 * anything uncertain waits in Review, and every other screenshot leaves nothing behind but a
 * "seen" ledger row. Images are never copied, stored, or sent.
 */
object ScreenshotInbox {

    const val SOURCE = "SCREENSHOTS"

    /** Bounded per pass so a burst of screenshots cannot pin the CPU; the rest wait a pass. */
    private const val MAX_PER_PASS = 12

    data class Result(
        val checked: Int = 0,
        val imported: Int = 0,
        val queued: Int = 0,
        val grantLost: Boolean = false,
    ) {
        fun describe(): String? = when {
            grantLost -> "Screenshot folder access was lost"
            imported == 0 && queued == 0 -> null
            else -> listOfNotNull(
                imported.takeIf { it > 0 }?.let { "$it screenshot${if (it == 1) "" else "s"} imported" },
                queued.takeIf { it > 0 }?.let { "$it waiting for review" },
            ).joinToString(", ")
        }
    }

    /**
     * Screenshot file names name the app on screen ("Screenshot_…_Chrome.png"), so the ledger
     * keeps only a one-way hash of the file id — enough to skip a file seen before, without
     * recording which apps the user screenshots.
     */
    internal fun ledgerKey(documentId: String): String =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(documentId.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    suspend fun scan(app: DemeterApp, settings: CaptureSettings): Result {
        val tree = settings.screenshotTree ?: return Result()
        if (!FolderGrants.isGranted(app, tree)) return Result(grantLost = true)
        val children = FolderGrants.list(app, tree) ?: return Result(grantLost = true)

        val repo = app.container.repository
        val inbox = app.container.db.inboxDao()
        val zone = ZoneId.systemDefault()
        val fresh = children
            .filter { it.mimeType.startsWith("image/") && it.lastModifiedMs > settings.screenshotSinceMs }
            .filter { inbox.ledgerEntry(SOURCE, ledgerKey(it.documentId))?.lastModifiedEpochMs != it.lastModifiedMs }
            .sortedByDescending { it.lastModifiedMs }
            .take(MAX_PER_PASS)
            // Oldest first, so when two screenshots update the same window the newer one wins.
            .reversed()

        var imported = 0
        var queued = 0
        for (child in fresh) {
            val capturedAt = Instant.ofEpochMilli(child.lastModifiedMs)
            fun ledger(outcome: String, importId: String? = null) = InboxLedgerEntity(
                source = SOURCE,
                documentId = ledgerKey(child.documentId),
                lastModifiedEpochMs = child.lastModifiedMs,
                processedAtEpochSec = Instant.now().epochSecond,
                outcome = outcome,
                importId = importId,
            )

            val lines = runCatching { OcrReader.readLines(app, child.uri) }.getOrNull()
            if (lines == null) {
                inbox.upsertLedger(ledger("UNREADABLE"))
                continue
            }
            // Null for anything that is not a provider's usage screen — Demeter's own included.
            val analysis = ScreenImporter.analyze(lines, capturedAt, zone)
            if (analysis == null) {
                inbox.upsertLedger(ledger("NOT_USAGE"))
                continue
            }

            val provider = analysis.provider
            val matching = repo.accounts().first().filter { it.provider == provider }
            val reviewReason = analysis.needsReviewBecause ?: when {
                provider == null -> "Couldn't tell which app this usage screen is from."
                matching.isEmpty() -> "You don't track a ${provider.displayLabel} account yet."
                matching.size > 1 -> "You track more than one ${provider.displayLabel} account — which one is this?"
                !settings.autoApply -> "Automatic updates are off, so each screenshot waits here for you."
                else -> null
            }

            if (reviewReason == null) {
                val account = matching.single()
                val record = repo.applyImport(
                    accountId = account.id,
                    windows = analysis.windows,
                    // The screen's own "Updated 40 min ago" dates the numbers, not the capture.
                    capturedAt = analysis.observedAt,
                    source = SourceType.SCREENSHOT,
                    confirmation = ConfirmationState.UNREVIEWED,
                )
                if (record != null) {
                    imported++
                    inbox.upsertLedger(ledger("IMPORTED", record.importId))
                    NotificationHelper.postImported(app, record.importId, account.nickname, account.provider, record.summary)
                } else {
                    // Every window already had newer evidence; nothing to change.
                    inbox.upsertLedger(ledger("UP_TO_DATE"))
                }
            } else {
                val pendingId = UUID.randomUUID().toString()
                repo.queueForReview(
                    PendingImportEntity(
                        id = pendingId,
                        createdAtEpochSec = Instant.now().epochSecond,
                        source = SourceType.SCREENSHOT.name,
                        provider = provider?.name,
                        capturedAtEpochSec = analysis.observedAt.epochSecond,
                        windowsJson = ImportCodec.encode(analysis.windows),
                        reason = reviewReason,
                    ),
                )
                queued++
                inbox.upsertLedger(ledger("NEEDS_REVIEW", pendingId))
            }
        }
        if (queued > 0) NotificationHelper.postNeedsReview(app, queued)
        return Result(checked = fresh.size, imported = imported, queued = queued)
    }
}
