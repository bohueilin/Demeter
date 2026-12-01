package com.demeter.app.platform.capture

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.room.withTransaction
import com.demeter.app.DemeterApp
import com.demeter.app.data.DemeterDb
import com.demeter.app.data.ImportCodec
import com.demeter.app.data.InboxLedgerEntity
import com.demeter.app.data.PendingImportEntity
import com.demeter.app.data.ScreenImporter
import com.demeter.app.platform.NotificationHelper
import com.demeter.app.platform.OcrReader
import com.demeter.domain.model.ConfirmationState
import com.demeter.domain.model.SourceType
import kotlinx.coroutines.flow.first
import java.security.KeyStore
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import kotlin.coroutines.cancellation.CancellationException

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

    private const val KEYSTORE = "AndroidKeyStore"
    private const val LEDGER_KEY_ALIAS = "demeter_inbox_ledger"
    private const val HMAC = "HmacSHA256"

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

    // ---- the ledger key ----

    @Volatile private var cachedSecret: ByteArray? = null

    /**
     * Screenshot file names name the app on screen ("Screenshot_…_Chrome.png") and the ledger
     * stores each file's modified time, so a plain hash of the file id could be reversed by
     * trying a few names. The ledger keeps an HMAC of the id instead, keyed by a secret only
     * this install's Android Keystore can produce: the same file always maps to the same row,
     * but the database alone never says which file that was.
     */
    internal fun ledgerKey(documentId: String): String = ledgerKey(documentId, ledgerSecret())

    /** The keyed hash itself, separate from the Keystore so it can be tested on its own. */
    internal fun ledgerKey(documentId: String, secret: ByteArray): String =
        Mac.getInstance(HMAC).apply { init(SecretKeySpec(secret, HMAC)) }
            .doFinal(documentId.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /** The key 2.0.0 wrote ledger rows under: a plain SHA-256 of the file id. */
    internal fun legacyLedgerKey(documentId: String): String =
        MessageDigest.getInstance("SHA-256").digest(documentId.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /**
     * The row [source]'s ledger keeps for [documentId]. A row still under [legacyLedgerKey] moves to
     * [ledgerKey] when its file is next seen, so the upgrade neither reads a file again (undone
     * imports and discarded Review items would come back) nor keeps the reversible hash.
     */
    internal suspend fun ledgerEntry(db: DemeterDb, source: String, documentId: String): InboxLedgerEntity? {
        val key = ledgerKey(documentId)
        db.inboxDao().ledgerEntry(source, key)?.let { return it }
        if (db.inboxDao().rekeyLedger(source, legacyLedgerKey(documentId), key) == 0) return null
        return db.inboxDao().ledgerEntry(source, key)
    }

    /** The one-time ledger tidy: rows to move to their current key (legacy → current), and rows to drop. */
    internal data class LedgerTidy(val rekey: Map<String, String>, val drop: Set<String>)

    /**
     * A 2.0.0 row moves to [ledgerKey] only when its file is listed again, so a row for a file
     * deleted since keeps the reversible [legacyLedgerKey] for good. Neither form says which it
     * is, so the rule goes by the folder: after one full listing, every listed file's legacy row
     * moves to its current key, and every row that then matches no listed file is dropped. A
     * scan only ever looks a row up by a listed file, so no row it could use is dropped, and no
     * row under the reversible hash is left.
     *
     * @param key the current key of a listed file's id ([ledgerKey]).
     */
    internal fun tidyPlan(rowKeys: Set<String>, listedIds: List<String>, key: (String) -> String): LedgerTidy {
        val current = HashSet<String>()
        val rekey = HashMap<String, String>()
        for (id in listedIds) {
            val k = key(id)
            current += k
            val legacy = legacyLedgerKey(id)
            // A file with both rows keeps its current one; the legacy duplicate is dropped below.
            if (legacy in rowKeys && k !in rowKeys) rekey[legacy] = k
        }
        return LedgerTidy(rekey, rowKeys.filterTo(HashSet()) { it !in current && it !in rekey })
    }

    private suspend fun tidyLedger(db: DemeterDb, children: List<FolderGrants.Child>) {
        val inbox = db.inboxDao()
        val plan = tidyPlan(inbox.ledgerKeys(SOURCE).toSet(), children.map { it.documentId }) { ledgerKey(it) }
        if (plan.rekey.isEmpty() && plan.drop.isEmpty()) return
        db.withTransaction {
            plan.rekey.forEach { (legacy, key) -> inbox.rekeyLedger(SOURCE, legacy, key) }
            plan.drop.forEach { inbox.deleteLedgerRow(SOURCE, it) }
        }
    }

    /**
     * The HMAC secret, derived once per process from a Keystore key whose material never
     * leaves the Keystore. Deriving it once keeps a pass over hundreds of files from making
     * hundreds of Keystore calls; it lives only in memory and goes with the key.
     */
    @Synchronized
    private fun ledgerSecret(): ByteArray = cachedSecret ?: run {
        val keystore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        val key = keystore.getKey(LEDGER_KEY_ALIAS, null) as? SecretKey
            ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, KEYSTORE).run {
                init(KeyGenParameterSpec.Builder(LEDGER_KEY_ALIAS, KeyProperties.PURPOSE_SIGN).build())
                generateKey()
            }
        Mac.getInstance(HMAC).apply { init(key) }.doFinal("demeter inbox ledger v1".toByteArray(Charsets.UTF_8))
    }.also { cachedSecret = it }

    /**
     * Forgets the ledger key (inbox turned off, or all data deleted): ledger rows written under
     * it can never be matched to a file again. A new key is made the next time one is needed.
     */
    @Synchronized
    fun forgetLedgerKey() {
        cachedSecret = null
        runCatching { KeyStore.getInstance(KEYSTORE).apply { load(null) }.deleteEntry(LEDGER_KEY_ALIAS) }
    }

    // ---- one pass ----

    suspend fun scan(app: DemeterApp, settings: CaptureSettings): Result {
        val tree = settings.screenshotTree ?: return Result()
        if (!FolderGrants.isGranted(app, tree)) return Result(grantLost = true)
        val children = FolderGrants.list(app, tree) ?: return Result(grantLost = true)

        val repo = app.container.repository
        val db = app.container.db
        val inbox = db.inboxDao()
        // Once, on a listing with files in it: an empty one may be storage not yet mounted,
        // and would drop every row, so already-read screenshots would be read again.
        if (!settings.screenshotLedgerTidied && children.isNotEmpty()) {
            tidyLedger(db, children)
            settings.screenshotLedgerTidied = true
        }
        val zone = ZoneId.systemDefault()
        val fresh = mutableListOf<Pair<FolderGrants.Child, InboxLedgerEntity?>>()
        for (child in children) {
            if (!child.mimeType.startsWith("image/") || child.lastModifiedMs <= settings.screenshotSinceMs) continue
            val seen = ledgerEntry(db, SOURCE, child.documentId)
            if (seen?.lastModifiedEpochMs == child.lastModifiedMs) continue
            if (seen != null && seen.outcome != "UNREADABLE") {
                // Read before and saved over since (cropped, marked up): it holds the numbers it
                // already gave, and reading it again would date them at the edit. Note the new
                // modified time and leave it. Only a file Demeter couldn't read is tried again.
                inbox.upsertLedger(seen.copy(lastModifiedEpochMs = child.lastModifiedMs))
                continue
            }
            fresh += child to seen
        }
        val batch = fresh
            .sortedByDescending { it.first.lastModifiedMs }
            .take(MAX_PER_PASS)
            // Oldest first, so when two screenshots update the same window the newer one wins.
            .reversed()

        var imported = 0
        var queued = 0
        for ((child, seen) in batch) {
            val capture = ScreenImporter.captureOf(child.name, child.lastModifiedMs, seen?.lastModifiedEpochMs, zone)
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
            // One odd screenshot must never stop a pass: with no ledger row, the same failure
            // would repeat on every pass after it.
            val analysis = try {
                ScreenImporter.analyze(lines, capture.at, zone)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                inbox.upsertLedger(ledger("UNREADABLE"))
                continue
            }
            if (analysis == null) {
                inbox.upsertLedger(ledger("NOT_USAGE"))
                continue
            }

            val provider = analysis.provider
            val matching = repo.accounts().first().filter { it.provider == provider }
            val reviewReason = analysis.needsReviewBecause ?: when {
                capture.changedLater -> "This screenshot was saved again after it was taken, so Demeter won't apply it on its own."
                provider == null -> "Couldn't tell which app this usage screen is from."
                matching.isEmpty() -> "You don't track a ${provider.displayLabel} account yet."
                matching.size > 1 -> "You track more than one ${provider.displayLabel} account — which one is this?"
                !settings.autoApply -> "Automatic updates are off, so each screenshot waits here for you."
                else -> null
            }

            if (reviewReason == null) {
                val account = matching.single()
                // Evidence and its ledger row land together: a pass stopped in between would
                // otherwise import the same screenshot again on the next one.
                val record = db.withTransaction {
                    repo.applyImport(
                        accountId = account.id,
                        windows = analysis.windows,
                        // The screen's own "Updated 40 min ago" dates the numbers, not the capture.
                        capturedAt = analysis.observedAt,
                        source = SourceType.SCREENSHOT,
                        confirmation = ConfirmationState.UNREVIEWED,
                    ).also { record ->
                        // UP_TO_DATE: every window already had newer evidence; nothing to change.
                        inbox.upsertLedger(if (record != null) ledger("IMPORTED", record.importId) else ledger("UP_TO_DATE"))
                    }
                }
                if (record != null) {
                    imported++
                    NotificationHelper.postImported(app, record.importId, account.nickname, account.provider, record.summary, analysis.observedAt)
                }
            } else {
                val windows = ScreenImporter.forReview(analysis.windows)
                if (windows.isEmpty() && provider == null) {
                    // Nothing a person could apply and no app to name: like any other screenshot.
                    inbox.upsertLedger(ledger("NOT_USAGE"))
                    continue
                }
                val pendingId = UUID.randomUUID().toString()
                db.withTransaction {
                    repo.queueForReview(
                        PendingImportEntity(
                            id = pendingId,
                            createdAtEpochSec = Instant.now().epochSecond,
                            source = SourceType.SCREENSHOT.name,
                            provider = provider?.name,
                            capturedAtEpochSec = analysis.observedAt.epochSecond,
                            windowsJson = ImportCodec.encode(windows),
                            reason = reviewReason,
                        ),
                    )
                    inbox.upsertLedger(ledger("NEEDS_REVIEW", pendingId))
                }
                queued++
            }
        }
        if (queued > 0) NotificationHelper.postNeedsReview(app, inbox.pendingCount())
        return Result(checked = batch.size, imported = imported, queued = queued)
    }
}
