package com.demeter.domain

import com.demeter.domain.model.CapacityState
import com.demeter.domain.model.ConfirmationState
import com.demeter.domain.model.ResetCadence
import com.demeter.domain.model.SourceType
import com.demeter.domain.model.UsageWindow
import com.demeter.domain.model.WindowKind
import com.demeter.domain.reminder.AT_RESET_LEAD_MINUTES
import com.demeter.domain.reminder.DeliveryDecision
import com.demeter.domain.reminder.ReminderDefaults
import com.demeter.domain.reminder.ReminderIntent
import com.demeter.domain.reminder.ReminderPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

class ReminderDefaultsTest {

    @Test
    fun `weekly and monthly windows get a day's notice and an at-reset note`() {
        val expected = listOf(24 * 60, AT_RESET_LEAD_MINUTES)
        assertEquals(expected, ReminderDefaults.leadsFor(WindowKind.WEEKLY))
        assertEquals(expected, ReminderDefaults.leadsFor(WindowKind.MONTHLY))
    }

    @Test
    fun `windows that reset every few hours or never get nothing`() {
        for (kind in listOf(WindowKind.SESSION, WindowKind.CREDITS, WindowKind.CUSTOM)) {
            assertTrue(kind.name, ReminderDefaults.leadsFor(kind).isEmpty())
            assertNull(kind.name, ReminderDefaults.ruleFor("r", "a", "w", kind))
        }
    }

    @Test
    fun `the default rule is enabled and still reminds when the screen showed no percentage`() {
        val rule = ReminderDefaults.ruleFor("r", "a", "w", WindowKind.WEEKLY)!!
        assertTrue(rule.enabled)
        assertTrue(rule.remindWhenUnknown)
        assertEquals("a", rule.accountId)
        assertEquals("w", rule.windowId)
        assertEquals(null, rule.quietStartMinuteOfDay)
    }

    @Test
    fun `a bell set on a limit without a percentage still warns`() {
        val reset = Instant.parse("2027-01-06T00:00:00Z")
        val seen = Instant.parse("2026-12-28T12:00:00Z")
        val fullReset = UsageWindow(
            "w", "a", "Full reset · Jan 6", WindowKind.CUSTOM, CapacityState.UnknownLimit(), reset, null,
            observedAt = seen, source = SourceType.SCREENSHOT, confirmation = ConfirmationState.UNREVIEWED, resetTimeShown = false,
        )
        val rule = ReminderDefaults.newRule("r", "a", "w", listOf(24 * 60))
        val decision = ReminderPolicy.evaluateAtDelivery(
            rule, fullReset, ResetCadence.UNKNOWN, reset, 24 * 60, Instant.parse("2027-01-05T09:00:00Z"), ZoneOffset.UTC,
        )
        assertEquals(DeliveryDecision.Deliver(ReminderIntent.CHECK_USAGE, seen, null), decision)
    }
}
