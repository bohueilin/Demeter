package com.demeter.app.platform

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

object TimeFormat {

    private val DATE_TIME = DateTimeFormatter.ofPattern("MMM d, yyyy h:mm a")
    private val DATE_ONLY = DateTimeFormatter.ofPattern("MMM d, yyyy")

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
     * The countdown for a window's reset. When the screen gave only a day ("resets on October
     * 31"), the reset is any time that day, so count in days — "today", "tomorrow", "in 3 days" —
     * never down to a midnight the provider never stated.
     */
    fun untilReset(
        resetAt: Instant,
        timeShown: Boolean,
        now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): String {
        if (timeShown) return untilPhrase(resetAt, now)
        val days = java.time.temporal.ChronoUnit.DAYS.between(now.atZone(zone).toLocalDate(), resetAt.atZone(zone).toLocalDate())
        return when {
            days < 0 -> "already passed"
            days == 0L -> "today"
            days == 1L -> "tomorrow"
            else -> "in $days days"
        }
    }

    fun untilPhrase(target: Instant, now: Instant = Instant.now()): String {
        val d = Duration.between(now, target)
        if (d.isNegative) return "already passed"
        return "in " + span(d)
    }

    fun agoPhrase(past: Instant, now: Instant = Instant.now()): String {
        val d = Duration.between(past, now)
        if (d.isNegative || d < Duration.ofMinutes(1)) return "just now"
        return span(d) + " ago"
    }

    fun span(d: Duration): String {
        val days = d.toDays()
        val hours = d.toHours() % 24
        val minutes = (d.toMinutes() % 60).coerceAtLeast(0)
        return when {
            days >= 2 -> "${days}d"
            days >= 1 -> "${days}d ${hours}h"
            hours >= 1 -> if (minutes > 0) "${hours}h ${minutes}m" else "${hours}h"
            else -> "${minutes.coerceAtLeast(1)}m"
        }
    }

    /** "1d before reset", or "at reset" for the lead-0 notice. */
    fun leadDescription(minutes: Int): String =
        if (minutes == 0) "at reset" else "${leadPhrase(minutes)} before reset"

    /** "3d, 1d before reset · at reset" — warnings first, the reset notice last. */
    fun leadsDescription(leads: List<Int>): String {
        val warnings = leads.filter { it > 0 }.sortedDescending()
        return listOfNotNull(
            warnings.takeIf { it.isNotEmpty() }?.joinToString(", ") { leadPhrase(it) }?.let { "$it before reset" },
            "at reset".takeIf { 0 in leads },
        ).joinToString(" · ")
    }

    fun leadPhrase(minutes: Int): String = when {
        minutes % (24 * 60) == 0 -> "${minutes / (24 * 60)}d"
        minutes % 60 == 0 -> "${minutes / 60}h"
        else -> "${minutes}m"
    }
}
