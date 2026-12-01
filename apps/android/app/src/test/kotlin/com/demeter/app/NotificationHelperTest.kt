package com.demeter.app

import com.demeter.app.platform.NotificationHelper
import com.demeter.domain.reminder.ReminderPolicy
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant

class NotificationHelperTest {

    private val now = Instant.parse("2026-12-01T12:00:00Z")

    @Test
    fun `a screenshot read hours after it was taken is dated, a fresh one is not`() {
        assertEquals(
            "As of 2h ago: Weekly 40% left",
            NotificationHelper.importedBody("Weekly 40% left", now.minusSeconds(2 * 3600), now),
        )
        assertEquals("Weekly 40% left", NotificationHelper.importedBody("Weekly 40% left", now.minusSeconds(20), now))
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
