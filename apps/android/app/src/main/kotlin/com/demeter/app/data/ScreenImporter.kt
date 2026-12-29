package com.demeter.app.data

import com.demeter.app.platform.OcrLine
import com.demeter.domain.model.Provider
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Turns one screenshot's OCR into what the Screenshot Inbox should do with it. A wrong
 * automatic import is the worst outcome, so any doubt becomes a reason for a person to look.
 */
object ScreenImporter {

    data class Candidate(
        val provider: Provider?,
        val confidence: ScreenClassifier.Confidence,
        val windows: List<UsageScreenParser.ParsedWindow>,
        /** Null when Demeter may apply this on its own; otherwise why a person should look first. */
        val needsReviewBecause: String?,
        /** When the numbers were current: the capture time, less any "Updated 40 min ago" shown. */
        val observedAt: Instant,
    )

    private val UPDATED = Regex("""^\s*(?:last\s+)?updated\b""", RegexOption.IGNORE_CASE)
    // At most four digits: no real screen is 10,000 days old, and a bigger number would
    // overflow the date arithmetic. Anything longer reads as an age Demeter couldn't tell.
    private val SCREEN_AGE = Regex(
        """^\s*(?:last\s+)?updated:?\s+(?:just now|less than a minute ago|""" +
            """(?:about\s+)?(\d{1,4})\s*(m|mins?|minutes?|h|hrs?|hours?|d|days?)\s+ago)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val DAYS_ONLY = Regex("""\bin\s+\d+\s*(?:days?|d)\b""", RegexOption.IGNORE_CASE)
    // How a provider words a reset line: "Resets Tue 10:59 AM", "Expires 8/11", "You haven't used Fable yet".
    private val RESET_PHRASE = Regex("""^(?:resets?|full reset|expires?|you\s+haven.?t\s+used)\b""", RegexOption.IGNORE_CASE)
    private const val MAX_RESET_PHRASE_WORDS = 6
    private const val MAX_LABEL_DIGITS = 3
    // "Screenshot_20261130-101500_Chrome.png", "Screenshot_2026-11-30-10-15-00-123_com.android.chrome.jpg"
    private val NAME_TIME = Regex("""(\d{4})-?(\d{2})-?(\d{2})[-_ ](\d{2})-?(\d{2})-?(\d{2})""")
    // Saving a screenshot, or cropping it straight from the preview, takes moments; a file saved
    // over later than this was edited after the fact.
    private val EDIT_SLACK: Duration = Duration.ofMinutes(5)
    private val CLOCK_SLACK: Duration = Duration.ofMinutes(5)
    // "5 hour usage limit", "5-hour limit", "5h limit": the window's own length in its label.
    private val LABEL_HOURS = Regex("""\b(\d{1,2})[\s-]*(?:hours?|hrs?|h)\b""", RegexOption.IGNORE_CASE)
    // A reset shown to the minute may sit a minute past the span; an hour covers any rounding.
    private val SPAN_SLACK: Duration = Duration.ofHours(1)

    /** When a screenshot was taken, and whether its file was saved over well after that. */
    data class Capture(val at: Instant, val changedLater: Boolean)

    /**
     * A screenshot's name records when it was taken; its modified time moves whenever an editor
     * saves over it. Dating the numbers from an edit would count "Resets in 58 min" from the
     * edit and present last cycle's figure as current, so the name's time wins, then the
     * earliest modified time Demeter has seen for the file.
     *
     * @param firstSeenModifiedMs the modified time recorded when Demeter last read this file, if it did.
     */
    fun captureOf(name: String, lastModifiedMs: Long, firstSeenModifiedMs: Long?, zone: ZoneId): Capture {
        val modified = Instant.ofEpochMilli(lastModifiedMs)
        val at = namedTime(name, zone) ?: Instant.ofEpochMilli(minOf(lastModifiedMs, firstSeenModifiedMs ?: lastModifiedMs))
        return Capture(at, changedLater = Duration.between(at, modified).abs() > EDIT_SLACK)
    }

    /**
     * Null when [capture] lies in the future: that date is wrong, so the real one is unknown.
     * Clocks may differ a little, but no number is ever dated later than [now].
     */
    fun believed(capture: Capture?, now: Instant): Capture? =
        capture?.takeIf { !it.at.isAfter(now.plus(CLOCK_SLACK)) }?.let { it.copy(at = minOf(it.at, now)) }

    /** The time a picture's file name says it was taken, if it says. Pixel cameras ("PXL_") name photos in UTC. */
    fun namedTime(name: String, zone: ZoneId): Instant? = NAME_TIME.find(name)?.destructured?.let { (y, mo, d, h, mi, s) ->
        runCatching {
            LocalDateTime.of(y.toInt(), mo.toInt(), d.toInt(), h.toInt(), mi.toInt(), s.toInt())
                .atZone(if (name.startsWith("PXL_")) ZoneOffset.UTC else zone).toInstant()
        }.getOrNull()
    }

    /**
     * What may be kept while a screenshot waits in Review: parsed values, never a line of
     * someone's chat or document. A row whose label reads like a sentence is dropped, and a
     * reset line is kept only when it reads like one.
     */
    fun forReview(windows: List<UsageScreenParser.ParsedWindow>): List<UsageScreenParser.ParsedWindow> =
        windows.filter { isRowLabel(it.label) }.map { it.copy(resetText = it.resetText?.takeIf(::isResetPhrase)) }

    // Real row labels are a few words; a longer one is a sentence, e.g. in a chat. Their numbers
    // are short too ("Opus 4.5", "Full reset · Aug 11"); more digits than that are a card,
    // account or phone number from someone else's screen.
    private fun isRowLabel(label: String) =
        label.split(' ').count { word -> word.any(Char::isLetter) } <= 4 &&
            label.count(Char::isDigit) <= MAX_LABEL_DIGITS

    private fun isResetPhrase(text: String): Boolean {
        val t = text.trim()
        return RESET_PHRASE.containsMatchIn(t) && t.split(Regex("""\s+""")).size <= MAX_RESET_PHRASE_WORDS
    }

    /**
     * Every limit with a reset has reset since the picture was taken, so it says nothing about
     * now. One with no reset doesn't make it current when its line only says it wasn't used yet.
     */
    fun allReset(windows: List<UsageScreenParser.ParsedWindow>, now: Instant): Boolean =
        windows.any { it.resetAt != null } && windows.all { if (it.resetAt == null) it.usedPercent == 0 && it.resetText != null else hasReset(it, now) }

    /** Whether the reset has surely happened. */
    fun hasReset(window: UsageScreenParser.ParsedWindow, now: Instant): Boolean {
        // A date without a time may mean any moment of that day.
        val certain = window.resetAt?.plus(if (window.resetTimeShown) Duration.ZERO else Duration.ofDays(1))
        return certain != null && !certain.isAfter(now)
    }

    /**
     * Null when the screenshot is not a usage screen: nothing should be kept for it.
     *
     * @param capturedAt when the screenshot was taken, not when it was scanned. A reset before it
     *   means the screen was already stale. Resets are read as of [Candidate.observedAt].
     */
    fun analyze(lines: List<OcrLine>, capturedAt: Instant, zone: ZoneId): Candidate? {
        val screen = ScreenClassifier.classify(lines)
        if (!screen.isUsageScreen) return null
        val updated = lines.map { it.text }.firstOrNull { UPDATED.containsMatchIn(it) }
        val age = if (updated == null) Duration.ZERO else SCREEN_AGE.find(updated)?.let { m ->
            val n = m.groupValues[1].toLongOrNull() ?: 0 // "just now"
            when (m.groupValues[2].firstOrNull()?.lowercaseChar()) {
                'h' -> Duration.ofHours(n)
                'd' -> Duration.ofDays(n)
                else -> Duration.ofMinutes(n)
            }
        }
        val observedAt = capturedAt.minus(age ?: Duration.ZERO)
        val windows = UsageScreenParser.parse(lines, observedAt, zone)
        val reason = if (age == null) {
            "Couldn't tell how old these numbers are."
        } else {
            reviewReason(screen, windows, capturedAt, observedAt, zone)
        }
        return Candidate(screen.provider, screen.confidence, windows, reason, observedAt)
    }

    private fun reviewReason(
        screen: ScreenClassifier.Result,
        windows: List<UsageScreenParser.ParsedWindow>,
        capturedAt: Instant,
        observedAt: Instant,
        zone: ZoneId,
    ): String? {
        val provider = screen.provider ?: return "Couldn't tell which tool this is from."
        if (screen.confidence != ScreenClassifier.Confidence.HIGH) {
            return "This looks like ${provider.displayLabel}, but Demeter isn't sure."
        }
        if (windows.isEmpty()) return "Couldn't read any limits in this picture."
        // Checked before any reason names a row: the reason is stored while the screenshot
        // waits in Review, so it must never quote a sentence from the screen.
        if (!windows.all { isRowLabel(it.label) }) return "Some of the text didn't read like a limit."
        windows.groupBy { it.label.lowercase() }.values.firstOrNull { it.size > 1 }
            ?.let { return "Two limits are both called ${it.first().label}." }

        for (w in windows) {
            if (w.usedPercent == null && !w.exhausted) return "No percentage shown for ${w.label}."
            if (!w.saysUsedOrLeft) return "Couldn't tell whether the ${w.usedPercent}% for ${w.label} is used or left."
            val reset = w.resetAt
            if (reset == null) {
                // "You haven't used Fable yet" has no reset to read; "Resets Thu 3:0O PM" does.
                if (w.resetText?.contains("reset", ignoreCase = true) == true) {
                    return "Couldn't read the reset time for ${w.label}."
                }
                continue
            }
            // Unlike a bare date, whose midnight is the earliest it can mean, "in 2 days" may be
            // rounded either way, so no automatic reset time is safe.
            if (!w.resetTimeShown && w.resetText?.contains(DAYS_ONLY) == true) {
                return "The screen only said roughly when ${w.label} resets."
            }
            if (!reset.isAfter(capturedAt)) {
                val sameDay = reset.atZone(zone).toLocalDate() == capturedAt.atZone(zone).toLocalDate()
                return if (!w.resetTimeShown && sameDay) {
                    "${w.label} resets today, but the screen didn't show the time."
                } else {
                    "The reset time for ${w.label} had already passed when this screenshot was taken."
                }
            }
            // A weekly reset weeks away is a misread date (OCR confuses "Jun" and "Jul"), not a fact.
            // A row that names its own span ("5 hour usage limit") can't reset later than that:
            // a time alone the page had already passed rolls to tomorrow, and its figure is
            // last cycle's. (Gemini's "Current usage" is a session too, but names no span.)
            val furthest = LABEL_HOURS.find(w.label)?.groupValues?.get(1)?.toLongOrNull()
                ?.let { Duration.ofHours(it).plus(SPAN_SLACK) }
                ?: w.kind.defaultDuration?.plus(Duration.ofDays(1))
            if (furthest != null && reset.isAfter(observedAt.plus(furthest))) {
                return "The reset date for ${w.label} looks too far away to be right."
            }
        }
        return null
    }
}
