package com.demeter.app.platform

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.demeter.app.DemeterApp
import com.demeter.app.platform.widget.UsageWidget
import com.demeter.app.ui.screens.isFullReset
import com.demeter.domain.reminder.DeliveryDecision
import com.demeter.domain.reminder.ReminderPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/**
 * Fired by AlarmManager. Does bounded local work only: re-evaluates full eligibility
 * from current Room state, then posts or suppresses. Scheduling staleness can only
 * suppress, never wrongly fire.
 */
class ReminderAlarmReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_REMINDER = "com.demeter.app.REMINDER"
        const val EXTRA_REQUEST_CODE = "requestCode"
        private val ON_TIME_BAND: Duration = Duration.ofMinutes(15)
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_REMINDER) return
        val requestCode = intent.getLongExtra(EXTRA_REQUEST_CODE, -1)
        if (requestCode < 0) return
        val app = context.applicationContext as DemeterApp
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                deliver(app, requestCode)
                // A reminder alarm often marks a reset, the moment the widget's figure stops
                // being current: redraw it now rather than at its next periodic refresh.
                UsageWidget.refresh(app)
            } catch (t: Throwable) {
                // A delivery failure must never crash the process; record it so the
                // audit trail stays honest instead of silently losing a reminder.
                runCatching {
                    app.container.repository.logEvent(
                        null, null, "delivery_error",
                        "A reminder could not be shown (${t.javaClass.simpleName}). Demeter will try again when you open it.",
                    )
                }
            } finally {
                pending.finish()
            }
        }
    }

    private suspend fun deliver(app: DemeterApp, requestCode: Long) {
        val repo = app.container.repository
        val dao = repo.reminderDao
        val now = Instant.now()
        val zone = ZoneId.systemDefault()

        val entry = dao.scheduledByRequestCode(requestCode) ?: return
        if (entry.state != "SCHEDULED") return

        val rule = repo.ruleById(entry.ruleId)
        val state = repo.windowStateFor(entry.windowId)
        val window = state?.window
        val accountEntity = app.container.db.accountDao().account(entry.accountId)

        if (rule == null || state == null || window == null || accountEntity == null) {
            dao.updateScheduledState(requestCode, "CANCELLED", "data removed before delivery", null)
            repo.logEvent(entry.accountId, entry.windowId, "suppressed", "A reminder was cancelled because its tool or limit was removed.")
            return
        }

        val decision = ReminderPolicy.evaluateAtDelivery(
            rule = rule,
            window = window,
            cadence = state.cadence,
            expectedResetAt = Instant.ofEpochSecond(entry.resetAtEpochSec),
            leadMinutes = entry.leadMinutes,
            now = now,
            zone = zone,
        )

        when (decision) {
            is DeliveryDecision.Deliver -> {
                if (!NotificationHelper.canPost(app)) {
                    dao.updateScheduledState(requestCode, "BLOCKED", "notifications_disabled", null)
                    repo.logEvent(
                        entry.accountId, entry.windowId, "blocked",
                        "A reminder could not appear: notifications are off for Demeter.",
                    )
                    return
                }
                val domainAccount = com.demeter.domain.model.MonitoredAccount(
                    id = accountEntity.id,
                    provider = com.demeter.domain.model.Provider.valueOf(accountEntity.provider),
                    nickname = accountEntity.nickname,
                    createdAt = Instant.ofEpochSecond(accountEntity.createdAtEpochSec),
                )
                NotificationHelper.postReminder(
                    app, entry.logicalId, domainAccount, window, decision,
                    resetAt = Instant.ofEpochSecond(entry.resetAtEpochSec),
                    cadence = state.cadence,
                )
                dao.updateScheduledState(requestCode, "DELIVERED", null, now.epochSecond)
                val plannedAt = Instant.ofEpochSecond(entry.triggerAtEpochSec)
                val delay = Duration.between(plannedAt, now)
                val timing = if (delay <= ON_TIME_BAND) "on time" else "${TimeFormat.span(delay)} late"
                repo.logEvent(
                    entry.accountId, entry.windowId, "delivered",
                    if (entry.leadMinutes == 0) {
                        "Reminder sent $timing: ${if (isFullReset(window)) "the extra reset has expired" else "the limit has reset"}."
                    } else {
                        "Reminder sent $timing, ${TimeFormat.leadPhrase(entry.leadMinutes)} before the reset."
                    },
                )
            }

            is DeliveryDecision.Suppress -> {
                dao.updateScheduledState(requestCode, "SUPPRESSED", decision.reasonCode, null)
                repo.logEvent(entry.accountId, entry.windowId, "suppressed", "Reminder not sent: ${decision.reason}")
            }
        }
        // A delivery near a reset is the natural moment to plan the next projected cycle.
        app.container.reconciler.reconcile("delivery")
    }
}

/**
 * Recomputes all future reminders from persisted rules after boot, app update, or
 * clock/time-zone change. Old platform alarm state is never trusted.
 */
class BootAndTimeReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val reason = when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> "boot"
            Intent.ACTION_MY_PACKAGE_REPLACED -> "app_update"
            Intent.ACTION_TIME_CHANGED -> "time_changed"
            Intent.ACTION_TIMEZONE_CHANGED -> "timezone_changed"
            else -> return
        }
        val app = context.applicationContext as DemeterApp
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                app.container.reconciler.reconcile(reason)
            } finally {
                pending.finish()
            }
        }
    }
}
