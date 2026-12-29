package com.demeter.app.platform.capture

import android.net.Uri
import androidx.room.withTransaction
import com.demeter.app.DemeterApp
import com.demeter.app.data.ScreenImporter
import com.demeter.app.platform.OcrReader
import com.demeter.app.platform.widget.UsageWidget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
        /** Pictures that couldn't be opened or read. Trying again may help. */
        val unreadable: Int = 0,
    ) {
        /** What to tell the person; null when all there is to say is on the Review page. */
        fun message(): String? {
            val names = saved.map { it.name }.distinct()
            val unused = tooOld + notUsage
            var rest = if (unused > 0) "$unused other picture${if (unused == 1) "" else "s"} couldn't be used." else null
            val main = when {
                names.isNotEmpty() -> {
                    val list = if (names.size == 1) names.single() else names.dropLast(1).joinToString(", ") + " and " + names.last()
                    list + if (saved.all { it.isNew }) " added." else " updated."
                }
                needReview > 0 -> null
                alreadyKnown > 0 -> "Demeter already had these numbers."
                tooOld > 0 -> {
                    rest = null
                    "This picture is too old. Its limits have reset since, so take a new one."
                }
                notUsage > 0 -> {
                    rest = null
                    "This doesn't look like a usage page. It should show a percentage and a reset date."
                }
                else -> null
            }
            val retry = if (unreadable > 0) "$unreadable picture${if (unreadable == 1) "" else "s"} couldn't be read. Try again." else null
            return listOfNotNull(main, rest, retry).joinToString(" ").ifEmpty { null }
        }
    }

    /** @param accountId the account the pictures were picked for, if the person started from one. */
    suspend fun read(app: DemeterApp, uris: List<Uri>, accountId: String?): Outcome = withContext(Dispatchers.IO) {
        CapturePass.exclusive {
            val zone = ZoneId.systemDefault()
            var outcome = Outcome()
            for (uri in uris) {
                val now = Instant.now()
                val capture = ScreenImporter.believed(captureOf(app, uri, zone), now)
                val read = runCatching { ScreenImporter.analyze(OcrReader.readLines(app, uri), capture?.at ?: now, zone) }
                val analysis = read.getOrNull()
                outcome = when {
                    read.isFailure -> outcome.copy(unreadable = outcome.unreadable + 1)
                    analysis == null -> outcome.copy(notUsage = outcome.notUsage + 1)
                    ScreenImporter.allReset(analysis.windows, now) -> outcome.copy(tooOld = outcome.tooOld + 1)
                    else -> {
                        // Together, so a tool added for a picture never ends up without its numbers.
                        val handled = app.container.db.withTransaction {
                            ScreenshotInbox.handle(app, analysis, ScreenshotInbox.doubtAbout(capture), accountId, addMissing = true)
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
