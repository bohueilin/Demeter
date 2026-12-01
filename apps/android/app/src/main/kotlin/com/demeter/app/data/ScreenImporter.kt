package com.demeter.app.data

import com.demeter.app.platform.OcrLine
import com.demeter.domain.model.Provider
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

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
    private val SCREEN_AGE = Regex(
        """^\s*(?:last\s+)?updated\s+(?:just now|(\d+)\s*(m|mins?|minutes?|h|hrs?|hours?|d|days?)\s+ago)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val DAYS_ONLY = Regex("""\bin\s+\d+\s*(?:days?|d)\b""", RegexOption.IGNORE_CASE)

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
            "Couldn't tell how long ago this screen was updated."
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
        val provider = screen.provider ?: return "Couldn't tell which app this usage screen is from."
        if (screen.confidence != ScreenClassifier.Confidence.HIGH) {
            return "This looks like ${provider.displayLabel}, but not clearly enough to apply on its own."
        }
        if (windows.isEmpty()) return "Couldn't read any usage rows on this screen."
        windows.groupBy { it.label.lowercase() }.values.firstOrNull { it.size > 1 }
            ?.let { return "Two rows are both called ${it.first().label}." }

        for (w in windows) {
            if (w.usedPercent == null && !w.exhausted) return "No percentage shown for ${w.label}."
            if (!w.saysUsedOrLeft) return "Couldn't tell whether the ${w.usedPercent}% for ${w.label} is used or left."
            // Real row labels are a few words; a longer one is a sentence, e.g. in a chat.
            if (w.label.split(' ').count { word -> word.any(Char::isLetter) } > 4) {
                return "Couldn't tell whether \"${w.label}\" is a usage row."
            }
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
            val furthest = w.kind.defaultDuration?.plus(Duration.ofDays(1))
            if (furthest != null && reset.isAfter(observedAt.plus(furthest))) {
                return "The reset for ${w.label} is further off than a ${w.kind.displayLabel.lowercase()} window allows."
            }
        }
        return null
    }
}
