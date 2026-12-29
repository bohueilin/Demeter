package com.demeter.app.data

import com.demeter.app.platform.OcrLine
import com.demeter.domain.model.WindowKind
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.abs

/**
 * Parses a provider "usage" screen screenshot (e.g. Claude's Usage page) into one or more
 * windows using OCR line positions. Each window is a row: a label on the left paired with the
 * "N% used" on the same row, plus the reset line just beneath it. The status bar (clock + app
 * icons) and section headers are ignored. Nothing is force-matched: whether a result may be
 * applied without a person is [ScreenImporter]'s decision.
 */
object UsageScreenParser {

    data class ParsedWindow(
        val label: String,
        val kind: WindowKind,
        val usedPercent: Int?,
        val remainingPercent: Int?,
        val resetAt: Instant?,
        val resetText: String?,
        val exhausted: Boolean,
        /** False when the percentage had no "used"/"left"/"remaining" beside it, so "used" was assumed. */
        val saysUsedOrLeft: Boolean = true,
        /**
         * False when the screen gave no time of day: a date alone, or only a number of days
         * ("in 2 days"). [resetAt] is then that day's local midnight.
         */
        val resetTimeShown: Boolean = true,
    )

    private val NAMED_RESET = Regex("""^((?:weekly|daily|monthly|session)\s+(?:usage\s+)?limit)\s+resets\b""", RegexOption.IGNORE_CASE)
    // Numbers are read as [0-9]: on Android \d also matches the digits of every other script, and
    // toDouble() throws on those. \p{Nd} is any script's digit, where one only has to be noticed.
    /** "62", or "99.5" whole: never just the digits after the point. Read with [wholePercent]. */
    internal const val PERCENT_NUMBER = """(?<![\p{Nd}.,])([0-9]{1,3}(?:[.,][0-9]+)?)"""
    private val PCT = Regex("""$PERCENT_NUMBER\s*%""")
    private val SPLIT_AMOUNT = Regex("""([0-9]\s?%)\s+(?=(?:used|remaining|left)\b)""", RegexOption.IGNORE_CASE)
    private val USED_HINT = Regex("""%\s*u""", RegexOption.IGNORE_CASE)
    private val REMAINING_HINT = Regex("""%\s*(r|l)""", RegexOption.IGNORE_CASE)
    // At most four digits each: a real reset is never 10,000 days away, and a bigger number
    // would overflow the date arithmetic. A longer number is simply not read as a reset.
    private val RESET_REL = Regex(
        """in\s+(?:([0-9]{1,4})\s*(?:days?|d)\b)?\s*(?:([0-9]{1,4})\s*(?:hours?|hrs?|h)\b)?\s*(?:([0-9]{1,4})\s*(?:minutes?|mins?|min|m)\b)?""",
        RegexOption.IGNORE_CASE,
    )
    // "3:50 PM", "11:24 p.m.", "19:18", "3pm". Minutes and am/pm are both optional here, so
    // timeOf() skips bare numbers: those are days and years.
    private val TIME = Regex("""([0-9]{1,2})(?::([0-9]{2}))?\s*(?:([ap])\.?\s?m\b\.?)?""", RegexOption.IGNORE_CASE)
    // "at …", "5:2…", "3pm", "noon" mean the screen showed a time, even when it can't be read.
    private val CLAIMS_TIME = Regex("""\bat\b|\p{Nd}:\p{Nd}|\p{Nd}\s*[ap]\.?\s?m\b|\bnoon\b|\bmidnight\b""", RegexOption.IGNORE_CASE)
    private val STATUS_BAR = Regex("""^\s*\d{1,2}:\d{2}\b""")
    // "Updated just now" / "Updated 3 min ago" says how fresh the page is; it is never a row.
    private val UPDATED = Regex("""^\s*(last\s+)?updated\b""", RegexOption.IGNORE_CASE)
    private val PLAN_TIER = Regex("""\(\d+x\)""") // "Max (20x)", "Max (5x)"
    private val MD_DATE = Regex("""\b([0-9]{1,2})/([0-9]{1,2})\b""") // "8/11", "8/12" (ChatGPT "Expires 8/11")
    private val SHORT_DATE = java.time.format.DateTimeFormatter.ofPattern("MMM d", java.util.Locale.ENGLISH)
    private const val MONTH =
        """(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)\.?"""
    // "Jul 21, 2026 3:50 PM", "October 31": month name, day, optional year.
    private val MONTH_DAY = Regex("""\b$MONTH\s+([0-9]{1,2})\b(?:,?\s*([0-9]{4}))?""", RegexOption.IGNORE_CASE)
    // "27 Aug at 10:18": day first, as Gemini writes it in day-first locales.
    // Never the minutes of a time: "19:30 Dec 31" is not 30 Dec.
    private val DAY_MONTH = Regex("""(?<![:\p{Nd}])([0-9]{1,2})\s+$MONTH\b(?:,?\s*([0-9]{4}))?""", RegexOption.IGNORE_CASE)
    private val MONTHS = mapOf(
        "jan" to 1, "feb" to 2, "mar" to 3, "apr" to 4, "may" to 5, "jun" to 6,
        "jul" to 7, "aug" to 8, "sep" to 9, "oct" to 10, "nov" to 11, "dec" to 12,
    )

    // Whole weekday words only, so "monthly" is not Monday.
    private val WEEKDAY = Regex(
        """\b(mon|tue|wed|thu|fri|sat|sun)(?:day|sday|nesday|rsday|urday|s|rs?)?\b""",
        RegexOption.IGNORE_CASE,
    )
    private val WEEKDAYS = mapOf(
        "mon" to DayOfWeek.MONDAY, "tue" to DayOfWeek.TUESDAY, "wed" to DayOfWeek.WEDNESDAY,
        "thu" to DayOfWeek.THURSDAY, "fri" to DayOfWeek.FRIDAY, "sat" to DayOfWeek.SATURDAY,
        "sun" to DayOfWeek.SUNDAY,
    )

    /**
     * @param now when the screen's numbers were current. Relative resets ("in 58 min") count
     *   from it and dates without a year take the year nearest it, so [ScreenImporter] passes
     *   the screenshot's capture time, less any "Updated 40 min ago" the screen shows, not the
     *   time the Screenshot Inbox happened to scan the file.
     */
    fun parse(
        lines: List<OcrLine>,
        now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<ParsedWindow> {
        if (lines.isEmpty()) return emptyList()

        // 1) Drop the status bar (leading clock line), the screen title, section headers, blanks.
        val content = lines.filterNot { l ->
            val t = l.text.trim()
            STATUS_BAR.containsMatchIn(t) ||
                t.equals("Usage", ignoreCase = true) ||
                // Only the plural "Weekly limits" is a Claude/section header. Singular
                // "Weekly limit" is Gemini's actual row label, so it must NOT be dropped.
                t.equals("Weekly limits", ignoreCase = true) ||
                UPDATED.containsMatchIn(t) ||
                isChrome(t) ||
                t.isBlank()
        }

        // 2) Percentage lines anchor each window.
        val pctLines = content.filter { PCT.containsMatchIn(it.text) }.sortedBy { it.cy }
        if (pctLines.isEmpty()) return emptyList()

        val avgH = content.map { it.height }.filter { it > 0f }.average()
            .toFloat().takeIf { it.isFinite() && it > 0f } ?: 40f

        val result = mutableListOf<ParsedWindow>()
        pctLines.forEachIndexed { idx, pct ->
            val pctMatch = PCT.find(pct.text) ?: return@forEachIndexed
            val pctVal = wholePercent(pctMatch.groupValues[1])
            // "used" → complement is remaining; "remaining"/"left" is taken as-is.
            val saysUsed = USED_HINT.containsMatchIn(pct.text)
            val saysLeft = REMAINING_HINT.containsMatchIn(pct.text)
            val used = if (saysUsed || !saysLeft) pctVal else 100 - pctVal
            val remaining = 100 - used

            // Label resolution, most reliable first:
            //  1) text on the % line itself before the number ("Weekly usage limit  100% remaining")
            //  2) nearest same-row line to the left ("Current session" | "84% used")
            //  3) nearest sensible line just above the % line
            // A real usage label has actual words. Requiring 3+ letters rejects OCR junk from
            // browser chrome / icons (e.g. ":D" → "D)") that would otherwise spawn a phantom window.
            fun usableLabel(t: String): String? =
                t.trim().takeIf {
                    it.count(Char::isLetter) >= 3 && !isResetLine(it) && !isUnusedLine(it) &&
                        !isHeaderLine(it) && !isChrome(it)
                }

            val inlineLabel = usableLabel(pct.text.substring(0, pctMatch.range.first))
            val candidates = content.filter {
                it !== pct && !PCT.containsMatchIn(it.text) && usableLabel(it.text) != null
            }
            val sameRowLabel = candidates
                .filter { abs(it.cy - pct.cy) < avgH * 1.1f }
                .minByOrNull { abs(it.cy - pct.cy) + if (it.cx < pct.cx) 0f else 1000f }
                ?.let { usableLabel(it.text) }
            val aboveLabel = candidates
                .filter { it.cy < pct.cy && pct.cy - it.cy < avgH * 2.5f }
                .maxByOrNull { it.cy }
                ?.let { usableLabel(it.text) }
            // No trustworthy label near this percentage → it's noise, not a window. Skip it.
            val nearby = inlineLabel ?: sameRowLabel ?: aboveLabel ?: return@forEachIndexed

            // Reset = the reset/"unused" line beneath this row but above the next window's row.
            val nextCy = pctLines.getOrNull(idx + 1)?.cy ?: Float.MAX_VALUE
            val resetLine = content
                .filter { it.cy > pct.cy - avgH * 0.4f && it.cy < nextCy - avgH * 0.4f }
                .filter { isResetLine(it.text) || isUnusedLine(it.text) }
                .minByOrNull { it.cy }
            val resetText = resetLine?.text?.trim()
            val reset = resetText?.let { parseReset(it, now, zone) }
            // Muse: "Free plan | 24% used" over "Weekly limit resets on Dec 24". The reset line
            // names the limit; what sits beside the number is only the plan.
            val label = resetText?.let { NAMED_RESET.find(it)?.groupValues?.get(1) } ?: nearby

            result += ParsedWindow(
                label = label,
                kind = kindFor(label),
                usedPercent = used,
                remainingPercent = remaining,
                resetAt = reset?.at,
                resetText = resetText,
                exhausted = used >= 100,
                saysUsedOrLeft = saysUsed || saysLeft,
                resetTimeShown = reset?.timeShown ?: true,
            )
        }
        return result + resetWindows(content, now, zone)
    }

    /**
     * ChatGPT's Usage screen has a separate "Usage limit resets" list — several "Full reset ·
     * Expires M/D" entries. These are ADDITIONAL to the weekly usage limit (extra capacity that
     * expires on a date), so each becomes its own reset-checkpoint window: no percentage, just
     * a reset/expiry date to remind against. They are kept separate from the weekly limit — not
     * folded into it.
     */
    private fun resetWindows(
        content: List<OcrLine>,
        now: Instant,
        zone: ZoneId,
    ): List<ParsedWindow> {
        val dates = content
            .filter { (isResetLine(it.text) || it.text.contains("expire", ignoreCase = true)) && MD_DATE.containsMatchIn(it.text) }
            .mapNotNull { parseMonthDay(it.text, now, zone) }
            .distinct()
            .sorted()
        return dates.map { d ->
            val day = SHORT_DATE.format(d.atZone(zone).toLocalDate())
            ParsedWindow(
                label = "Full reset · $day",
                kind = WindowKind.CUSTOM,
                usedPercent = null,
                remainingPercent = null,
                resetAt = d,
                resetText = "Expires $day",
                exhausted = false,
                resetTimeShown = false,
            )
        }
    }

    /** "Expires 8/11" → the start of that calendar day, in the year nearest [now]. */
    private fun parseMonthDay(text: String, now: Instant, zone: ZoneId): Instant? {
        val m = MD_DATE.find(text) ?: return null
        val month = m.groupValues[1].toIntOrNull() ?: return null
        val day = m.groupValues[2].toIntOrNull() ?: return null
        return nearestDate(month, day, null, LocalTime.MIDNIGHT, now, zone)?.atStartOfDay(zone)?.toInstant()
    }

    /**
     * The date [month]/[day] in [year], or when the screen gave no year, in whichever of last,
     * this or next year puts it (at [time]) closest to [now]. A stale screen therefore reads as
     * a reset that already passed, not one a year away. Null when no such date exists.
     */
    private fun nearestDate(month: Int, day: Int, year: Int?, time: LocalTime, now: Instant, zone: ZoneId): LocalDate? {
        val thisYear = now.atZone(zone).year
        val years = if (year != null) listOf(year) else listOf(thisYear - 1, thisYear, thisYear + 1)
        return years
            .mapNotNull { runCatching { LocalDate.of(it, month, day) }.getOrNull() }
            .minByOrNull { abs(Duration.between(now, it.atTime(time).atZone(zone).toInstant()).seconds) }
    }

    /**
     * Parses pasted TEXT (e.g. copied from Claude's settings page) into windows. Unlike a
     * screenshot there are no positions, only one item per line. Claude puts a limit's reset
     * above its "N% used", ChatGPT and Gemini put it below. Section headers, plan tier
     * ("Max (20x)") and "learn more" links are ignored, and so is an amount that doesn't say
     * whether it is used or left.
     */
    fun parseText(
        text: String,
        now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<ParsedWindow> {
        // "62%" and "remaining" may be copied as two lines.
        val lines = text.replace(SPLIT_AMOUNT, "$1 ").lines().map { it.trim() }.filter { it.isNotBlank() }

        val result = mutableListOf<ParsedWindow>()
        var label: String? = null
        var reset: String? = null
        var justAdded = false // whether the latest amount was kept

        for (line in lines) {
            when {
                PCT.containsMatchIn(line) -> {
                    val pctVal = PCT.find(line)?.let { wholePercent(it.groupValues[1]) }
                    val saysUsed = USED_HINT.containsMatchIn(line)
                    justAdded = false
                    if (pctVal != null && label != null && (saysUsed || REMAINING_HINT.containsMatchIn(line))) {
                        justAdded = true
                        val used = if (saysUsed) pctVal else 100 - pctVal
                        val parsedReset = reset?.let { parseReset(it, now, zone) }
                        result += ParsedWindow(
                            label = label,
                            kind = kindFor(label),
                            usedPercent = used,
                            remainingPercent = 100 - used,
                            resetAt = parsedReset?.at,
                            resetText = reset,
                            exhausted = used >= 100,
                            resetTimeShown = parsedReset?.timeShown ?: true,
                        )
                    }
                    label = null
                    reset = null
                }
                UPDATED.containsMatchIn(line) -> Unit
                isResetLine(line) || isUnusedLine(line) || isStartsLine(line) -> {
                    if (label != null) {
                        reset = line
                    } else if (justAdded && result.last().resetText == null) {
                        // After an amount that was left out, the reset is that limit's, not this one's.
                        val parsed = parseReset(line, now, zone)
                        result[result.lastIndex] =
                            result.last().copy(resetAt = parsed?.at, resetText = line, resetTimeShown = parsed?.timeShown ?: true)
                    }
                }
                isHeaderLine(line) -> Unit // ignore section headers / links / plan tier
                else -> label = line
            }
        }
        return result
    }

    /** "99.5" → 100: Demeter shows whole percents. */
    internal fun wholePercent(number: String): Int {
        val exact = number.replace(',', '.').toDouble()
        // Only a page that says 100 or 0 means "used up" or "untouched": 99.6 stays 99, and 0.4 is 1.
        return if (exact > 0 && exact < 100) Math.round(exact).toInt().coerceIn(1, 99) else exact.toInt().coerceAtMost(100)
    }

    private fun isStartsLine(t: String) = t.contains("starts when", ignoreCase = true)

    private fun isHeaderLine(t: String): Boolean {
        val l = t.lowercase()
        return l.contains("learn more") ||
            PLAN_TIER.containsMatchIn(t) ||
            l.endsWith("limits") // "Plan usage limits", "Weekly limits" (plural header, not "limit")
    }

    /** Browser chrome / URLs that can leak into a screenshot but are never usage content. */
    private fun isChrome(t: String): Boolean {
        val l = t.lowercase()
        return l.contains("://") || l.contains(".com") || l.contains("/#") || l.startsWith("http")
    }

    private fun isResetLine(t: String) = t.contains("reset", ignoreCase = true)

    private fun isUnusedLine(t: String) =
        HAVENT_USED.containsMatchIn(t)

    // Pages write the apostrophe straight or curly, and OCR can drop it.
    private val HAVENT_USED = Regex("haven['\u2019]?t used", RegexOption.IGNORE_CASE)

    // "5 hour", "5-hour", "5h": a span of hours, never part of a model name like "GPT-4o".
    private val HOUR_SPAN = Regex("""\b\d+[\s-]*(?:hours?|hrs?|h)\b""", RegexOption.IGNORE_CASE)

    private fun kindFor(label: String): WindowKind = when {
        label.contains("session", ignoreCase = true) -> WindowKind.SESSION
        label.contains("week", ignoreCase = true) -> WindowKind.WEEKLY
        // Gemini's "Current usage" is its short rolling limit.
        label.contains("current", ignoreCase = true) -> WindowKind.SESSION
        label.contains("month", ignoreCase = true) -> WindowKind.MONTHLY
        label.contains("credit", ignoreCase = true) -> WindowKind.CREDITS
        // Codex's "5 hour usage limit" is the short window: as WEEKLY it would get a week's
        // freshness, weekly reminders and an 8-day bound on how far off its reset may be.
        HOUR_SPAN.containsMatchIn(label) -> WindowKind.SESSION
        // "All models" / model-specific rows live under Weekly limits on Claude.
        else -> WindowKind.WEEKLY
    }

    private data class Reset(val at: Instant, val timeShown: Boolean)

    /**
     * Null when the line has no reset time Demeter can stand behind — including one so far
     * off it cannot be a date at all, which must never stop the Screenshot Inbox.
     */
    private fun parseReset(text: String, now: Instant, zone: ZoneId): Reset? =
        try {
            readReset(text, now, zone)
        } catch (e: java.time.DateTimeException) {
            null
        } catch (e: ArithmeticException) {
            null
        }

    /**
     * The one rule for "resets in …", shared with pasted text. Whole days alone ("in 2 days")
     * name a day, not a time: that day's local midnight, time not shown — never now + 48h with a
     * clock time nobody gave. Anything with hours or minutes is an exact moment.
     */
    fun relativeReset(days: Long, hours: Long?, minutes: Long?, now: Instant, zone: ZoneId): Pair<Instant, Boolean>? {
        if (days > 0 && hours == null && minutes == null) {
            return now.atZone(zone).toLocalDate().plusDays(days).atStartOfDay(zone).toInstant() to false
        }
        val dur = Duration.ofDays(days).plusHours(hours ?: 0).plusMinutes(minutes ?: 0)
        return if (dur.isZero) null else now.plus(dur) to true
    }

    /**
     * A reset as a person copies it from the page: "Resets in 3 hr 5 min", or just "3 hr 5 min",
     * "Dec 31", "Thu 1:31 PM". Read by the same rules as a screenshot; the Boolean is false when
     * no time of day was given.
     */
    fun typedReset(text: String, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): Pair<Instant, Boolean>? =
        (parseReset(text, now, zone) ?: parseReset("in $text", now, zone))?.let { it.at to it.timeShown }

    private fun readReset(text: String, now: Instant, zone: ZoneId): Reset? {
        // Relative: "Resets in 58 min", "in 3 hours 40 minutes".
        if (text.contains("in ", ignoreCase = true)) {
            RESET_REL.find(text)?.let { m ->
                relativeReset(
                    days = m.groupValues[1].toLongOrNull() ?: 0,
                    hours = m.groupValues[2].toLongOrNull(),
                    minutes = m.groupValues[3].toLongOrNull(),
                    now = now,
                    zone = zone,
                )?.let { (at, shown) -> return Reset(at, timeShown = shown) }
            }
        }
        val time = timeOf(text)
        // "at 5:2A PM": a time was shown but can't be read; no reset beats a guessed midnight.
        if (time == null && CLAIMS_TIME.containsMatchIn(text)) return null
        val today = now.atZone(zone).toLocalDate()
        // A date: "Jul 21, 2026 3:50 PM", "27 Aug at 10:18", "October 31", "tomorrow at 9:00 PM".
        val date = when {
            DAY_MONTH.containsMatchIn(text) || MONTH_DAY.containsMatchIn(text) ->
                calendarDate(text, time ?: LocalTime.MIDNIGHT, now, zone) ?: return null
            text.contains("tomorrow", ignoreCase = true) -> today.plusDays(1)
            text.contains("today", ignoreCase = true) -> today
            else -> null
        }
        if (date != null) {
            return Reset(date.atTime(time ?: LocalTime.MIDNIGHT).atZone(zone).toInstant(), timeShown = time != null)
        }
        // "Resets Tue 10:59 AM" (weekday + time) or just a time: the next one after now.
        if (time == null) return null
        val dow = weekdayOf(text)
        var day = today
        if (dow != null) {
            while (day.dayOfWeek != dow) day = day.plusDays(1)
        }
        var target = day.atTime(time).atZone(zone)
        if (!target.toInstant().isAfter(now)) {
            target = target.plusDays(if (dow != null) 7 else 1)
        }
        return Reset(target.toInstant(), timeShown = true)
    }

    /** "27 Aug" (day first) or "Jul 21, 2026" / "October 31" (month first). */
    private fun calendarDate(text: String, time: LocalTime, now: Instant, zone: ZoneId): LocalDate? {
        val (day, monthName, year) = DAY_MONTH.find(text)?.destructured?.let { (d, m, y) -> Triple(d, m, y) }
            ?: MONTH_DAY.find(text)?.destructured?.let { (m, d, y) -> Triple(d, m, y) }
            ?: return null
        val month = MONTHS[monthName.lowercase().take(3)] ?: return null
        return nearestDate(month, day.toInt(), year.toIntOrNull(), time, now, zone)
    }

    private fun weekdayOf(text: String): DayOfWeek? =
        WEEKDAY.find(text)?.let { WEEKDAYS[it.groupValues[1].lowercase()] }

    /** The first "3:50 PM" / "19:18" / "3pm" style time, or null when there is none or it can't exist. */
    private fun timeOf(text: String): LocalTime? {
        val m = TIME.findAll(text).firstOrNull { it.groupValues[2].isNotEmpty() || it.groupValues[3].isNotEmpty() }
            ?: return null
        var hour = m.groupValues[1].toInt()
        val minute = m.groupValues[2].toIntOrNull() ?: 0
        val half = m.groupValues[3].lowercase()
        if (half.isNotEmpty() && hour !in 1..12) return null
        when (half) {
            "p" -> if (hour < 12) hour += 12
            "a" -> if (hour == 12) hour = 0
        }
        return if (hour in 0..23 && minute in 0..59) LocalTime.of(hour, minute) else null
    }
}
