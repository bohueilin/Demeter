package com.demeter.app.platform.capture

import android.net.Uri
import androidx.room.withTransaction
import com.demeter.app.DemeterApp
import com.demeter.app.data.ScreenImporter
import com.demeter.app.data.UsageScreenParser
import com.demeter.app.platform.OcrReader
import com.demeter.app.platform.widget.UsageWidget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/**
 * Reads usage screenshots the person picked or shared. Each goes through the same reader and the
 * same doubts as the watched folder ([ScreenshotInbox.handle]); the pictures are never kept.
 */
object PickedScreenshots {

    data class Saved(val importId: String, val accountId: String, val name: String, val isNew: Boolean)

    /** What became of the pictures. */
    data class Outcome(
        val saved: List<Saved> = emptyList(),
        val needReview: Int = 0,
        val alreadyKnown: Int = 0,
        /** Usage pages so old that every limit on them has reset since. */
        val tooOld: Int = 0,
        val notUsage: Int = 0,
    ) {
        /** What to tell the person; null when all there is to say is on the Review page. */
        fun message(): String? {
            val names = saved.map { it.name }.distinct()
            val unused = tooOld + notUsage
            val main = when {
                names.isNotEmpty() -> {
                    val list = if (names.size == 1) names.single() else names.dropLast(1).joinToString(", ") + " and " + names.last()
                    list + if (saved.all { it.isNew }) " added." else " updated."
                }
                needReview > 0 -> null
                alreadyKnown > 0 -> "Demeter already had these numbers."
                tooOld > 0 -> return "This picture is too old. Its limits have reset since, so take a new one."
                else -> return "This doesn't look like a usage page. It should show a percentage and a reset date."
            }
            val rest = if (unused > 0) "$unused other picture${if (unused == 1) "" else "s"} couldn't be used." else null
            return listOfNotNull(main, rest).joinToString(" ").ifEmpty { null }
        }
    }

    /** @param accountId the account the pictures were picked for, if the person started from one. */
    suspend fun read(app: DemeterApp, uris: List<Uri>, accountId: String?): Outcome = withContext(Dispatchers.IO) {
        CapturePass.exclusive {
            val zone = ZoneId.systemDefault()
            var outcome = Outcome()
            for (uri in uris) {
                val capture = captureOf(app, uri, zone)
                val analysis = runCatching {
                    ScreenImporter.analyze(OcrReader.readLines(app, uri), capture?.at ?: Instant.now(), zone)
                }.getOrNull()
                outcome = when {
                    analysis == null -> outcome.copy(notUsage = outcome.notUsage + 1)
                    allReset(analysis.windows, Instant.now()) -> outcome.copy(tooOld = outcome.tooOld + 1)
                    else -> {
                        val doubt = when {
                            capture == null -> "Couldn't tell when this picture was taken. Save it only if it is new."
                            capture.changedLater -> ScreenshotInbox.CHANGED_LATER
                            else -> null
                        }
                        // Together, so a tool added for a picture never ends up without its numbers.
                        val handled = app.container.db.withTransaction {
                            ScreenshotInbox.handle(app, analysis, doubt, accountId, addMissing = true)
                        }
                        when (handled) {
                            is ScreenshotInbox.Handled.Saved -> outcome.copy(
                                saved = outcome.saved +
                                    Saved(handled.record.importId, handled.account.id, handled.account.nickname, handled.isNew),
                            )
                            is ScreenshotInbox.Handled.NeedsReview -> outcome.copy(needReview = outcome.needReview + 1)
                            ScreenshotInbox.Handled.UpToDate -> outcome.copy(alreadyKnown = outcome.alreadyKnown + 1)
                            ScreenshotInbox.Handled.NotUsage -> outcome.copy(notUsage = outcome.notUsage + 1)
                        }
                    }
                }
            }
            if (outcome.saved.isNotEmpty()) {
                app.container.reconciler.reconcile("inbox")
                UsageWidget.refresh(app)
            }
            outcome
        }
    }

    /**
     * Every limit with a reset has reset since the picture was taken, so it says nothing about
     * now. One with no reset doesn't make it current when it shows only that it wasn't used yet.
     */
    internal fun allReset(windows: List<UsageScreenParser.ParsedWindow>, now: Instant): Boolean =
        windows.any { it.resetAt != null } && windows.all { w ->
            // A date without a time may mean any moment of that day.
            val certain = if (w.resetTimeShown) w.resetAt else w.resetAt?.plus(Duration.ofDays(1))
            if (certain == null) w.usedPercent == 0 else !certain.isAfter(now)
        }

    /**
     * When the picture was taken, or null when nothing says. Galleries, file apps and the photo
     * picker each report the date under their own column name, so all of them are tried.
     */
    private fun captureOf(app: DemeterApp, uri: Uri, zone: ZoneId): ScreenImporter.Capture? = runCatching {
        app.contentResolver.query(uri, null, null, null, null)?.use { row ->
            if (!row.moveToFirst()) return@use null
            fun column(name: String) = row.getColumnIndex(name).takeIf { it >= 0 && !row.isNull(it) }
            val name = column("_display_name")?.let(row::getString).orEmpty()
            val dateMs = listOf("datetaken" to 1L, "last_modified" to 1L, "date_modified" to 1000L)
                .firstNotNullOfOrNull { (label, unit) -> column(label)?.let { row.getLong(it) * unit }?.takeIf { it > 0 } }
            if (dateMs != null) {
                ScreenImporter.captureOf(name, dateMs, null, zone)
            } else {
                ScreenImporter.namedTime(name, zone)?.let { ScreenImporter.Capture(it, changedLater = false) }
            }
        }
    }.getOrNull()
}
