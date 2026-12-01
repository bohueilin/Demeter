package com.demeter.app.platform

import com.demeter.app.data.DemeterRepository
import com.demeter.app.data.ScheduledReminderEntity
import com.demeter.domain.reminder.AT_RESET_LEAD_MINUTES
import com.demeter.domain.reminder.ReminderPolicy
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/**
 * The single reconciliation path. Recomputes the full desired reminder schedule from
 * persisted rules + latest evidence, diffs it against the scheduled_reminders table,
 * and repairs platform alarms. Idempotent: running it twice changes nothing. Old
 * PendingIntent state is never treated as authoritative — every entry point (app
 * launch, boot, package update, time/zone change, data change) funnels through here.
 */
class Reconciler(
    private val repo: DemeterRepository,
    private val alarmScheduler: AlarmScheduler,
) {

    private companion object {
        /** Routine passes that only log when they actually changed a schedule. */
        val QUIET_REASONS = setOf("app_launch", "delivery", "maintenance", "inbox")

        /** Matches the domain's limit: an at-reset notice more than 12h late is dropped. */
        val AT_RESET_NOTICE_LIMIT: Duration = Duration.ofHours(12)

        fun heldAtResetNotice(entry: ScheduledReminderEntity, now: Instant): Boolean {
            if (entry.leadMinutes != AT_RESET_LEAD_MINUTES) return false
            val resetAt = Instant.ofEpochSecond(entry.resetAtEpochSec)
            return !resetAt.isAfter(now) && now.isBefore(resetAt.plus(AT_RESET_NOTICE_LIMIT))
        }
    }

    suspend fun reconcile(reason: String) {
        val now = Instant.now()
        val zone = ZoneId.systemDefault()
        val rules = repo.rulesOnce()
        val statesById = repo.windowStatesOnce().associateBy { it.window.id }
        val dao = repo.reminderDao

        val desired = rules.flatMap { rule ->
            val state = statesById[rule.windowId] ?: return@flatMap emptyList()
            ReminderPolicy.desiredTriggers(rule, state.window, state.cadence, now, zone)
        }.associateBy { it.logicalId }

        val active = dao.activeScheduled()
        val activeByLogical = active.associateBy { it.logicalId }

        var scheduled = 0
        var cancelled = 0
        val liveRules = rules.filter { it.enabled }.associateBy { it.id }

        // Cancel schedules no longer desired (rule change, reset moved, window gone) — except
        // ones delivery must judge for itself: an alarm already due (Doze can hold it past its
        // time; cancelling it here would silently drop the reminder), and an at-reset notice
        // quiet hours are holding past its reset (later evidence may already show the next
        // period). Delivery re-reads the rule and evidence, so neither can fire wrongly.
        for (entry in active) {
            if (entry.logicalId in desired) continue
            val stillWanted = liveRules[entry.ruleId]?.leadMinutes?.contains(entry.leadMinutes) == true
            val leftForDelivery = stillWanted && entry.windowId in statesById &&
                (entry.triggerAtEpochSec <= now.epochSecond || heldAtResetNotice(entry, now))
            if (leftForDelivery) {
                // Re-arm: a boot or force-stop may have wiped it; a past time fires at once.
                alarmScheduler.schedule(entry.requestCode, Instant.ofEpochSecond(entry.triggerAtEpochSec))
                continue
            }
            alarmScheduler.cancel(entry.requestCode)
            dao.updateScheduledState(entry.requestCode, "CANCELLED", "superseded by $reason", null)
            cancelled++
        }

        // Create + arm new desired schedules; re-arm surviving ones (boot wipes alarms,
        // and setAndAllowWhileIdle on an existing PendingIntent just replaces it).
        for (trigger in desired.values) {
            val existing = activeByLogical[trigger.logicalId]
            if (existing != null) {
                alarmScheduler.schedule(existing.requestCode, Instant.ofEpochSecond(existing.triggerAtEpochSec))
                continue
            }
            // A logicalId that was already delivered/suppressed/cancelled stays consumed:
            // the unique index makes this insert a no-op, so reminders never re-fire.
            val rowId = dao.insertScheduled(
                ScheduledReminderEntity(
                    logicalId = trigger.logicalId,
                    ruleId = trigger.ruleId,
                    accountId = trigger.accountId,
                    windowId = trigger.windowId,
                    leadMinutes = trigger.leadMinutes,
                    triggerAtEpochSec = trigger.triggerAt.epochSecond,
                    resetAtEpochSec = trigger.resetAt.epochSecond,
                    shiftedFromEpochSec = trigger.shiftedFrom?.epochSecond,
                    state = "SCHEDULED",
                    reason = null,
                    deliveredAtEpochSec = null,
                ),
            )
            if (rowId > 0) {
                alarmScheduler.schedule(rowId, trigger.triggerAt)
                scheduled++
                if (trigger.shiftedFrom != null) {
                    repo.logEvent(
                        trigger.accountId, trigger.windowId, "quiet_hours_shift",
                        if (trigger.leadMinutes == AT_RESET_LEAD_MINUTES) {
                            // Held past the reset, so "before reset" would be false here.
                            "The reset falls in quiet hours, so its notice will arrive when they end " +
                                "(${TimeFormat.untilPhrase(trigger.triggerAt, now)})."
                        } else {
                            "A reminder was moved out of quiet hours to " +
                                "${TimeFormat.span(Duration.between(trigger.triggerAt, trigger.resetAt))} before reset."
                        },
                    )
                }
            }
        }

        if (scheduled > 0 || cancelled > 0 || reason !in QUIET_REASONS) {
            repo.logEvent(
                null, null, "reconciled",
                "Schedules repaired ($reason): $scheduled created, $cancelled cancelled, ${desired.size} active.",
            )
        }
    }
}
