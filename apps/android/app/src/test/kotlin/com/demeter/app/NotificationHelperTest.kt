package com.demeter.app

import com.demeter.app.platform.NotificationHelper
import com.demeter.domain.model.CadenceKind
import com.demeter.domain.model.CapacityState
import com.demeter.domain.model.ConfirmationState
import com.demeter.domain.model.ResetCadence
import com.demeter.domain.model.SourceType
import com.demeter.domain.model.UsageWindow
import com.demeter.domain.model.WindowKind
import com.demeter.domain.reminder.DeliveryDecision
import com.demeter.domain.reminder.ReminderIntent
import com.demeter.domain.reminder.ReminderPolicy
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

class NotificationHelperTest {

    private val now = Instant.parse("2026-12-01T12:00:00Z")

    @Test
    fun `an automatic update always says how old its numbers are`() {
        assertEquals(
            "Checked 2h ago: Weekly 40% left",
            NotificationHelper.importedBody("Weekly 40% left", now.minusSeconds(2 * 3600), now),
        )
        assertEquals("Checked just now: Weekly 40% left", NotificationHelper.importedBody("Weekly 40% left", now.minusSeconds(20), now))
    }

    @Test
    fun `a reminder says how old its number is and never makes one up`() {
        val la = ZoneId.of("America/Los_Angeles")
        val reset = now.plus(Duration.ofHours(30)) // tomorrow 10:00 AM in Los Angeles
        val weekly = UsageWindow(
            "w", "a", "Weekly limit", WindowKind.WEEKLY, CapacityState.Known(64), reset, null,
            observedAt = now.minus(Duration.ofHours(3)), source = SourceType.SCREENSHOT, confirmation = ConfirmationState.UNREVIEWED,
        )
        fun text(
            intent: ReminderIntent,
            left: Int?,
            cadence: ResetCadence = ResetCadence.UNKNOWN,
            resetAt: Instant = reset,
            window: UsageWindow = weekly,
        ) = NotificationHelper.reminderText(
            "Claude", window, DeliveryDecision.Deliver(intent, window.observedAt, left), resetAt, cadence, now, la,
        )

        assertEquals(
            "Claude: 64% left · resets tomorrow, 10:00 AM" to "Weekly limit, checked 3h ago. Use it before it resets.",
            text(ReminderIntent.ALLOWANCE, 64),
        )
        assertEquals(
            "Claude (Weekly limit) resets tomorrow, 10:00 AM" to
                "You had 64% left 3h ago. Take a new screenshot to see what is left now.",
            text(ReminderIntent.CHECK_USAGE, 64),
        )
        // No screenshot shows the limit only the Mac reads.
        val fromMac = weekly.copy(label = "Antigravity weekly", source = SourceType.BRIDGE)
        assertEquals("You had 64% left 3h ago. Open Demeter to check for a newer number.", text(ReminderIntent.CHECK_USAGE, 64, window = fromMac).second)
        assertEquals("Open Demeter to check for a newer number.", text(ReminderIntent.RESET_HAPPENED, null, window = fromMac).second)
        // Nothing seen since an earlier reset: the old number is left out.
        assertEquals(
            "Claude (Weekly limit) resets tomorrow, 10:00 AM" to "Take a screenshot of its usage page to see what is left.",
            text(ReminderIntent.CHECK_USAGE, null),
        )
        assertEquals(
            "Claude (Weekly limit) resets Dec 9, in 8 days" to "Take a screenshot of its usage page to see what is left.",
            text(ReminderIntent.CHECK_USAGE, 64, resetAt = reset.plus(Duration.ofDays(7))),
        )
        assertEquals(
            "Claude (Weekly limit) has reset" to "Take a screenshot of its usage page to see what you have now.",
            text(ReminderIntent.RESET_HAPPENED, null),
        )
        assertEquals(
            "Claude (Weekly limit) has reset" to "A new period starts when you next use it.",
            text(ReminderIntent.RESET_HAPPENED, null, ResetCadence.UNKNOWN.copy(kind = CadenceKind.STARTS_ON_USE)),
        )
        // The new number arrived before the notice did: no one is asked for it again.
        val readSince = weekly.copy(resetAt = reset.plus(Duration.ofDays(7)), capacity = CapacityState.Known(96))
        assertEquals(
            "Claude (Weekly limit) has reset" to "96% left, checked 3h ago.",
            text(ReminderIntent.RESET_HAPPENED, null, window = readSince),
        )
    }

    @Test
    fun `a notice held by quiet hours leaves out a number from a session that has ended too`() {
        val utc = ZoneId.of("UTC")
        val announced = Instant.parse("2026-12-01T23:00:00Z")
        val session = UsageWindow(
            "w", "a", "Current session", WindowKind.SESSION, CapacityState.Known(90), resetAt = Instant.parse("2026-12-02T04:10:00Z"),
            windowDuration = null, observedAt = Instant.parse("2026-12-01T23:15:00Z"),
            source = SourceType.SCREENSHOT, confirmation = ConfirmationState.UNREVIEWED,
        )
        fun body(at: String) = NotificationHelper.reminderText(
            "Claude", session, DeliveryDecision.Deliver(ReminderIntent.RESET_HAPPENED, session.observedAt, null), announced,
            ResetCadence.UNKNOWN.copy(kind = CadenceKind.STARTS_ON_USE), Instant.parse(at), utc,
        ).second
        assertEquals("90% left, checked 4h 45m ago.", body("2026-12-02T04:00:00Z"))
        assertEquals("A new period starts when you next use it.", body("2026-12-02T07:00:00Z"))
    }

    @Test
    fun `a full reset expires, it does not reset`() {
        val utc = ZoneId.of("UTC")
        val jan6 = Instant.parse("2027-01-06T00:00:00Z")
        val extra = UsageWindow(
            "w", "a", "Full reset · Jan 6", WindowKind.CUSTOM, CapacityState.UnknownLimit(), jan6, null,
            observedAt = now, source = SourceType.SCREENSHOT, confirmation = ConfirmationState.UNREVIEWED, resetTimeShown = false,
        )
        fun text(intent: ReminderIntent, left: Int?, at: String) = NotificationHelper.reminderText(
            "ChatGPT", extra, DeliveryDecision.Deliver(intent, now, left), jan6, ResetCadence.UNKNOWN, Instant.parse(at), utc,
        )
        assertEquals(
            "ChatGPT (Full reset · Jan 6) expires tomorrow" to "Take a screenshot of its usage page to see what is left.",
            text(ReminderIntent.CHECK_USAGE, null, "2027-01-05T09:00:00Z"),
        )
        assertEquals(
            "ChatGPT (Full reset · Jan 6) has expired" to "Take a screenshot of its usage page to see what you have now.",
            text(ReminderIntent.RESET_HAPPENED, null, "2027-01-07T09:00:00Z"),
        )
        // Someone may have typed an amount for it.
        assertEquals(
            "ChatGPT: 40% left · expires tomorrow" to "Full reset · Jan 6, checked 35 days ago. Use it before it expires.",
            text(ReminderIntent.ALLOWANCE, 40, "2027-01-05T09:00:00Z"),
        )
    }

    @Test
    fun `a newer reminder retires only its own window's older notices`() {
        val reset = Instant.parse("2026-12-05T09:00:00Z")
        val keep = ReminderPolicy.logicalId("acc-1", "win-1", reset, 24 * 60)
        val older = ReminderPolicy.logicalId("acc-1", "win-1", reset, 3 * 24 * 60)
        val lastCycle = ReminderPolicy.logicalId("acc-1", "win-1", reset.minusSeconds(7 * 86400), 0)
        val otherWindow = ReminderPolicy.logicalId("acc-1", "win-2", reset, 24 * 60)
        val otherAccount = ReminderPolicy.logicalId("acc-10", "win-1", reset, 24 * 60)
        val active = listOf(keep, older, lastCycle, otherWindow, otherAccount, "demeter:test", null)

        assertEquals(listOf(older, lastCycle), NotificationHelper.reminderTags(active, "acc-1", "win-1", keep))
        // A late notice for last cycle (held by quiet hours) leaves this cycle's warning alone.
        assertEquals(emptyList<String>(), NotificationHelper.reminderTags(active, "acc-1", "win-1", lastCycle))
        // A deleted account takes every one of its windows' reminders, and nobody else's.
        assertEquals(listOf(keep, older, lastCycle, otherWindow), NotificationHelper.reminderTags(active, "acc-1"))
    }
}
