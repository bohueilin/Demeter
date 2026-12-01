package com.demeter.app.platform

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.demeter.app.MainActivity
import com.demeter.app.R
import com.demeter.domain.model.CadenceKind
import com.demeter.domain.model.MonitoredAccount
import com.demeter.domain.model.ResetCadence
import com.demeter.domain.model.UsageWindow
import com.demeter.domain.reminder.DeliveryDecision
import com.demeter.domain.reminder.ReminderIntent
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

object NotificationHelper {

    const val CHANNEL_REMINDERS = "usage_reminders"
    const val CHANNEL_SERVICE = "service_alerts"
    const val CHANNEL_CAPTURE = "automatic_updates"
    private const val NOTIFICATION_ID = 1001
    private const val CAPTURE_ID = 2001
    private val RESET_DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE, MMM d")
    const val TAG_REVIEW = "demeter:review"

    fun importTag(importId: String) = "demeter:import:$importId"

    fun ensureChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_REMINDERS,
                "Usage reminders",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "Reminders before an allowance resets"
                // Default: details hidden on the lock screen. Users own this setting
                // after creation; Android never lets us overwrite their choice.
                lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_SERVICE,
                "Service and account alerts",
                NotificationManager.IMPORTANCE_LOW,
            ).apply { description = "Connection and app status" },
        )
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_CAPTURE,
                "Automatic updates",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                // Only screenshot imports post here; updates from the Mac arrive silently.
                description = "When Demeter updates an account from a screenshot, with Undo"
                lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE
            },
        )
    }

    /**
     * Quiet confirmation that a screenshot updated an account, with one-tap Undo. Tapping it
     * opens Automatic capture, whose recent-updates list keeps the same Undo — so the tap that
     * dismisses this notification never takes the way back with it.
     */
    fun postImported(
        context: Context,
        importId: String,
        nickname: String,
        provider: com.demeter.domain.model.Provider,
        summary: String,
        readAt: Instant,
    ) {
        if (!canPost(context)) return
        val undo = PendingIntent.getBroadcast(
            context,
            importId.hashCode(),
            Intent(context, com.demeter.app.platform.capture.CaptureActionReceiver::class.java)
                .setAction(com.demeter.app.platform.capture.CaptureActionReceiver.ACTION_UNDO_IMPORT)
                .putExtra(com.demeter.app.platform.capture.CaptureActionReceiver.EXTRA_IMPORT_ID, importId),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = captureBuilder(
            context,
            title = "$nickname updated from your screenshot",
            // The figures are dated when they were true, like the in-app list: a screenshot
            // read hours after it was taken must not pass for the current reading.
            body = importedBody(summary, readAt),
            publicTitle = "Demeter updated your usage",
            openIntent = Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_DESTINATION, "capture"),
            requestCode = "open:$importId".hashCode(),
        ).addAction(R.drawable.ic_notification, "Undo", undo)
        NotificationManagerCompat.from(context).notify(importTag(importId), CAPTURE_ID, builder.build())
    }

    /**
     * One rolling notification while screenshots wait for a person to look. [waiting] is how
     * many wait in all, not just the ones this pass added, since each post replaces the last.
     */
    fun postNeedsReview(context: Context, waiting: Int) {
        if (!canPost(context)) return
        val one = waiting == 1
        val builder = captureBuilder(
            context,
            title = if (one) "A screenshot needs a quick look" else "$waiting screenshots need a quick look",
            body = if (one) {
                "Demeter read it but wasn't sure enough to apply it on its own. One tap in Review."
            } else {
                "Demeter read them but wasn't sure enough to apply them on its own. One tap each in Review."
            },
            // Nothing was applied: the locked screen must not claim an update.
            publicTitle = if (one) "Demeter has a screenshot to review" else "Demeter has screenshots to review",
            openIntent = Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_DESTINATION, "review"),
            requestCode = TAG_REVIEW.hashCode(),
        )
        NotificationManagerCompat.from(context).notify(TAG_REVIEW, CAPTURE_ID, builder.build())
    }

    /** Clears the Review notification once nothing waits there, or once Review is open. */
    fun cancelNeedsReview(context: Context) = cancel(context, TAG_REVIEW)

    /** Clears the Undo notifications of imports that no longer exist, e.g. with a deleted account. */
    fun cancelImports(context: Context, importIds: List<String>) {
        importIds.forEach { cancel(context, importTag(it)) }
    }

    fun cancel(context: Context, tag: String) {
        NotificationManagerCompat.from(context).cancel(tag, CAPTURE_ID)
    }

    /** "As of 2h ago: Weekly 40% left" — undated only when the reading is from the last minute. */
    internal fun importedBody(summary: String, readAt: Instant, now: Instant = Instant.now()): String {
        val ago = TimeFormat.agoPhrase(readAt, now)
        return if (ago == "just now") summary else "As of $ago: $summary"
    }

    /**
     * The reminder notifications showing for [accountId] (one window when [windowId] is given),
     * except [keep]. Reminder tags are [ReminderPolicy.logicalId]s: "demeter:account:window:…".
     */
    internal fun reminderTags(active: List<String?>, accountId: String, windowId: String? = null, keep: String? = null): List<String> {
        val prefix = "demeter:$accountId:" + (windowId?.let { "$it:" } ?: "")
        // A late notice for an earlier cycle (quiet hours can hold one) never retires a later
        // cycle's: older never overwrites newer.
        val keepReset = keep?.let(::resetEpochOf)
        return active.filterNotNull().filter {
            it.startsWith(prefix) && it != keep && (keepReset == null || (resetEpochOf(it) ?: Long.MIN_VALUE) <= keepReset)
        }
    }

    /** The reset epoch second in a [ReminderPolicy.logicalId] tag: "demeter:account:window:reset:lead". */
    private fun resetEpochOf(tag: String): Long? = tag.split(":").getOrNull(3)?.toLongOrNull()

    /**
     * Clears reminders that no longer hold: a deleted account's or window's (they name it and
     * its figures, and open a screen that is gone), or one window's older notices once a newer
     * one replaces them.
     */
    fun cancelReminders(context: Context, accountId: String, windowId: String? = null, keep: String? = null) {
        val nm = context.getSystemService(NotificationManager::class.java)
        val active = runCatching { nm.activeNotifications.filter { it.id == NOTIFICATION_ID } }.getOrDefault(emptyList())
        reminderTags(active.map { it.tag }, accountId, windowId, keep).forEach { nm.cancel(it, NOTIFICATION_ID) }
    }

    private fun captureBuilder(
        context: Context,
        title: String,
        body: String,
        publicTitle: String,
        openIntent: Intent,
        requestCode: Int,
    ): NotificationCompat.Builder {
        val contentIntent = PendingIntent.getActivity(
            context,
            requestCode,
            openIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val publicVersion = NotificationCompat.Builder(context, CHANNEL_CAPTURE)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(publicTitle)
            .setContentText("Unlock to view details.")
            .build()
        return NotificationCompat.Builder(context, CHANNEL_CAPTURE)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(contentIntent)
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
    }

    fun canPost(context: Context): Boolean {
        val permitted = if (Build.VERSION.SDK_INT >= 33) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        return permitted && NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    /**
     * Reminders never claim exactness and always disclose the observation time of the
     * evidence they are based on. Allowance reminders assert remaining capacity;
     * check-usage reminders only point at the reset and ask for an update.
     */
    fun postReminder(
        context: Context,
        logicalId: String,
        account: MonitoredAccount,
        window: UsageWindow,
        deliver: DeliveryDecision.Deliver,
        resetAt: Instant,
        cadence: ResetCadence,
    ) {
        val provider = account.provider
        // A reset the screen gave only by date has no honest countdown: name the day instead.
        val resetPhrase = if (window.resetTimeShown) {
            TimeFormat.untilPhrase(resetAt)
        } else {
            "on " + RESET_DAY.format(resetAt.atZone(ZoneId.systemDefault()))
        }
        val asOfPhrase = TimeFormat.agoPhrase(deliver.asOf)
        // The stored evidence names an earlier reset: this reminder is for a projected cycle.
        val projected = window.resetAt != resetAt
        val (title, body) = when (deliver.intent) {
            ReminderIntent.ALLOWANCE ->
                "${account.nickname}: ${deliver.remainingPercent}% left · resets $resetPhrase" to
                    "${window.label} (${provider.displayLabel}). Based on your update $asOfPhrase. Use it before it resets."

            ReminderIntent.CHECK_USAGE ->
                when {
                    projected ->
                        "${account.nickname}: ${window.label} resets $resetPhrase" to
                            "Projected from your fixed ${window.label.lowercase()} reset. Open your ${provider.displayLabel} usage page to see what remains."
                    deliver.remainingPercent != null ->
                        "${account.nickname}: ${window.label} resets $resetPhrase" to
                            "You had ${deliver.remainingPercent}% left as of $asOfPhrase. Open your usage page to update what remains."
                    else ->
                        "${account.nickname}: ${window.label} resets $resetPhrase" to
                            "Remaining usage is not available. Check your ${provider.displayLabel} usage and update Demeter."
                }

            ReminderIntent.RESET_HAPPENED ->
                if (cadence.kind == CadenceKind.STARTS_ON_USE) {
                    "${account.nickname}: ${window.label} period ended" to
                        "A fresh ${provider.displayLabel} allowance starts the next time you use it."
                } else {
                    // Delivery only says this once the reset has surely happened; for a reset
                    // without a time ("October 31", "in 2 days") that is the end of its day,
                    // which is why the note comes late.
                    "${account.nickname}: ${window.label} has reset" to
                        if (window.resetTimeShown) {
                            "Your ${provider.displayLabel} allowance is back."
                        } else {
                            "Your ${provider.displayLabel} allowance is back. The screen didn't show the reset time, " +
                                "so this note waited until that day was over."
                        }
                }
        }
        val action = if (deliver.intent == ReminderIntent.RESET_HAPPENED) {
            "Open ${provider.displayLabel}" to ProviderLinks.viewIntent(ProviderLinks.homeUrl(provider))
        } else {
            "Open usage page" to ProviderLinks.viewIntent(ProviderLinks.usageUrl(provider))
        }
        // One notice per window: "3d left" once "1d left" arrives, or "40% left" once the
        // reset notice says it is back, would be a finished or superseded figure on show.
        cancelReminders(context, account.id, window.id, keep = logicalId)
        // A warning's figure belongs to this cycle; it leaves the shade at the (earliest) reset.
        val expiresAt = resetAt.takeIf { deliver.intent != ReminderIntent.RESET_HAPPENED }
        post(context, logicalId, title, body, account.id, action, expiresAt)
    }

    fun postTest(context: Context) {
        post(
            context,
            "demeter:test",
            "Test reminder from Demeter",
            "This is what a reminder looks like. Delivery timing is best-effort — Android may delay it slightly.",
            accountId = null,
        )
    }

    private fun post(
        context: Context,
        tag: String,
        title: String,
        body: String,
        accountId: String?,
        action: Pair<String, Intent>? = null,
        expiresAt: Instant? = null,
    ) {
        if (!canPost(context)) return
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (accountId != null) putExtra("accountId", accountId)
        }
        val contentIntent = PendingIntent.getActivity(
            context,
            tag.hashCode(),
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        // Lock-screen privacy: the full content (nickname, percentages) is private;
        // a locked device shows only a generic line. Users can relax this per-channel
        // in Android settings, which we respect and never override.
        val publicVersion = NotificationCompat.Builder(context, CHANNEL_REMINDERS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Demeter reminder")
            .setContentText("Unlock to view details.")
            .setContentIntent(contentIntent)
            .setAutoCancel(true)
            .build()
        val builder = NotificationCompat.Builder(context, CHANNEL_REMINDERS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(contentIntent)
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
        expiresAt?.let { builder.setTimeoutAfter(java.time.Duration.between(Instant.now(), it).toMillis().coerceAtLeast(1)) }

        // One-tap path to the provider's own usage screen: a screenshot there is all the
        // Screenshot Inbox needs to update Demeter.
        action?.let { (label, target) ->
            val pending = PendingIntent.getActivity(
                context,
                "$tag:action".hashCode(),
                target,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            builder.addAction(R.drawable.ic_notification, label, pending)
        }

        // Optional "Email" action — hands this reminder to the user's mail app, pre-filled.
        // Tapping a notification action is user interaction, so opening the composer is allowed;
        // a background alarm could never do it on its own, and Demeter never sends mail itself.
        val address = EmailComposer.addressOf(context)
        if (EmailComposer.looksValid(address)) {
            val mailIntent = EmailComposer.intentFor(
                to = address,
                subject = "Demeter: $title",
                body = "$body\n\nSent from Demeter. Figures are your own recorded evidence, not provider-authoritative numbers.",
            )
            val mailPending = PendingIntent.getActivity(
                context,
                "$tag:mail".hashCode(),
                mailIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            builder.addAction(R.drawable.ic_notification, "Email", mailPending)
        }

        // Stable tag + id: a retry after a crash updates the same visible notification
        // instead of creating a duplicate.
        NotificationManagerCompat.from(context).notify(tag, NOTIFICATION_ID, builder.build())
    }
}
