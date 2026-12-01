package com.demeter.app.platform

import com.demeter.app.data.DemeterRepository
import com.demeter.app.data.ReminderDao
import com.demeter.app.data.ScheduledReminderEntity
import com.demeter.domain.reminder.AT_RESET_LEAD_MINUTES
import com.demeter.domain.reminder.PlannedTrigger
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

    internal companion object {
        /**
         * Routine passes that only log when they actually changed a schedule. Opening the app
         * and every saved image run one, so logging each would push real deliveries out of view.
         */
        val QUIET_REASONS = setOf("app_launch", "app_open", "delivery", "maintenance", "inbox", "new_image")

        /** Matches the domain's limit: an at-reset notice more than 12h late is dropped. */
        val AT_RESET_NOTICE_LIMIT: Duration = Duration.ofHours(12)

        /**
         * An at-reset notice quiet hours are holding. Measured from its planned time, not the
         * reset: a reset known only by its date is announced when that day ends.
         */
        fun heldAtResetNotice(entry: ScheduledReminderEntity, now: Instant): Boolean {
            if (entry.leadMinutes != AT_RESET_LEAD_MINUTES) return false
            val planned = Instant.ofEpochSecond(entry.shiftedFromEpochSec ?: entry.triggerAtEpochSec)
            return !planned.isAfter(now) && now.isBefore(planned.plus(AT_RESET_NOTICE_LIMIT))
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

        // Schedules no longer desired (rule change, reset moved, window gone) are cancelled —
        // except ones delivery must judge for itself: an alarm already due (Doze can hold it past
        // its time; cancelling it here would silently drop the reminder), and an at-reset notice
        // quiet hours are holding past its reset (later evidence may already show the next
        // period). Delivery re-reads the rule and evidence, so neither can fire wrongly.
        val leftForDelivery = active.filter { entry ->
            entry.logicalId !in desired &&
                liveRules[entry.ruleId]?.leadMinutes?.contains(entry.leadMinutes) == true &&
                entry.windowId in statesById &&
                (entry.triggerAtEpochSec <= now.epochSecond || heldAtResetNotice(entry, now))
        }
        val superseded = supersededWarnings(leftForDelivery).map { it.requestCode }.toSet()
        val rearm = leftForDelivery.map { it.requestCode }.toSet() - superseded
        for (entry in active) {
            if (entry.logicalId in desired) continue
            if (entry.requestCode in rearm) {
                // Re-arm: a boot or force-stop may have wiped it; a past time fires at once.
                alarmScheduler.schedule(entry.requestCode, Instant.ofEpochSecond(entry.triggerAtEpochSec))
                continue
            }
            alarmScheduler.cancel(entry.requestCode)
            if (entry.requestCode in superseded) {
                dao.updateScheduledState(entry.requestCode, "SUPPRESSED", "superseded by a later reminder for the same reset", null)
                repo.logEvent(
                    entry.accountId, entry.windowId, "suppressed",
                    "Reminder not sent: a later reminder for the same reset was due at the same time.",
                )
            } else {
                dao.updateScheduledState(entry.requestCode, "CANCELLED", "superseded by $reason", null)
            }
            cancelled++
        }

        // Create + arm new desired schedules; re-arm surviving ones (boot wipes alarms,
        // and setAndAllowWhileIdle on an existing PendingIntent just replaces it).
        for (trigger in desired.values) {
            val existing = activeByLogical[trigger.logicalId]
            if (existing != null) {
                // Same reminder, new planned time (quiet hours changed, or a reset now known only
                // by its date): follow the plan, so a stale time never fires.
                if (existing.triggerAtEpochSec != trigger.triggerAt.epochSecond) {
                    dao.retimeScheduled(existing.requestCode, trigger.triggerAt.epochSecond, trigger.shiftedFrom?.epochSecond)
                }
                alarmScheduler.schedule(existing.requestCode, trigger.triggerAt)
                continue
            }
            val requestCode = dao.claim(trigger) ?: continue
            alarmScheduler.schedule(requestCode, trigger.triggerAt)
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

        if (scheduled > 0 || cancelled > 0 || reason !in QUIET_REASONS) {
            repo.logEvent(
                null, null, "reconciled",
                "Schedules repaired ($reason): $scheduled created, $cancelled cancelled, ${desired.size} active.",
            )
        }
    }
}

/**
 * Records [trigger] as scheduled and returns its request code, or null when its logicalId is
 * spent. A delivered, suppressed or blocked reminder stays spent, so nothing fires twice. A
 * cancelled one never reached the user — an import moved the reset, then Undo or a correction
 * moved it back — so it is scheduled again rather than silently lost for the cycle.
 */
internal suspend fun ReminderDao.claim(trigger: PlannedTrigger): Long? {
    val rowId = insertScheduled(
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
    if (rowId > 0) return rowId
    val revived = reviveCancelled(
        trigger.logicalId, trigger.ruleId, trigger.triggerAt.epochSecond,
        trigger.resetAt.epochSecond, trigger.shiftedFrom?.epochSecond,
    )
    return if (revived > 0) scheduledByLogicalId(trigger.logicalId)?.requestCode else null
}

/**
 * After a reboot or force-stop, every overdue warning for one reset would fire at once with the
 * same text. Only the latest (smallest lead) still says something the user needs; returns the
 * others. At-reset notices are a different message and are never superseded here.
 */
internal fun supersededWarnings(overdue: List<ScheduledReminderEntity>): List<ScheduledReminderEntity> =
    overdue.filter { it.leadMinutes != AT_RESET_LEAD_MINUTES }
        .groupBy { it.windowId to it.resetAtEpochSec }
        .values
        .flatMap { forOneReset -> forOneReset.sortedBy { it.leadMinutes }.drop(1) }
