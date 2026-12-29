package com.demeter.domain.reminder

import com.demeter.domain.model.CapacityState
import com.demeter.domain.model.CyclePolicy
import com.demeter.domain.model.FreshnessPolicy
import com.demeter.domain.model.RESET_TOLERANCE
import com.demeter.domain.model.ResetCadence
import com.demeter.domain.model.UsageWindow
import com.demeter.domain.model.resetCertainBy
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/**
 * Pure, clock-injected reminder policy. Decides what SHOULD be scheduled and,
 * independently, whether a fired trigger should actually deliver. Platform
 * scheduling state is always derived from these decisions and repairable.
 */
object ReminderPolicy {

    private const val MINUTES_A_DAY = 24 * 60
    private val QUIET_FLOOR_BEFORE_RESET: Duration = Duration.ofMinutes(15)

    /** When a reminder comes for a reset known only by its date: midnight would wake people. */
    private val DATE_ONLY_MORNING: LocalTime = LocalTime.of(9, 0)

    /** An at-reset notice later than this after the reset is noise, not news. */
    private val AT_RESET_NOTICE_LIMIT: Duration = Duration.ofHours(12)

    private val RESET_CHANGED = DeliveryDecision.Suppress(
        "reset_changed",
        "The reset time changed after this reminder was scheduled.",
    )

    fun logicalId(accountId: String, windowId: String, resetAt: Instant, leadMinutes: Int): String =
        "demeter:$accountId:$windowId:${resetAt.epochSecond}:$leadMinutes"

    /**
     * The full set of triggers that should exist right now for one rule + window.
     * Deterministic: same inputs, same logical IDs. A moved reset time mints new
     * logical IDs, which naturally orphans (cancels) the old schedule. Plans against the
     * current cycle, so a projected reset renews the rule every cycle. An at-reset notice
     * that quiet hours hold past its reset stays desired until it fires.
     *
     * A reset the screen gave only by date: warnings count whole days back from that day, and
     * the at-reset notice waits until the day is over, when it is true. Both come in the morning.
     */
    fun desiredTriggers(
        rule: ReminderRule,
        window: UsageWindow,
        cadence: ResetCadence,
        now: Instant,
        zone: ZoneId,
    ): List<PlannedTrigger> {
        if (!rule.enabled) return emptyList()
        val upcoming = CyclePolicy.current(window, cadence, now, zone)
            .takeIf { it.resetCertainBy(zone)?.isAfter(now) == true }
        val justPassed = CyclePolicy.current(window, cadence, now.minus(AT_RESET_NOTICE_LIMIT), zone)
            .takeIf { it.resetCertainBy(zone)?.isAfter(now) == false && AT_RESET_LEAD_MINUTES in rule.leadMinutes }
        return justPassed?.let { plan(rule, it, listOf(AT_RESET_LEAD_MINUTES), now, zone) }.orEmpty() +
            upcoming?.let { plan(rule, it, rule.leadMinutes, now, zone) }.orEmpty()
    }

    /** Plans [leads] against [cycle], a window whose reset is known. */
    private fun plan(
        rule: ReminderRule,
        cycle: UsageWindow,
        leads: List<Int>,
        now: Instant,
        zone: ZoneId,
    ): List<PlannedTrigger> {
        val resetAt = cycle.resetAt ?: return emptyList()
        val certainBy = resetCertainBy(resetAt, cycle.resetTimeShown, zone)
        return leads.mapNotNull { lead ->
            val target = if (lead == AT_RESET_LEAD_MINUTES) certainBy else resetAt
            val nominal = if (!cycle.resetTimeShown && lead % MINUTES_A_DAY == 0) {
                // Counted in calendar days, so it is nine o'clock even when the clocks change in between.
                target.atZone(zone).toLocalDate().minusDays((lead / MINUTES_A_DAY).toLong()).atTime(DATE_ONLY_MORNING).atZone(zone).toInstant()
            } else {
                target.minus(Duration.ofMinutes(lead.toLong()))
            }
            // A passed at-reset time survives only if quiet hours moved it after now (checked below).
            if (lead != AT_RESET_LEAD_MINUTES && !nominal.isAfter(now)) return@mapNotNull null
            val (effective, shifted) = applyQuietHours(nominal, resetAt, lead, rule, zone)
            if (!effective.isAfter(now)) return@mapNotNull null
            // Long quiet hours can hold an at-reset notice past the point delivery would drop it.
            if (lead == AT_RESET_LEAD_MINUTES && effective.isAfter(certainBy.plus(AT_RESET_NOTICE_LIMIT))) {
                return@mapNotNull null
            }
            PlannedTrigger(
                logicalId = logicalId(rule.accountId, rule.windowId, resetAt, lead),
                ruleId = rule.id,
                accountId = rule.accountId,
                windowId = rule.windowId,
                leadMinutes = lead,
                triggerAt = effective,
                resetAt = resetAt,
                shiftedFrom = if (shifted) nominal else null,
            )
        }
    }

    /**
     * Quiet-hours shift: a trigger inside the quiet window moves to the quiet end,
     * but never to (or past) the 15-minutes-before-reset floor. If shifting would
     * cross the floor, the trigger fires at the floor instead. An at-reset notice is
     * informational, so it simply waits for the quiet end.
     */
    private fun applyQuietHours(
        nominal: Instant,
        resetAt: Instant,
        lead: Int,
        rule: ReminderRule,
        zone: ZoneId,
    ): Pair<Instant, Boolean> {
        val start = rule.quietStartMinuteOfDay ?: return nominal to false
        val end = rule.quietEndMinuteOfDay ?: return nominal to false
        val local = nominal.atZone(zone)
        val minuteOfDay = local.toLocalTime().toSecondOfDay() / 60
        val inQuiet = if (start <= end) {
            minuteOfDay in start until end
        } else { // window spans midnight, e.g. 22:00–07:00
            minuteOfDay >= start || minuteOfDay < end
        }
        if (!inQuiet) return nominal to false

        val endToday = local.toLocalDate().atTime(LocalTime.ofSecondOfDay(end * 60L)).atZone(zone)
        val quietEnd = if (endToday.toInstant().isAfter(nominal)) endToday else endToday.plusDays(1)
        val target = quietEnd.toInstant()
        if (lead == AT_RESET_LEAD_MINUTES) return target to true
        val floor = resetAt.minus(QUIET_FLOOR_BEFORE_RESET)
        return when {
            target.isBefore(floor) -> target to true
            floor.isAfter(nominal) -> floor to true
            else -> nominal to false // floor already behind us; keep the nominal time
        }
    }

    /**
     * Delivery-time re-evaluation, run by the alarm receiver against CURRENT
     * persisted evidence. Scheduling staleness can only suppress, never wrongly fire.
     * Pass the window as recorded; projection happens here.
     */
    fun evaluateAtDelivery(
        rule: ReminderRule,
        window: UsageWindow,
        cadence: ResetCadence,
        expectedResetAt: Instant,
        leadMinutes: Int,
        now: Instant,
        zone: ZoneId = ZoneId.systemDefault(),
    ): DeliveryDecision {
        if (!rule.enabled) {
            return DeliveryDecision.Suppress("rule_disabled", "This reminder was turned off before delivery.")
        }
        // Does the evidence, rolled forward by its cadence, still put a reset exactly here?
        val stillExpected =
            CyclePolicy.current(window, cadence, expectedResetAt.minusSeconds(1), zone).resetAt == expectedResetAt
        // A screen that showed only the date leaves that whole local day open.
        val certainBy = resetCertainBy(expectedResetAt, window.resetTimeShown, zone)

        if (leadMinutes == AT_RESET_LEAD_MINUTES) {
            // "Your allowance is back" needs the reset to have happened: the evidence still puts
            // it here, or evidence taken after it already shows the next period. The finished
            // cycle's capacity is irrelevant.
            val reported = window.resetAt
            val nextPeriodSeen = !window.observedAt.isBefore(expectedResetAt) &&
                reported != null && reported.isAfter(expectedResetAt.plus(RESET_TOLERANCE))
            if (!stillExpected && !nextPeriodSeen) return RESET_CHANGED
            if (now.isBefore(certainBy) && !nextPeriodSeen) {
                return DeliveryDecision.Suppress(
                    "not_yet",
                    "The limit may not have reset yet.",
                )
            }
            if (now.isAfter(certainBy.plus(AT_RESET_NOTICE_LIMIT))) {
                return DeliveryDecision.Suppress(
                    "too_late",
                    "It reset more than 12 hours ago.",
                )
            }
            return DeliveryDecision.Deliver(ReminderIntent.RESET_HAPPENED, window.observedAt, null)
        }

        // Delivered after its reset: either that reset happened as planned, or evidence moved it.
        if (!expectedResetAt.isAfter(now)) {
            return when {
                !stillExpected -> RESET_CHANGED
                now.isBefore(certainBy) -> DeliveryDecision.Suppress("reset_passed", "The reset day has already begun.")
                else -> DeliveryDecision.Suppress("reset_passed", "The limit has already reset.")
            }
        }
        val current = CyclePolicy.current(window, cadence, now, zone)
        if (current.resetAt != expectedResetAt) return RESET_CHANGED
        // Nothing was observed this cycle: point at the reset, never assert what remains.
        if (current.projection != null) {
            return DeliveryDecision.Deliver(ReminderIntent.CHECK_USAGE, window.observedAt, null)
        }

        return when (val cap = window.capacity) {
            is CapacityState.Exhausted ->
                DeliveryDecision.Suppress("exhausted", "This limit is used up.")

            is CapacityState.Known -> {
                if (cap.remainingPercent <= 0) {
                    return DeliveryDecision.Suppress("exhausted", "This limit is used up.")
                }
                if (cap.remainingPercent < rule.minRemainingPercent) {
                    return DeliveryDecision.Suppress(
                        "below_threshold",
                        "Only ${cap.remainingPercent}% is left, less than the ${rule.minRemainingPercent}% you chose.",
                    )
                }
                val current = FreshnessPolicy.isCurrent(window, now)
                when {
                    current ->
                        DeliveryDecision.Deliver(ReminderIntent.ALLOWANCE, window.observedAt, cap.remainingPercent)

                    rule.evidencePolicy == EvidencePolicy.CURRENT_ONLY ->
                        DeliveryDecision.Suppress(
                            "evidence_too_old",
                            "The number may be out of date.",
                        )

                    else ->
                        DeliveryDecision.Deliver(ReminderIntent.CHECK_USAGE, window.observedAt, cap.remainingPercent)
                }
            }

            is CapacityState.UnknownLimit ->
                if (rule.remindWhenUnknown) {
                    DeliveryDecision.Deliver(ReminderIntent.CHECK_USAGE, window.observedAt, null)
                } else {
                    DeliveryDecision.Suppress(
                        "remaining_unknown",
                        "The amount left isn't known.",
                    )
                }
        }
    }
}
