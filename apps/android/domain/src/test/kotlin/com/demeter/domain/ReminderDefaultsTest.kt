package com.demeter.domain

import com.demeter.domain.model.WindowKind
import com.demeter.domain.reminder.AT_RESET_LEAD_MINUTES
import com.demeter.domain.reminder.ReminderDefaults
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
