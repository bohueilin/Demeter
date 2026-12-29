package com.demeter.app.data

import com.demeter.domain.model.WindowKind
import java.time.Instant
import java.time.ZoneId

/** Reads the copied text of one limit into the type-in page. What it can't read stays blank for the person. */
object PasteParser {

    data class Result(
        val percent: Int?,
        /** Whether [percent] is what is left, not what is used; null when the text doesn't say. */
        val isLeft: Boolean?,
        /** When it resets, and whether a time of day was given. */
        val reset: Pair<Instant, Boolean>?,
        val kind: WindowKind?,
    )

    private val PERCENT = Regex(UsageScreenParser.PERCENT_NUMBER + """\s?%\s*(?:(remaining|left)|(used|consumed))?""", RegexOption.IGNORE_CASE)
    private val FIVE_HOUR = Regex("""\b5[\s-]?hour""", RegexOption.IGNORE_CASE)

    fun parse(text: String, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): Result {
        val percents = PERCENT.findAll(text).toList()
        val percent = percents.firstOrNull { it.groupValues[2].isNotEmpty() }
            ?: percents.firstOrNull { it.groupValues[3].isNotEmpty() }
            ?: percents.firstOrNull()
        // Same rules as screenshots: "in 2 days" is a day, not now + 48h.
        val reset = text.lines().firstNotNullOfOrNull { line ->
            line.indexOf("reset", ignoreCase = true).takeIf { it >= 0 }?.let { UsageScreenParser.typedReset(line.substring(it), now, zone) }
        }
        return Result(
            percent = percent?.let { UsageScreenParser.wholePercent(it.groupValues[1]) },
            isLeft = percent?.takeIf { it.groupValues[2].isNotEmpty() || it.groupValues[3].isNotEmpty() }?.let { it.groupValues[2].isNotEmpty() },
            reset = reset,
            kind = when {
                text.contains("week", ignoreCase = true) -> WindowKind.WEEKLY
                text.contains("session", ignoreCase = true) || FIVE_HOUR.containsMatchIn(text) -> WindowKind.SESSION
                text.contains("month", ignoreCase = true) -> WindowKind.MONTHLY
                text.contains("credit", ignoreCase = true) -> WindowKind.CREDITS
                else -> null
            },
        )
    }
}
