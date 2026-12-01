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
    )

    /**
     * Null when the screenshot is not a usage screen: nothing should be kept for it.
     *
     * @param capturedAt when the screenshot was taken, not when it was scanned. Relative resets
     *   ("in 58 min") count from it, and a reset before it means the screen was already stale.
     */
    fun analyze(lines: List<OcrLine>, capturedAt: Instant, zone: ZoneId): Candidate? {
        val screen = ScreenClassifier.classify(lines)
        if (!screen.isUsageScreen) return null
        val windows = UsageScreenParser.parse(lines, capturedAt, zone)
        return Candidate(screen.provider, screen.confidence, windows, reviewReason(screen, windows, capturedAt, zone))
    }

    private fun reviewReason(
        screen: ScreenClassifier.Result,
        windows: List<UsageScreenParser.ParsedWindow>,
        capturedAt: Instant,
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
            val reset = w.resetAt
            if (reset == null) {
                // "You haven't used Fable yet" has no reset to read; "Resets Thu 3:0O PM" does.
                if (w.resetText?.contains("reset", ignoreCase = true) == true) {
                    return "Couldn't read the reset time for ${w.label}."
                }
                continue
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
            if (furthest != null && reset.isAfter(capturedAt.plus(furthest))) {
                return "The reset for ${w.label} is further off than a ${w.kind.displayLabel.lowercase()} window allows."
            }
        }
        return null
    }
}
