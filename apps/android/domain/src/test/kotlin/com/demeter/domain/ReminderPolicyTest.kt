package com.demeter.domain

import com.demeter.domain.model.CadenceBasis
import com.demeter.domain.model.CadenceKind
import com.demeter.domain.model.CapacityState
import com.demeter.domain.model.ConfirmationState
import com.demeter.domain.model.ResetCadence
import com.demeter.domain.model.SourceType
import com.demeter.domain.model.UsageWindow
import com.demeter.domain.model.WindowKind
import com.demeter.domain.reminder.AT_RESET_LEAD_MINUTES
import com.demeter.domain.reminder.DeliveryDecision
import com.demeter.domain.reminder.EvidencePolicy
import com.demeter.domain.reminder.ReminderIntent
import com.demeter.domain.reminder.ReminderPolicy
import com.demeter.domain.reminder.ReminderRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

class ReminderPolicyTest {

    private val zone = ZoneId.of("America/New_York")
    private val now: Instant = Instant.parse("2026-07-12T12:00:00Z")

    private fun rule(
        leads: List<Int> = listOf(240, 60),
        policy: EvidencePolicy = EvidencePolicy.LAST_KNOWN,
        remindWhenUnknown: Boolean = false,
        threshold: Int = 10,
        quietStart: Int? = null,
        quietEnd: Int? = null,
        enabled: Boolean = true,
    ) = ReminderRule(
        id = "rule1", accountId = "acct1", windowId = "win1",
        leadMinutes = leads, evidencePolicy = policy,
        remindWhenUnknown = remindWhenUnknown, minRemainingPercent = threshold,
        quietStartMinuteOfDay = quietStart, quietEndMinuteOfDay = quietEnd,
        enabled = enabled,
    )

    private fun window(
        capacity: CapacityState = CapacityState.Known(60),
        resetAt: Instant? = now.plus(Duration.ofHours(8)),
        observedAt: Instant = now.minus(Duration.ofMinutes(10)),
        duration: Duration? = Duration.ofHours(5),
    ) = UsageWindow(
        id = "win1", accountId = "acct1", label = "Session",
        kind = WindowKind.SESSION, capacity = capacity, resetAt = resetAt,
        windowDuration = duration, observedAt = observedAt,
        source = SourceType.MANUAL, confirmation = ConfirmationState.USER_EDITED,
    )

    @Test
    fun `desired triggers created for each future lead time with deterministic ids`() {
        val triggers = ReminderPolicy.desiredTriggers(rule(), window(), ResetCadence.UNKNOWN, now, zone)
        assertEquals(2, triggers.size)
        val resetEpoch = window().resetAt!!.epochSecond
        assertEquals("demeter:acct1:win1:$resetEpoch:240", triggers[0].logicalId)
        assertEquals(window().resetAt!!.minus(Duration.ofMinutes(240)), triggers[0].triggerAt)
    }

    @Test
    fun `past lead times are skipped`() {
        // reset in 2h: the 4h lead is already in the past, only the 1h lead remains
        val w = window(resetAt = now.plus(Duration.ofHours(2)))
        val triggers = ReminderPolicy.desiredTriggers(rule(), w, ResetCadence.UNKNOWN, now, zone)
        assertEquals(listOf(60), triggers.map { it.leadMinutes })
    }

    @Test
    fun `no triggers when reset unknown or rule disabled`() {
        assertTrue(ReminderPolicy.desiredTriggers(rule(), window(resetAt = null), ResetCadence.UNKNOWN, now, zone).isEmpty())
        assertTrue(ReminderPolicy.desiredTriggers(rule(enabled = false), window(), ResetCadence.UNKNOWN, now, zone).isEmpty())
    }

    @Test
    fun `moved reset time changes logical ids`() {
        val w1 = window()
        val w2 = window(resetAt = now.plus(Duration.ofHours(9)))
        val ids1 = ReminderPolicy.desiredTriggers(rule(), w1, ResetCadence.UNKNOWN, now, zone).map { it.logicalId }.toSet()
        val ids2 = ReminderPolicy.desiredTriggers(rule(), w2, ResetCadence.UNKNOWN, now, zone).map { it.logicalId }.toSet()
        assertTrue(ids1.intersect(ids2).isEmpty())
    }

    @Test
    fun `quiet hours shift trigger to quiet end but never past the floor`() {
        // Trigger would land 03:00 local; quiet hours 22:00-07:00; reset 07:30 local.
        // Quiet end (07:00) is within floor (reset-15m = 07:15), so shift to 07:00.
        val resetLocal = Instant.parse("2026-07-13T11:30:00Z") // 07:30 EDT
        val w = window(resetAt = resetLocal)
        val r = rule(leads = listOf(270), quietStart = 22 * 60, quietEnd = 7 * 60) // 4.5h lead → 03:00 EDT
        val triggers = ReminderPolicy.desiredTriggers(r, w, ResetCadence.UNKNOWN, now, zone)
        assertEquals(1, triggers.size)
        assertEquals(Instant.parse("2026-07-13T11:00:00Z"), triggers[0].triggerAt) // 07:00 EDT
        assertEquals(Instant.parse("2026-07-13T07:00:00Z"), triggers[0].shiftedFrom) // 03:00 EDT
    }

    @Test
    fun `delivery with current evidence is an allowance reminder`() {
        val d = ReminderPolicy.evaluateAtDelivery(rule(), window(), ResetCadence.UNKNOWN, window().resetAt!!, 60, now)
        val deliver = d as DeliveryDecision.Deliver
        assertEquals(ReminderIntent.ALLOWANCE, deliver.intent)
        assertEquals(60, deliver.remainingPercent)
    }

    @Test
    fun `delivery with stale evidence downgrades to check-usage under last-known policy`() {
        val stale = window(observedAt = now.minus(Duration.ofHours(20)))
        val d = ReminderPolicy.evaluateAtDelivery(rule(), stale, ResetCadence.UNKNOWN, stale.resetAt!!, 60, now)
        val deliver = d as DeliveryDecision.Deliver
        assertEquals(ReminderIntent.CHECK_USAGE, deliver.intent)
    }

    @Test
    fun `delivery with stale evidence suppresses under current-only policy`() {
        val stale = window(observedAt = now.minus(Duration.ofHours(20)))
        val d = ReminderPolicy.evaluateAtDelivery(rule(policy = EvidencePolicy.CURRENT_ONLY), stale, ResetCadence.UNKNOWN, stale.resetAt!!, 60, now)
        assertEquals("evidence_too_old", (d as DeliveryDecision.Suppress).reasonCode)
    }

    @Test
    fun `exhausted and below-threshold suppress`() {
        val exhausted = window(capacity = CapacityState.Exhausted)
        assertEquals(
            "exhausted",
            (ReminderPolicy.evaluateAtDelivery(rule(), exhausted, ResetCadence.UNKNOWN, exhausted.resetAt!!, 60, now) as DeliveryDecision.Suppress).reasonCode,
        )
        val low = window(capacity = CapacityState.Known(5))
        assertEquals(
            "below_threshold",
            (ReminderPolicy.evaluateAtDelivery(rule(), low, ResetCadence.UNKNOWN, low.resetAt!!, 60, now) as DeliveryDecision.Suppress).reasonCode,
        )
    }

    @Test
    fun `unknown remaining respects the explicit opt-in`() {
        val unknown = window(capacity = CapacityState.UnknownLimit())
        val suppressed = ReminderPolicy.evaluateAtDelivery(rule(), unknown, ResetCadence.UNKNOWN, unknown.resetAt!!, 60, now)
        assertEquals("remaining_unknown", (suppressed as DeliveryDecision.Suppress).reasonCode)

        val opted = ReminderPolicy.evaluateAtDelivery(rule(remindWhenUnknown = true), unknown, ResetCadence.UNKNOWN, unknown.resetAt!!, 60, now)
        val deliver = opted as DeliveryDecision.Deliver
        assertEquals(ReminderIntent.CHECK_USAGE, deliver.intent)
        assertNull(deliver.remainingPercent)
    }

    @Test
    fun `changed or passed reset suppresses at delivery`() {
        val w = window()
        val changed = ReminderPolicy.evaluateAtDelivery(rule(), w, ResetCadence.UNKNOWN, w.resetAt!!.plusSeconds(600), 60, now)
        assertEquals("reset_changed", (changed as DeliveryDecision.Suppress).reasonCode)

        val passed = window(resetAt = now.minusSeconds(60))
        val d = ReminderPolicy.evaluateAtDelivery(rule(), passed, ResetCadence.UNKNOWN, passed.resetAt!!, 60, now)
        assertEquals("reset_passed", (d as DeliveryDecision.Suppress).reasonCode)
    }

    // ---- reset schedule engine: projected cycles and at-reset notices ----

    private val week: Duration = Duration.ofDays(7)
    private val claudeWeekly = ResetCadence(CadenceKind.FIXED_ANCHOR, week, CadenceBasis.VENDOR_DOCUMENTED)

    private fun weekly(
        capacity: CapacityState = CapacityState.Known(60),
        resetAt: Instant,
        observedAt: Instant,
    ) = UsageWindow(
        id = "win1", accountId = "acct1", label = "Weekly",
        kind = WindowKind.WEEKLY, capacity = capacity, resetAt = resetAt,
        windowDuration = week, observedAt = observedAt,
        source = SourceType.SCREENSHOT, confirmation = ConfirmationState.UNREVIEWED,
    )

    private fun suppressReason(d: DeliveryDecision) = (d as DeliveryDecision.Suppress).reasonCode

    @Test
    fun `at-reset lead plans a trigger exactly at the reset`() {
        val w = window()
        val triggers = ReminderPolicy.desiredTriggers(rule(leads = listOf(60, AT_RESET_LEAD_MINUTES)), w, ResetCadence.UNKNOWN, now, zone)
        assertEquals(listOf(60, AT_RESET_LEAD_MINUTES), triggers.map { it.leadMinutes })
        val atReset = triggers[1]
        assertEquals(w.resetAt, atReset.triggerAt)
        assertNull(atReset.shiftedFrom)
        assertEquals("demeter:acct1:win1:${w.resetAt!!.epochSecond}:0", atReset.logicalId)
    }

    @Test
    fun `at-reset notice in quiet hours waits for the quiet end while warnings keep the floor`() {
        // Reset 05:00 EDT; quiet hours 22:00-07:00.
        val reset = Instant.parse("2026-07-13T09:00:00Z")
        val r = rule(leads = listOf(60, AT_RESET_LEAD_MINUTES), quietStart = 22 * 60, quietEnd = 7 * 60)
        val triggers = ReminderPolicy.desiredTriggers(r, window(resetAt = reset), ResetCadence.UNKNOWN, now, zone)
        assertEquals(2, triggers.size)
        // The 1h warning (04:00) cannot wait for 07:00 — it fires at the 15-minute floor, 04:45.
        assertEquals(Instant.parse("2026-07-13T08:45:00Z"), triggers[0].triggerAt)
        assertEquals(Instant.parse("2026-07-13T08:00:00Z"), triggers[0].shiftedFrom)
        // The at-reset notice is informational: it simply waits for 07:00, after the reset.
        assertEquals(Instant.parse("2026-07-13T11:00:00Z"), triggers[1].triggerAt)
        assertEquals(reset, triggers[1].shiftedFrom)
        assertEquals(reset, triggers[1].resetAt)
    }

    @Test
    fun `an at-reset notice held by quiet hours stays desired after its reset passes`() {
        // Reset 05:00 EDT; quiet hours 22:00-07:00; reconciling at 06:00 EDT must not cancel the 07:00 notice.
        val reset = Instant.parse("2026-07-13T09:00:00Z")
        val sixAm = Instant.parse("2026-07-13T10:00:00Z")
        val r = rule(leads = listOf(60, AT_RESET_LEAD_MINUTES), quietStart = 22 * 60, quietEnd = 7 * 60)
        val held = "demeter:acct1:win1:${reset.epochSecond}:0"

        val recorded = ReminderPolicy.desiredTriggers(r, window(resetAt = reset), ResetCadence.UNKNOWN, sixAm, zone)
        assertEquals(listOf(held), recorded.map { it.logicalId })
        assertEquals(Instant.parse("2026-07-13T11:00:00Z"), recorded[0].triggerAt)
        assertEquals(reset, recorded[0].shiftedFrom)
        assertEquals(reset, recorded[0].resetAt)

        // A projectable cadence keeps the held notice alongside next week's schedule.
        val w = weekly(resetAt = reset, observedAt = reset.minus(Duration.ofDays(2)))
        val next = reset.plus(week)
        val projected = ReminderPolicy.desiredTriggers(r, w, claudeWeekly, sixAm, zone)
        assertEquals(
            listOf(held, "demeter:acct1:win1:${next.epochSecond}:60", "demeter:acct1:win1:${next.epochSecond}:0"),
            projected.map { it.logicalId },
        )
        assertEquals(Instant.parse("2026-07-13T11:00:00Z"), projected[0].triggerAt)

        // The same reset projected from last week's reading is held the same way.
        val lastWeek = weekly(resetAt = reset.minus(week), observedAt = reset.minus(Duration.ofDays(9)))
        assertEquals(held, ReminderPolicy.desiredTriggers(r, lastWeek, claudeWeekly, sixAm, zone)[0].logicalId)
    }

    @Test
    fun `a passed reset plans nothing unless quiet hours still hold its at-reset notice`() {
        val reset = Instant.parse("2026-07-13T09:00:00Z") // 05:00 EDT
        val sixAm = Instant.parse("2026-07-13T10:00:00Z")
        // No quiet hours: the notice was due at the reset, so a later reconcile must not fire it late.
        assertTrue(
            ReminderPolicy.desiredTriggers(rule(leads = listOf(AT_RESET_LEAD_MINUTES)), window(resetAt = reset), ResetCadence.UNKNOWN, sixAm, zone)
                .isEmpty(),
        )
        // Warnings for a passed reset are never planned, even in quiet hours.
        assertTrue(
            ReminderPolicy.desiredTriggers(rule(leads = listOf(60), quietStart = 22 * 60, quietEnd = 7 * 60), window(resetAt = reset), ResetCadence.UNKNOWN, sixAm, zone)
                .isEmpty(),
        )
        // Once the quiet end passes, the held notice is no longer desired.
        val r = rule(leads = listOf(AT_RESET_LEAD_MINUTES), quietStart = 22 * 60, quietEnd = 7 * 60)
        assertTrue(ReminderPolicy.desiredTriggers(r, window(resetAt = reset), ResetCadence.UNKNOWN, Instant.parse("2026-07-13T11:00:01Z"), zone).isEmpty())
        // Quiet hours that would hold it past twelve hours drop it after the reset, too.
        val long = rule(leads = listOf(AT_RESET_LEAD_MINUTES), quietStart = 19 * 60, quietEnd = 8 * 60)
        val evening = Instant.parse("2026-07-12T23:00:00Z") // 19:00 EDT; quiet ends 13 hours later
        assertTrue(ReminderPolicy.desiredTriggers(long, window(resetAt = evening), ResetCadence.UNKNOWN, evening.plus(Duration.ofHours(1)), zone).isEmpty())
    }

    @Test
    fun `an at-reset notice that quiet hours would hold past twelve hours is not planned`() {
        val r = rule(leads = listOf(AT_RESET_LEAD_MINUTES), quietStart = 19 * 60, quietEnd = 8 * 60)
        // Reset 19:00 EDT; quiet ends 08:00 the next day, 13 hours later — delivery would call it too late.
        val early = window(resetAt = Instant.parse("2026-07-12T23:00:00Z"))
        assertTrue(ReminderPolicy.desiredTriggers(r, early, ResetCadence.UNKNOWN, now, zone).isEmpty())
        // Reset 20:00 EDT; 08:00 is exactly 12 hours later, still on time.
        val onTime = window(resetAt = Instant.parse("2026-07-13T00:00:00Z"))
        val triggers = ReminderPolicy.desiredTriggers(r, onTime, ResetCadence.UNKNOWN, now, zone)
        assertEquals(listOf(Instant.parse("2026-07-13T12:00:00Z")), triggers.map { it.triggerAt })
    }

    @Test
    fun `triggers renew on the projected cycle once a fixed weekly reset passes`() {
        val last = now.minus(Duration.ofHours(1))
        val w = weekly(resetAt = last, observedAt = now.minus(Duration.ofDays(3)))
        val next = last.plus(week)
        val triggers = ReminderPolicy.desiredTriggers(rule(leads = listOf(24 * 60, AT_RESET_LEAD_MINUTES)), w, claudeWeekly, now, zone)
        assertEquals(listOf(next.minus(Duration.ofDays(1)), next), triggers.map { it.triggerAt })
        assertTrue(triggers.all { it.resetAt == next })
        assertEquals("demeter:acct1:win1:${next.epochSecond}:0", triggers[1].logicalId)
        // Without a projectable cadence a passed reset plans nothing.
        assertTrue(ReminderPolicy.desiredTriggers(rule(), w, ResetCadence.UNKNOWN, now, zone).isEmpty())
    }

    @Test
    fun `no triggers once projection has run out`() {
        val w = weekly(resetAt = now.minus(week.multipliedBy(8)), observedAt = now.minus(Duration.ofDays(60)))
        assertTrue(ReminderPolicy.desiredTriggers(rule(leads = listOf(60, AT_RESET_LEAD_MINUTES)), w, claudeWeekly, now, zone).isEmpty())
    }

    @Test
    fun `at-reset notice delivers when the reset arrives as recorded`() {
        val w = window()
        val d = ReminderPolicy.evaluateAtDelivery(rule(), w, ResetCadence.UNKNOWN, w.resetAt!!, AT_RESET_LEAD_MINUTES, w.resetAt!!.plusSeconds(30))
        val deliver = d as DeliveryDecision.Deliver
        assertEquals(ReminderIntent.RESET_HAPPENED, deliver.intent)
        assertEquals(w.observedAt, deliver.asOf)
        assertNull(deliver.remainingPercent)
    }

    @Test
    fun `at-reset notice ignores the finished cycle's capacity`() {
        val finished = listOf(
            window(capacity = CapacityState.Exhausted),
            window(capacity = CapacityState.Known(5)),
            window(capacity = CapacityState.UnknownLimit()),
        )
        for (w in finished) {
            val d = ReminderPolicy.evaluateAtDelivery(rule(), w, ResetCadence.UNKNOWN, w.resetAt!!, AT_RESET_LEAD_MINUTES, w.resetAt!!)
            assertEquals(w.capacity.toString(), ReminderIntent.RESET_HAPPENED, (d as DeliveryDecision.Deliver).intent)
        }
    }

    @Test
    fun `disabled at-reset rule is suppressed`() {
        val w = window()
        val d = ReminderPolicy.evaluateAtDelivery(rule(enabled = false), w, ResetCadence.UNKNOWN, w.resetAt!!, AT_RESET_LEAD_MINUTES, w.resetAt!!)
        assertEquals("rule_disabled", suppressReason(d))
    }

    @Test
    fun `at-reset notice delivers on a projected cycle`() {
        val last = now.minus(Duration.ofDays(2))
        val w = weekly(resetAt = last, observedAt = last.minus(Duration.ofDays(1)))
        val next = last.plus(week)
        val d = ReminderPolicy.evaluateAtDelivery(rule(), w, claudeWeekly, next, AT_RESET_LEAD_MINUTES, next.plusSeconds(60))
        val deliver = d as DeliveryDecision.Deliver
        assertEquals(ReminderIntent.RESET_HAPPENED, deliver.intent)
        assertEquals(w.observedAt, deliver.asOf)
        assertNull(deliver.remainingPercent)
    }

    @Test
    fun `at-reset notice more than twelve hours late is suppressed`() {
        val w = window()
        val reset = w.resetAt!!
        val limit = reset.plus(Duration.ofHours(12))
        val atLimit = ReminderPolicy.evaluateAtDelivery(rule(), w, ResetCadence.UNKNOWN, reset, AT_RESET_LEAD_MINUTES, limit)
        assertEquals(ReminderIntent.RESET_HAPPENED, (atLimit as DeliveryDecision.Deliver).intent)

        val late = ReminderPolicy.evaluateAtDelivery(rule(), w, ResetCadence.UNKNOWN, reset, AT_RESET_LEAD_MINUTES, limit.plusSeconds(1))
        val suppress = late as DeliveryDecision.Suppress
        assertEquals("too_late", suppress.reasonCode)
        assertEquals("It reset more than 12 hours ago.", suppress.reason)
    }

    @Test
    fun `at-reset notice is suppressed when evidence taken before the reset moved it`() {
        val expected = now.plus(Duration.ofHours(8))
        val moved = window(resetAt = expected.plus(Duration.ofHours(1))) // observed 10 min before `now`
        val d = ReminderPolicy.evaluateAtDelivery(rule(), moved, ResetCadence.UNKNOWN, expected, AT_RESET_LEAD_MINUTES, expected.plusSeconds(60))
        assertEquals("reset_changed", suppressReason(d))
    }

    @Test
    fun `at-reset notice delivers when evidence after the reset already shows the next period`() {
        val expected = now.minus(Duration.ofMinutes(30))
        val fresh = window(
            capacity = CapacityState.Known(100),
            resetAt = expected.plus(Duration.ofHours(5)),
            observedAt = expected.plus(Duration.ofMinutes(20)),
        )
        val d = ReminderPolicy.evaluateAtDelivery(rule(), fresh, ResetCadence.UNKNOWN, expected, AT_RESET_LEAD_MINUTES, now)
        val deliver = d as DeliveryDecision.Deliver
        assertEquals(ReminderIntent.RESET_HAPPENED, deliver.intent)
        assertEquals(fresh.observedAt, deliver.asOf)
        assertNull(deliver.remainingPercent)

        // A reading within ten minutes of the expected reset is the same reset re-read, not a new period.
        val reread = window(resetAt = expected.plus(Duration.ofMinutes(5)), observedAt = expected.plus(Duration.ofMinutes(1)))
        assertEquals(
            "reset_changed",
            suppressReason(ReminderPolicy.evaluateAtDelivery(rule(), reread, ResetCadence.UNKNOWN, expected, AT_RESET_LEAD_MINUTES, now)),
        )
    }

    @Test
    fun `projected cycle delivers a check-usage reminder regardless of opt-in and threshold`() {
        val last = now.minus(Duration.ofDays(2))
        // 5% left last cycle — below threshold — must not leak into the new cycle.
        val w = weekly(capacity = CapacityState.Known(5), resetAt = last, observedAt = last.minus(Duration.ofDays(1)))
        val next = last.plus(week)
        val rules = listOf(
            rule(),
            rule(policy = EvidencePolicy.CURRENT_ONLY, threshold = 50),
        )
        for (r in rules) {
            val d = ReminderPolicy.evaluateAtDelivery(r, w, claudeWeekly, next, 60, next.minus(Duration.ofHours(1)))
            val deliver = d as DeliveryDecision.Deliver
            assertEquals(ReminderIntent.CHECK_USAGE, deliver.intent)
            assertNull(deliver.remainingPercent)
            assertEquals(w.observedAt, deliver.asOf)
        }
    }

    @Test
    fun `a warning delivered after its reset passed says so, even when the cycle rolled on`() {
        val last = now.minus(Duration.ofDays(2))
        val w = weekly(resetAt = last, observedAt = last.minus(Duration.ofDays(1)))
        // Scheduled for the observed reset, delivered after it.
        assertEquals("reset_passed", suppressReason(ReminderPolicy.evaluateAtDelivery(rule(), w, claudeWeekly, last, 60, now)))
        // Scheduled for a projected reset, delivered after it.
        val next = last.plus(week)
        assertEquals(
            "reset_passed",
            suppressReason(ReminderPolicy.evaluateAtDelivery(rule(), w, claudeWeekly, next, 60, next.plusSeconds(300))),
        )
        // Scheduled for a time the evidence no longer projects.
        assertEquals(
            "reset_changed",
            suppressReason(ReminderPolicy.evaluateAtDelivery(rule(), w, claudeWeekly, next.plus(Duration.ofHours(2)), 60, now)),
        )
    }

    // ---- date-only resets: "Weekly limit resets on October 31" ----

    private val la: ZoneId = ZoneId.of("America/Los_Angeles") // daylight saving ends Sun Nov 1, 2026
    private val oct31: Instant = Instant.parse("2026-10-31T07:00:00Z") // 00:00 PDT, the earliest it can mean
    private val endOfOct31: Instant = Instant.parse("2026-11-01T07:00:00Z")
    private val defaultLeads = listOf(24 * 60, AT_RESET_LEAD_MINUTES)

    private fun museWeekly() =
        weekly(capacity = CapacityState.Known(63), resetAt = oct31, observedAt = Instant.parse("2026-10-27T19:00:00Z"))
            .copy(resetTimeShown = false)

    @Test
    fun `a date-only reset is announced in the morning, once its day is over`() {
        val triggers = ReminderPolicy.desiredTriggers(rule(leads = defaultLeads), museWeekly(), ResetCadence.UNKNOWN, Instant.parse("2026-10-28T19:00:00Z"), la)
        // Nine o'clock on Oct 30 (PDT), and on Nov 1 after the clocks went back (PST).
        val afterReset = Instant.parse("2026-11-01T17:00:00Z")
        assertEquals(listOf(Instant.parse("2026-10-30T16:00:00Z"), afterReset), triggers.map { it.triggerAt })
        assertTrue(triggers.all { it.resetAt == oct31 })
        // Reconciling during Oct 31, or in the night after it, keeps the notice for the morning.
        val during = ReminderPolicy.desiredTriggers(rule(leads = defaultLeads), museWeekly(), ResetCadence.UNKNOWN, Instant.parse("2026-10-31T20:00:00Z"), la)
        assertEquals(listOf("demeter:acct1:win1:${oct31.epochSecond}:0"), during.map { it.logicalId })
        assertEquals(afterReset, during.single().triggerAt)
        val night = ReminderPolicy.desiredTriggers(rule(leads = defaultLeads), museWeekly(), ResetCadence.UNKNOWN, Instant.parse("2026-11-01T09:00:00Z"), la)
        assertEquals(afterReset, night.single().triggerAt)
        // Longer quiet hours hold it further, still within twelve hours of the day's end.
        val quiet = rule(leads = defaultLeads, quietStart = 22 * 60, quietEnd = 10 * 60)
        val held = ReminderPolicy.desiredTriggers(quiet, museWeekly(), ResetCadence.UNKNOWN, Instant.parse("2026-11-01T09:00:00Z"), la)
        assertEquals(listOf(Instant.parse("2026-11-01T18:00:00Z")), held.map { it.triggerAt }) // 10:00 PST
        // Warnings of a few hours have no better time than the one they count to.
        val hours = ReminderPolicy.desiredTriggers(rule(leads = listOf(120)), museWeekly(), ResetCadence.UNKNOWN, Instant.parse("2026-10-28T19:00:00Z"), la)
        assertEquals(oct31.minus(Duration.ofHours(2)), hours.single().triggerAt)
    }

    @Test
    fun `a date-only at-reset notice never says it has reset before that day is over`() {
        val w = museWeekly()
        val early = ReminderPolicy.evaluateAtDelivery(rule(), w, ResetCadence.UNKNOWN, oct31, AT_RESET_LEAD_MINUTES, oct31.plusSeconds(5), la)
        assertEquals("not_yet", suppressReason(early))
        val atDayEnd = ReminderPolicy.evaluateAtDelivery(rule(), w, ResetCadence.UNKNOWN, oct31, AT_RESET_LEAD_MINUTES, endOfOct31, la)
        assertEquals(ReminderIntent.RESET_HAPPENED, (atDayEnd as DeliveryDecision.Deliver).intent)
        // Twelve hours after the day ended it is noise, as for a timed reset.
        val late = endOfOct31.plus(Duration.ofHours(12)).plusSeconds(1)
        assertEquals("too_late", suppressReason(ReminderPolicy.evaluateAtDelivery(rule(), w, ResetCadence.UNKNOWN, oct31, AT_RESET_LEAD_MINUTES, late, la)))
        // A screen read that day already showing next week's reset proves it happened.
        val nextWeek = w.copy(resetAt = oct31.plus(week), observedAt = Instant.parse("2026-10-31T18:00:00Z"))
        val proven = ReminderPolicy.evaluateAtDelivery(rule(), nextWeek, ResetCadence.UNKNOWN, oct31, AT_RESET_LEAD_MINUTES, Instant.parse("2026-10-31T19:00:00Z"), la)
        assertEquals(ReminderIntent.RESET_HAPPENED, (proven as DeliveryDecision.Deliver).intent)
    }

    @Test
    fun `a late warning on a date-only reset day does not claim the reset happened`() {
        val d = ReminderPolicy.evaluateAtDelivery(rule(), museWeekly(), ResetCadence.UNKNOWN, oct31, 24 * 60, oct31.plus(Duration.ofHours(2)), la)
        val suppress = d as DeliveryDecision.Suppress
        assertEquals("reset_passed", suppress.reasonCode)
        assertEquals("The reset day has already begun.", suppress.reason)
    }

    @Test
    fun `a date-only warning comes at nine even when the clocks change before the reset`() {
        val nov2 = Instant.parse("2026-11-02T08:00:00Z") // 00:00 PST, the day after the clocks go back
        val limit = museWeekly().copy(resetAt = nov2)
        val triggers = ReminderPolicy.desiredTriggers(rule(leads = listOf(2 * 24 * 60)), limit, ResetCadence.UNKNOWN, Instant.parse("2026-10-29T12:00:00Z"), la)
        assertEquals(listOf(Instant.parse("2026-10-31T16:00:00Z")), triggers.map { it.triggerAt }) // 9 AM PDT
    }

    @Test
    fun `projected date-only cycles keep their calendar day across daylight saving`() {
        val learned = ResetCadence(CadenceKind.FIXED_ANCHOR, week, CadenceBasis.LEARNED)
        val nov7 = Instant.parse("2026-11-07T08:00:00Z") // 00:00 PST
        val nov2 = Instant.parse("2026-11-02T12:00:00Z")
        val triggers = ReminderPolicy.desiredTriggers(rule(leads = defaultLeads), museWeekly(), learned, nov2, la)
        assertEquals(listOf(Instant.parse("2026-11-06T17:00:00Z"), Instant.parse("2026-11-08T17:00:00Z")), triggers.map { it.triggerAt }) // 9 AM PST
        assertTrue(triggers.all { it.resetAt == nov7 })
        // Both deliver as planned: the warning for the projected cycle, the notice once Nov 7 is over.
        val warning = ReminderPolicy.evaluateAtDelivery(rule(), museWeekly(), learned, nov7, 24 * 60, triggers[0].triggerAt, la)
        assertEquals(ReminderIntent.CHECK_USAGE, (warning as DeliveryDecision.Deliver).intent)
        val notice = ReminderPolicy.evaluateAtDelivery(rule(), museWeekly(), learned, nov7, AT_RESET_LEAD_MINUTES, triggers[1].triggerAt, la)
        assertEquals(ReminderIntent.RESET_HAPPENED, (notice as DeliveryDecision.Deliver).intent)
    }

    @Test
    fun `a projectable cadence keeps the allowance logic while the observed reset is ahead`() {
        val w = weekly(resetAt = now.plus(Duration.ofHours(8)), observedAt = now.minus(Duration.ofMinutes(10)))
        val d = ReminderPolicy.evaluateAtDelivery(rule(), w, claudeWeekly, w.resetAt!!, 60, now)
        val deliver = d as DeliveryDecision.Deliver
        assertEquals(ReminderIntent.ALLOWANCE, deliver.intent)
        assertEquals(60, deliver.remainingPercent)
    }
}
