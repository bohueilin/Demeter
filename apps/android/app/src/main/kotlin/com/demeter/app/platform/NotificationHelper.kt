package com.demeter.app.platform

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.demeter.app.MainActivity
import com.demeter.app.R
import com.demeter.app.ui.screens.isFullReset
import com.demeter.app.ui.screens.isSideQuota
import com.demeter.app.ui.screens.percentLeft
import com.demeter.domain.model.CadenceKind
import com.demeter.domain.model.MonitoredAccount
import com.demeter.domain.model.ResetCadence
import com.demeter.domain.model.SourceType
import com.demeter.domain.model.UsageWindow
import com.demeter.domain.reminder.DeliveryDecision
import com.demeter.domain.reminder.ReminderIntent
import java.time.Instant
import java.time.ZoneId

object NotificationHelper {

    const val CHANNEL_REMINDERS = "usage_reminders"
    const val CHANNEL_CAPTURE = "automatic_updates"
    private const val NOTIFICATION_ID = 1001
    private const val CAPTURE_ID = 2001
    const val TAG_REVIEW = "demeter:review"

    fun importTag(importId: String) = "demeter:import:$importId"

    fun ensureChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_REMINDERS,
                "Reminders",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "Before a limit resets, and when it has"
                // Default: details hidden on the lock screen. Users own this setting
                // after creation; Android never lets us overwrite their choice.
                lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE
            },
        )
        // Earlier versions made this one and never used it.
        nm.deleteNotificationChannel("service_alerts")
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_CAPTURE,
                "Updates from screenshots",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                // Only screenshots post here; updates from the Mac arrive silently.
                description = "When Demeter reads a screenshot by itself, with Undo"
                lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE
            },
        )
    }

    /** Android's own notification page for Demeter: the way back once a person said no. */
    fun openSettings(context: Context) {
        context.startActivity(
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
        )
    }

    /**
     * Quiet confirmation that a screenshot updated a tool, with one-tap Undo. Tapping it opens
     * "Read new screenshots", whose list keeps the same Undo, so the tap that dismisses this
     * notification never takes the way back with it.
     */
    fun postImported(
        context: Context,
        importId: String,
        nickname: String,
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
            title = "$nickname updated",
            // The figures are dated when they were true, like the in-app list: a screenshot
            // read hours after it was taken must not pass for the current reading.
            body = importedBody(summary, readAt),
            publicTitle = "Demeter updated your numbers",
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
        val title = if (waiting == 1) "A picture needs a look" else "$waiting pictures need a look"
        val builder = captureBuilder(
            context,
            title = title,
            body = "Demeter read it but isn't sure. Tap to check the numbers.",
            publicTitle = title,
            openIntent = Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_DESTINATION, "review"),
            requestCode = TAG_REVIEW.hashCode(),
        )
        NotificationManagerCompat.from(context).notify(TAG_REVIEW, CAPTURE_ID, builder.build())
    }

    /** Clears the Review notification once nothing waits there, or once Review is open. */
    fun cancelNeedsReview(context: Context) = cancel(context, TAG_REVIEW)

    /** Clears the Undo notifications of updates that no longer exist, e.g. of a removed tool. */
    fun cancelImports(context: Context, importIds: List<String>) {
        importIds.forEach { cancel(context, importTag(it)) }
    }

    fun cancel(context: Context, tag: String) {
        NotificationManagerCompat.from(context).cancel(tag, CAPTURE_ID)
    }

    /** Always dated: a later screenshot of the notification must not pass for a new reading. */
    internal fun importedBody(summary: String, readAt: Instant, now: Instant = Instant.now()): String =
        "Checked ${TimeFormat.agoPhrase(readAt, now)}: $summary"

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
     * A reminder's title and text. The reminder page previews it with the same function, so it
     * can't promise anything else. A number is always given with its age, and is never made up.
     */
    internal fun reminderText(
        name: String,
        window: UsageWindow,
        deliver: DeliveryDecision.Deliver,
        resetAt: Instant,
        cadence: ResetCadence,
        now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): Pair<String, String> {
        val expires = isFullReset(window)
        val resets = "${if (expires) "expires" else "resets"} ${TimeFormat.untilReset(resetAt, window.resetTimeShown, now, zone)}"
        val left = deliver.remainingPercent
        val ago = TimeFormat.agoPhrase(deliver.asOf, now, zone)
        // Only while the period it was read in still runs: quiet hours can hold this notice past that too.
        val leftSinceReset = percentLeft(window)
            .takeIf { window.resetAt?.isAfter(resetAt) == true && !window.resetHasPassed(now, zone) }
        // Gemini's usage page doesn't show Antigravity's limit; only the Mac reads it.
        val onlyMacKnows = window.source == SourceType.BRIDGE && isSideQuota(window)
        return when (deliver.intent) {
            // The amount comes first: a collapsed notification cuts a long title off.
            ReminderIntent.ALLOWANCE -> "$name: $left% left · $resets" to "${window.label}, checked $ago. Use it before it ${if (expires) "expires" else "resets"}."
            ReminderIntent.CHECK_USAGE -> "$name (${window.label}) $resets" to when {
                // The number on record is from before an earlier reset, so it says nothing now.
                window.resetAt != resetAt || left == null ->
                    if (onlyMacKnows) "Open Demeter to check for a newer number." else "Take a screenshot of its usage page to see what is left."
                else -> "You had $left% left $ago. " +
                    if (onlyMacKnows) "Open Demeter to check for a newer number." else "Take a new screenshot to see what is left now."
            }
            ReminderIntent.RESET_HAPPENED -> "$name (${window.label}) has ${if (expires) "expired" else "reset"}" to when {
                leftSinceReset != null -> "$leftSinceReset% left, checked $ago."
                cadence.kind == CadenceKind.STARTS_ON_USE -> "A new period starts when you next use it."
                onlyMacKnows -> "Open Demeter to check for a newer number."
                else -> "Take a screenshot of its usage page to see what you have now."
            }
        }
    }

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
        val (title, body) = reminderText(account.nickname, window, deliver, resetAt, cadence)
        // The button does what the text asks: a screenshot of the usage page, or using the tool.
        val action = if ("screenshot" in body) {
            "Open ${provider.displayLabel} usage page" to ProviderLinks.viewIntent(ProviderLinks.usageUrl(provider))
        } else {
            "Open ${provider.displayLabel}" to ProviderLinks.viewIntent(ProviderLinks.homeUrl(provider))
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
            "Test reminder",
            "This is what a reminder looks like. Android may deliver one a little late.",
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

        action?.let { (label, target) ->
            val pending = PendingIntent.getActivity(
                context,
                "$tag:action".hashCode(),
                target,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            builder.addAction(R.drawable.ic_notification, label, pending)
        }

        // "Email" opens the person's mail app with this reminder filled in; they press Send.
        val address = EmailComposer.addressOf(context)
        if (EmailComposer.looksValid(address)) {
            val mailIntent = EmailComposer.intentFor(
                to = address,
                subject = "Demeter: $title",
                body = "$body\n\nThese are the numbers you gave Demeter. Check the tool itself for the latest.",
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
