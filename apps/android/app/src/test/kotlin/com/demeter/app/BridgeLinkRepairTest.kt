package com.demeter.app

import com.demeter.app.data.BridgeDao
import com.demeter.app.data.BridgePairingEntity
import com.demeter.app.data.BridgeWindowLinkEntity
import com.demeter.app.platform.capture.BridgeInbox
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Links that must follow the Mac feeding them, feed one window each, and take one answer per question. */
class BridgeLinkRepairTest {

    private fun link(windowKey: String, windowId: String, bridgeId: String = "mac-a", label: String = "Claude weekly", at: Long = 100) =
        BridgeWindowLinkEntity(windowKey, bridgeId, "work", windowId, label, at)

    // ---- a link follows the Mac whose verified snapshot feeds it ----

    @Test
    fun aNewMacPairedBesideTheOldOneTakesOverTheLinksItFeeds() = runBlocking {
        val dao = FakeBridgeDao(link("OPENAI/codex/codex/300", "s1", bridgeId = "mac-a"))

        val fed = BridgeInbox.linkFedBy(dao, "OPENAI/codex/codex/300", "mac-b")!!
        assertEquals("mac-b", fed.bridgeId)
        assertEquals("s1", fed.windowId)
        assertEquals(fed, dao.link("OPENAI/codex/codex/300"))
        // "Change" now re-reads the snapshot of the Mac that is actually sending.
        assertEquals("mac-b", BridgeInbox.questionFor(fed)?.bridgeId)
        // Unpairing the stale Mac no longer cuts the window off.
        dao.deleteLinksFor("mac-a")
        assertEquals(fed, dao.link("OPENAI/codex/codex/300"))
    }

    @Test
    fun aLinkItsOwnMacFeedsIsLeftAsItIs() = runBlocking {
        val own = link("OPENAI/codex/codex/300", "s1", bridgeId = "mac-b")
        val dao = FakeBridgeDao(own)
        assertEquals(own, BridgeInbox.linkFedBy(dao, own.windowKey, "mac-b"))
        assertEquals(0, dao.writes)
        assertNull(BridgeInbox.linkFedBy(dao, "OPENAI/codex/codex/10080", "mac-b"))
    }

    // ---- one window, one bridge window ----

    @Test
    fun twoBridgeWindowsFeedingOneWindowKeepTheEarliestLink() = runBlocking {
        val first = link("ANTHROPIC/claude/weekly/10080", "x", at = 100)
        val later = link("ANTHROPIC/claude/fable/10080", "x", at = 200)
        val other = link("ANTHROPIC/claude/session/300", "s", at = 300)
        val dao = FakeBridgeDao(later, first, other)

        assertEquals(listOf(later), BridgeInbox.dropDuplicateLinks(dao))
        assertEquals(setOf(first, other), dao.linksOnce().toSet())
        // Nothing left to drop.
        assertTrue(BridgeInbox.dropDuplicateLinks(dao).isEmpty())
    }

    @Test
    fun linksMadeInOneSecondKeepTheOneThatNamedTheWindow() = runBlocking {
        // An older version linked both keys in one pass: the first made the window and named it
        // after itself, the second took the window's name. The window keeps the figures it is named for.
        val allModels = link("ANTHROPIC/claude/weekly/10080", "x", label = "Claude weekly (weekly)")
        val fable = link("ANTHROPIC/claude/fable/10080", "x", label = "Claude weekly (weekly)")
        assertEquals(listOf(fable), BridgeInbox.dropDuplicateLinks(FakeBridgeDao(fable, allModels)))

        val codex = link("OPENAI/codex/codex/10080", "y", label = "Codex weekly")
        val other = link("OPENAI/codex/codex_other/10080", "y", label = "Codex weekly")
        assertEquals(listOf(other), BridgeInbox.dropDuplicateLinks(FakeBridgeDao(other, codex)))
    }

    // ---- one answer per question ----

    @Test
    fun anAnswerAppliesOnlyToTheLinkTheQuestionWasAskedAbout() {
        val newAccount = BridgeInbox.LinkTarget(null, null, "a new Claude account")
        val offered = listOf(BridgeInbox.LinkTarget("work", null, "a new window on Work"), newAccount)
        val saved = link("ANTHROPIC/claude/fable/10080", "x")

        assertTrue(BridgeInbox.answerApplies(seen = null, current = null, newAccount, offered))
        // A second answer to a question whose first answer was saved meanwhile: no second account.
        assertFalse(BridgeInbox.answerApplies(seen = null, current = saved, newAccount, offered))
        // A change applies to the link it was asked about, not one moved or removed since.
        assertTrue(BridgeInbox.answerApplies(seen = saved, current = saved, newAccount, offered))
        assertFalse(BridgeInbox.answerApplies(seen = saved, current = saved.copy(windowId = "z"), newAccount, offered))
        assertFalse(BridgeInbox.answerApplies(seen = saved, current = saved.copy(bridgeId = "mac-b"), newAccount, offered))
        assertFalse(BridgeInbox.answerApplies(seen = saved, current = null, newAccount, offered))
        // A place no longer offered is never used.
        assertFalse(BridgeInbox.answerApplies(seen = null, current = null, newAccount, offered - newAccount))
    }

    private class FakeBridgeDao(vararg initial: BridgeWindowLinkEntity) : BridgeDao {
        private val links = initial.associateByTo(LinkedHashMap()) { it.windowKey }
        var writes = 0

        override suspend fun upsertLink(link: BridgeWindowLinkEntity) {
            writes++
            links[link.windowKey] = link
        }
        override suspend fun linksOnce() = links.values.toList()
        override suspend fun link(windowKey: String) = links[windowKey]
        override suspend fun deleteLink(windowKey: String) {
            writes++
            links.remove(windowKey)
        }
        override suspend fun deleteLinksFor(bridgeId: String) {
            links.values.removeAll { it.bridgeId == bridgeId }
        }

        override suspend fun upsertPairing(pairing: BridgePairingEntity) = error("unused")
        override fun pairings(): Flow<List<BridgePairingEntity>> = error("unused")
        override suspend fun pairingsOnce(): List<BridgePairingEntity> = error("unused")
        override suspend fun pairing(bridgeId: String): BridgePairingEntity? = error("unused")
        override suspend fun deletePairing(bridgeId: String) = error("unused")
        override suspend fun recordAccepted(bridgeId: String, keyId: String, seq: Long, issuedAt: Long, checkedAt: Long, status: String?) =
            error("unused")
        override suspend fun recordRejected(checkedAt: Long, status: String) = error("unused")
        override suspend fun rewindSeq(bridgeId: String) = error("unused")
        override fun links(): Flow<List<BridgeWindowLinkEntity>> = error("unused")
        override suspend fun deleteLinksForAccount(accountId: String) = error("unused")
    }
}
