package com.demeter.app.platform

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

object TimeFormat {

    private val DATE_TIME = DateTimeFormatter.ofPattern("MMM d, yyyy h:mm a", Locale.ENGLISH)
    private val DATE_ONLY = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH)
    private val TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)
    private val WEEKDAY = DateTimeFormatter.ofPattern("EEE", Locale.ENGLISH)
    private val WEEKDAY_FULL = DateTimeFormatter.ofPattern("EEEE", Locale.ENGLISH)
    private val MONTH_DAY = DateTimeFormatter.ofPattern("MMM d", Locale.ENGLISH)

    /** Absolute reset, e.g. "Jul 21, 2026 3:50 PM" (or date-only when there's no meaningful time). */
    fun resetLabel(target: Instant, zone: ZoneId = ZoneId.systemDefault()): String {
        val zdt = target.atZone(zone)
        val hasTime = zdt.hour != 0 || zdt.minute != 0
        return zdt.format(if (hasTime) DATE_TIME else DATE_ONLY)
    }

    /**
     * A parsed reset as the screen actually stated it: "Oct 31, 2026 · time not shown" when the
     * screen gave only a day ("resets on October 31", "in 2 days"), never a made-up clock time.
     */
    fun parsedResetLabel(target: Instant, timeShown: Boolean, zone: ZoneId = ZoneId.systemDefault()): String =
        if (timeShown) resetLabel(target, zone) else target.atZone(zone).format(DATE_ONLY) + " · time not shown"

    /**
     * When a limit resets, as a person would say it: "in 45 min", "in 9h 20m", "tomorrow, 1:31 PM",
     * "Tue, in 5 days", "Jan 6, in 13 days". Days are calendar days, so the count matches the
     * weekday beside it. When the screen gave only a day ("resets on October 31") the reset is
     * any time that day: it is "today" or "tomorrow", never a clock time nobody stated.
     */
    fun untilReset(
        resetAt: Instant,
        timeShown: Boolean,
        now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): String {
        if (timeShown && Duration.between(now, resetAt) < ONE_DAY) return untilPhrase(resetAt, now)
        val local = resetAt.atZone(zone)
        val days = ChronoUnit.DAYS.between(now.atZone(zone).toLocalDate(), local.toLocalDate())
        return when {
            days < 0 -> "already passed"
            days == 0L -> "today"
            days == 1L -> if (timeShown) "tomorrow, ${local.format(TIME)}" else "tomorrow"
            days < 7 -> "${local.format(WEEKDAY)}, in $days days"
            else -> "${local.format(MONTH_DAY)}, in $days days"
        }
    }

    fun untilPhrase(target: Instant, now: Instant = Instant.now()): String {
        val d = Duration.between(now, target)
        if (d.isNegative) return "already passed"
        return "in " + span(d)
    }

    /** "just now", "25 min ago", "3h 5m ago", "yesterday", "6 days ago". */
    fun agoPhrase(past: Instant, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): String {
        val d = Duration.between(past, now)
        if (d < Duration.ofMinutes(1)) return "just now"
        if (d < ONE_DAY) return span(d) + " ago"
        val days = ChronoUnit.DAYS.between(past.atZone(zone).toLocalDate(), now.atZone(zone).toLocalDate())
        return if (days <= 1) "yesterday" else "$days days ago"
    }

    /** The day of something over 24 hours ago: "yesterday", "Monday", "Dec 3". */
    fun pastDay(past: Instant, now: Instant, zone: ZoneId = ZoneId.systemDefault()): String {
        val day = past.atZone(zone).toLocalDate()
        val days = ChronoUnit.DAYS.between(day, now.atZone(zone).toLocalDate())
        return if (days <= 1) "yesterday" else day.format(if (days < 7) WEEKDAY_FULL else MONTH_DAY)
    }

    /** "45 min", "9h 20m", "1 day 3h", "5 days". */
    fun span(d: Duration): String {
        val days = d.toDays()
        val hours = d.toHours() % 24
        val minutes = (d.toMinutes() % 60).coerceAtLeast(0)
        return when {
            days >= 2 -> "$days days"
            days >= 1 -> if (hours > 0) "1 day ${hours}h" else "1 day"
            hours >= 1 -> if (minutes > 0) "${hours}h ${minutes}m" else "${hours}h"
            else -> "${minutes.coerceAtLeast(1)} min"
        }
    }

    /** "3 days, 1 day before · when it resets": warnings first, the reset notice last. */
    fun leadsDescription(leads: List<Int>): String {
        val warnings = leads.filter { it > 0 }.sortedDescending()
        return listOfNotNull(
            warnings.takeIf { it.isNotEmpty() }?.joinToString(", ") { leadPhrase(it) }?.let { "$it before" },
            "when it resets".takeIf { 0 in leads },
        ).joinToString(" · ")
    }

    /** "3 days", "1 day", "4 hours", "90 minutes". */
    fun leadPhrase(minutes: Int): String {
        fun of(n: Int, unit: String) = "$n $unit${if (n == 1) "" else "s"}"
        return when {
            minutes % (24 * 60) == 0 -> of(minutes / (24 * 60), "day")
            minutes % 60 == 0 -> of(minutes / 60, "hour")
            else -> of(minutes, "minute")
        }
    }

    private val ONE_DAY: Duration = Duration.ofDays(1)
}
