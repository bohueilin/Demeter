package com.demeter.app

import com.demeter.app.data.ReminderDao
import com.demeter.app.data.ReminderEventEntity
import com.demeter.app.data.ReminderRuleEntity
import com.demeter.app.data.ScheduledReminderEntity
import com.demeter.app.platform.Reconciler
import com.demeter.app.platform.claim
import com.demeter.app.platform.supersededWarnings
import com.demeter.domain.reminder.PlannedTrigger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class ReconcilerTest {

    private val reset: Instant = Instant.ofEpochSecond(1_794_006_000)
    private val logicalId = "demeter:a:w:${reset.epochSecond}:1440"

    private fun trigger(triggerAt: Instant) = PlannedTrigger(
        logicalId = logicalId, ruleId = "rule1", accountId = "a", windowId = "w",
        leadMinutes = 1440, triggerAt = triggerAt, resetAt = reset,
    )

    // ---- a logicalId cancelled before it reached the user is not spent ----

    @Test
    fun `a reminder cancelled by an import comes back when Undo restores its reset`() = runBlocking {
        val dao = FakeReminderDao()
        val first = dao.claim(trigger(reset.minusSeconds(86_400)))!!
        dao.updateScheduledState(first, "CANCELLED", "superseded by inbox", null)

        val later = reset.minusSeconds(80_000)
        assertEquals(first, dao.claim(trigger(later)))
        val row = dao.scheduledByLogicalId(logicalId)!!
        assertEquals("SCHEDULED", row.state)
        assertNull(row.reason)
        assertEquals(later.epochSecond, row.triggerAtEpochSec)
    }

    @Test
    fun `a delivered, suppressed or blocked reminder is never planned again`() = runBlocking {
        for (state in listOf("DELIVERED", "SUPPRESSED", "BLOCKED")) {
            val dao = FakeReminderDao()
            val first = dao.claim(trigger(reset.minusSeconds(86_400)))!!
            dao.updateScheduledState(first, state, null, null)
            assertNull(state, dao.claim(trigger(reset.minusSeconds(80_000))))
            assertEquals(state, dao.scheduledByLogicalId(logicalId)!!.state)
        }
    }

    // ---- overdue warnings after a reboot or force-stop ----

    private fun entry(requestCode: Long, lead: Int, windowId: String = "w", resetAt: Instant = reset) = ScheduledReminderEntity(
        requestCode = requestCode, logicalId = "demeter:a:$windowId:${resetAt.epochSecond}:$lead", ruleId = "rule1",
        accountId = "a", windowId = windowId, leadMinutes = lead, triggerAtEpochSec = resetAt.epochSecond - lead * 60L,
        resetAtEpochSec = resetAt.epochSecond, shiftedFromEpochSec = null, state = "SCHEDULED", reason = null,
        deliveredAtEpochSec = null,
    )

    @Test
    fun `overdue warnings for one reset leave only the latest to deliver`() {
        val overdue = listOf(
            entry(1, 3 * 1440), entry(2, 2 * 1440), entry(3, 1440),
            entry(4, 0), // the at-reset notice is a different message
            entry(5, 2 * 1440, windowId = "other"), // another window's reset
            entry(6, 2 * 1440, resetAt = reset.plusSeconds(7 * 86_400)), // another cycle
        )
        assertEquals(listOf(1L, 2L), supersededWarnings(overdue).map { it.requestCode }.sorted())
        assertTrue(supersededWarnings(listOf(entry(3, 1440))).isEmpty())
    }

    @Test
    fun `routine passes add nothing to the audit trail unless they change a schedule`() {
        assertTrue(Reconciler.QUIET_REASONS.containsAll(listOf("app_launch", "app_open", "new_image", "delivery", "inbox")))
        // The user asked for this pass, so it is always reported.
        assertFalse("manual" in Reconciler.QUIET_REASONS)
    }

    /** Mirrors the scheduled_reminders table: a unique logicalId, IGNORE on conflict. */
    private class FakeReminderDao : ReminderDao {
        val rows = mutableListOf<ScheduledReminderEntity>()

        override suspend fun insertScheduled(scheduled: ScheduledReminderEntity): Long {
            if (rows.any { it.logicalId == scheduled.logicalId }) return -1
            val requestCode = rows.size + 1L
            rows += scheduled.copy(requestCode = requestCode)
            return requestCode
        }

        override suspend fun reviveCancelled(logicalId: String, ruleId: String, triggerAt: Long, resetAt: Long, shiftedFrom: Long?): Int {
            val i = rows.indexOfFirst { it.logicalId == logicalId && it.state == "CANCELLED" }
            if (i < 0) return 0
            rows[i] = rows[i].copy(
                state = "SCHEDULED", reason = null, deliveredAtEpochSec = null, ruleId = ruleId,
                triggerAtEpochSec = triggerAt, resetAtEpochSec = resetAt, shiftedFromEpochSec = shiftedFrom,
            )
            return 1
        }

        override suspend fun scheduledByLogicalId(logicalId: String) = rows.firstOrNull { it.logicalId == logicalId }

        override suspend fun updateScheduledState(requestCode: Long, state: String, reason: String?, deliveredAt: Long?) {
            val i = rows.indexOfFirst { it.requestCode == requestCode }
            rows[i] = rows[i].copy(state = state, reason = reason, deliveredAtEpochSec = deliveredAt)
        }

        override suspend fun upsertRule(rule: ReminderRuleEntity) = error("unused")
        override suspend fun rulesOnce(): List<ReminderRuleEntity> = error("unused")
        override fun rules(): Flow<List<ReminderRuleEntity>> = error("unused")
        override suspend fun ruleForWindow(windowId: String): ReminderRuleEntity? = error("unused")
        override suspend fun rule(id: String): ReminderRuleEntity? = error("unused")
        override suspend fun deleteRulesForAccount(accountId: String) = error("unused")
        override suspend fun activeScheduled(): List<ScheduledReminderEntity> = error("unused")
        override suspend fun scheduledByRequestCode(requestCode: Long): ScheduledReminderEntity? = error("unused")
        override suspend fun retimeScheduled(requestCode: Long, triggerAt: Long, shiftedFrom: Long?) = error("unused")
        override fun scheduledForAccount(accountId: String): Flow<List<ScheduledReminderEntity>> = error("unused")
        override fun nextScheduledForAccount(accountId: String): Flow<ScheduledReminderEntity?> = error("unused")
        override suspend fun insertEvent(event: ReminderEventEntity) = error("unused")
        override fun events(): Flow<List<ReminderEventEntity>> = error("unused")
        override fun eventsForAccount(accountId: String): Flow<List<ReminderEventEntity>> = error("unused")
    }
}
