package com.demeter.app

import com.demeter.app.bridge.BridgeProtocol
import com.demeter.app.bridge.OpenResult
import com.demeter.app.bridge.PinnedBridge
import com.demeter.app.data.BridgeWindowLinkEntity
import com.demeter.app.platform.capture.BridgeInbox
import com.demeter.domain.model.CapacityState
import com.demeter.domain.model.ConfirmationState
import com.demeter.domain.model.MonitoredAccount
import com.demeter.domain.model.Provider
import com.demeter.domain.model.SourceType
import com.demeter.domain.model.UsageWindow
import com.demeter.domain.model.WindowKind
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.Base64

/**
 * Checks the phone side of the bridge protocol against real envelopes signed by the Mac bridge
 * (apps/bridge/demeter_bridge.py + /usr/bin/openssl) with a TEST-ONLY key. The vectors live in
 * apps/bridge/tests/fixtures/bridge-vectors.json, which the Python suite verifies too.
 */
class BridgeProtocolTest {

    private val vectors = JSONObject(vectorsFile().readText())
    private val paired = vectors.getJSONObject("paired")
    private val issuedAt = Instant.ofEpochSecond(vectors.getLong("issued_at"))

    private fun vectorsFile(): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            val file = File(dir, "apps/bridge/tests/fixtures/bridge-vectors.json")
            if (file.isFile) return file
            dir = dir.parentFile
        }
        error("bridge-vectors.json not found; run apps/bridge/tests/make_vectors.py")
    }

    private fun envelope(name: String) = vectors.getJSONObject("envelopes").getString(name)

    private fun pin(lastSeq: Long = 0) = PinnedBridge(
        bridgeId = paired.getString("bridge_id"),
        keyId = paired.getString("key_id"),
        publicKeyB64 = paired.getString("public_key"),
        lastSeq = lastSeq,
    )

    private fun open(name: String, lastSeq: Long = 0, now: Instant = issuedAt) =
        BridgeProtocol.open(envelope(name), listOf(pin(lastSeq)), now)

    private fun accepted(result: OpenResult) = (result as? OpenResult.Accepted)?.snapshot
        ?: throw AssertionError("expected Accepted, got $result")

    private fun assertRejected(code: String, result: OpenResult) {
        assertTrue("expected Rejected($code), got $result", result is OpenResult.Rejected)
        result as OpenResult.Rejected
        assertEquals(code, result.reasonCode)
        assertTrue("reason must be a plain sentence", result.reason.endsWith("."))
    }

    @Test
    fun acceptsValidSnapshot() {
        val snapshot = accepted(open("valid", lastSeq = 411))
        assertEquals(paired.getString("bridge_id"), snapshot.bridgeId)
        assertEquals(paired.getString("key_id"), snapshot.keyId)
        assertEquals(412L, snapshot.seq)
        assertEquals(issuedAt, snapshot.issuedAt)

        val window = snapshot.windows.single()
        assertEquals(Provider.OPENAI, window.provider)
        assertEquals("codex", window.collector)
        assertEquals("codex", window.limitId)
        assertEquals(10080, window.windowMinutes)
        assertEquals(16.0, window.usedPercent!!, 0.0)
        assertEquals(Instant.ofEpochSecond(1795925248), window.resetsAt)
        assertEquals(Instant.ofEpochSecond(1795901073), window.observedAt)
        assertEquals("prolite", window.plan)
        assertEquals("codex-app-server", window.feed)
        assertEquals("documented", window.feedBasis)
        assertEquals("OPENAI/codex/codex/10080", window.windowKey)

        assertEquals(listOf("codex", "claude"), snapshot.collectors.map { it.id })
        assertNull(snapshot.collectors[0].detail)
        assertEquals("unavailable", snapshot.collectors[1].status)
        assertEquals("Claude Code returned no usage report for this login.", snapshot.collectors[1].detail)
    }

    @Test
    fun acceptsSnapshotWithNoWindows() {
        val snapshot = accepted(open("no_windows"))
        assertTrue(snapshot.windows.isEmpty())
        assertEquals("error", snapshot.collectors.single().status)
    }

    @Test
    fun rejectsTamperedPayload() = assertRejected("bad_signature", open("tampered"))

    @Test
    fun rejectsEnvelopeSignedByAnotherKey() = assertRejected("bad_signature", open("wrong_key"))

    @Test
    fun rejectsUnknownKeyId() = assertRejected("unknown_key", open("unknown_key"))

    @Test
    fun rejectsWhenNothingIsPaired() =
        assertRejected("unknown_key", BridgeProtocol.open(envelope("valid"), emptyList(), issuedAt))

    @Test
    fun rejectsReplay() {
        assertRejected("replay", open("valid", lastSeq = 412))
        assertRejected("replay", open("valid", lastSeq = 500))
    }

    @Test
    fun rejectsIssuedMoreThan24HoursAhead() {
        val future = issuedAt.plus(Duration.ofHours(25))
        assertRejected("future_issued_at", open("future"))
        assertRejected("future_issued_at", open("future", now = future.minus(Duration.ofHours(24)).minusSeconds(1)))
        accepted(open("future", now = future.minus(Duration.ofHours(24))))
    }

    @Test
    fun rejectsBridgeIdMismatch() = assertRejected("bridge_mismatch", open("bridge_mismatch"))

    @Test
    fun aSecondPairingWithTheSameKeyDoesNotShadowThePairedMac() {
        // A copied pairing file under another bridge_id carries the same key and fingerprint.
        val shadow = pin().copy(bridgeId = "copy-0000")
        val snapshot = accepted(BridgeProtocol.open(envelope("valid"), listOf(shadow, pin()), issuedAt))
        assertEquals(paired.getString("bridge_id"), snapshot.bridgeId)
        // The replay check uses the matching pairing's sequence, not the first one found.
        assertRejected("replay", BridgeProtocol.open(envelope("valid"), listOf(shadow, pin(lastSeq = 412)), issuedAt))
        assertRejected("bridge_mismatch", BridgeProtocol.open(envelope("valid"), listOf(shadow), issuedAt))
    }

    @Test
    fun rejectsUnsupportedVersion() = assertRejected("unsupported_version", open("version_2"))

    @Test
    fun rejectsUnreadableAndForeignFiles() {
        val pinned = listOf(pin())
        assertRejected("malformed", BridgeProtocol.open("not json", pinned, issuedAt))
        val other = JSONObject(envelope("valid")).put("format", "demeter.bridge/2").toString()
        assertRejected("unsupported_format", BridgeProtocol.open(other, pinned, issuedAt))
        val badSig = JSONObject(envelope("valid")).put("sig", "AAAA").toString()
        assertRejected("bad_signature", BridgeProtocol.open(badSig, pinned, issuedAt))
        val notBase64 = JSONObject(envelope("valid")).put("payload", "%%%").toString()
        assertRejected("bad_signature", BridgeProtocol.open(notBase64, pinned, issuedAt))
    }

    @Test
    fun skipsUnknownProviderAndMalformedWindowsIndividually() {
        val snapshot = accepted(open("mixed_windows"))
        assertEquals(
            listOf("OPENAI/codex/codex/10080", "OPENAI/codex/codex/300", "ANTHROPIC/claude/fable/none"),
            snapshot.windows.map { it.windowKey },
        )
        assertEquals(16.0, snapshot.windows[0].usedPercent!!, 0.0) // the duplicate key was dropped
        val rollout = snapshot.windows[1]
        assertEquals("codex-rollout", rollout.collector)
        assertEquals("observed", rollout.feedBasis)
        val claude = snapshot.windows[2]
        assertNull(claude.windowMinutes)
        assertNull(claude.resetsAt)
        assertNull(claude.plan)
        assertEquals(listOf("codex", "claude"), snapshot.collectors.map { it.id })
    }

    @Test
    fun parsesPairingFile() {
        val proposal = BridgeProtocol.parsePairing(vectors.getString("pairing")).getOrThrow()
        assertEquals(paired.getString("bridge_id"), proposal.bridgeId)
        assertEquals(paired.getString("name"), proposal.name)
        assertEquals(paired.getString("public_key"), proposal.publicKeyB64)
        assertEquals(paired.getString("key_id"), proposal.keyId)
        assertEquals(Instant.ofEpochSecond(paired.getLong("created_at")), proposal.createdAt)
        assertEquals(paired.getString("fingerprint"), proposal.fingerprint)
    }

    /** The one file a cloud folder holds: the signed snapshot with the pairing beside it, unsigned. */
    private val cloudFile = envelope("with_pairing")

    @Test
    fun oneFileIsEnoughToPairAndToUpdate() {
        val offered = BridgeProtocol.pairingIn(cloudFile)!!
        assertEquals(paired.getString("fingerprint"), offered.fingerprint)
        assertEquals(paired.getString("name"), offered.name)
        assertEquals(412L, accepted(BridgeProtocol.open(cloudFile, listOf(pin()), issuedAt)).seq)
    }

    @Test
    fun thePairingInTheFileEarnsNoTrust() {
        assertRejected("unknown_key", BridgeProtocol.open(cloudFile, emptyList(), issuedAt))
        val mismatched = JSONObject(cloudFile).put("pairing", JSONObject(vectors.getString("pairing_key_id_mismatch"))).toString()
        assertNull(BridgeProtocol.pairingIn(mismatched))
        assertNull(BridgeProtocol.pairingIn(envelope("valid")))
        assertNull(BridgeProtocol.pairingIn("half a fi"))
    }

    @Test
    fun onlyTheFileAcceptedLastIsKnownAgain() {
        fun again(json: String, lastSeq: Long) = BridgeInbox.isLastAccepted(json, listOf(pin(lastSeq)), issuedAt)
        assertTrue(again(cloudFile, lastSeq = 412))
        // The same snapshot from the old folder, without the pairing beside it.
        assertTrue(again(envelope("valid"), lastSeq = 412))
        assertFalse("an older file", again(cloudFile, lastSeq = 413))
        assertFalse("a forged one", again(envelope("tampered"), lastSeq = 412))
    }

    @Test
    fun rejectsPairingWhoseKeyIdDoesNotMatchItsKey() {
        val result = BridgeProtocol.parsePairing(vectors.getString("pairing_key_id_mismatch"))
        assertTrue(result.isFailure)
        assertEquals(
            "The pairing file's key id does not match its public key, so it was ignored.",
            result.exceptionOrNull()?.message,
        )
    }

    @Test
    fun rejectsPairingWithBadFormat() {
        val wrongFormat = JSONObject(vectors.getString("pairing")).put("format", "something/1").toString()
        assertTrue(BridgeProtocol.parsePairing(wrongFormat).isFailure)
        assertTrue(BridgeProtocol.parsePairing("{").isFailure)
        val notAKey = JSONObject(vectors.getString("pairing")).put("public_key", "AAAA").toString()
        assertTrue(BridgeProtocol.parsePairing(notAKey).isFailure)
    }

    @Test
    fun keyIdIsComputedLikeTheMac() {
        val spki = Base64.getDecoder().decode(paired.getString("public_key"))
        assertEquals(91, spki.size)
        assertEquals(paired.getString("key_id"), BridgeProtocol.keyIdOf(spki))
    }

    @Test
    fun fingerprintIsEightGroupsOfFour() {
        assertEquals(
            "7F3A 91C2 0B4D 88E1 5A2C 9D03 E6F7 1B28",
            BridgeProtocol.fingerprint("7f3a91c20b4d88e15a2c9d03e6f71b28"),
        )
        val fingerprint = BridgeProtocol.fingerprint(paired.getString("key_id"))
        assertTrue(Regex("^([0-9A-F]{4} ){7}[0-9A-F]{4}$").matches(fingerprint))
        assertEquals(paired.getString("fingerprint"), fingerprint)
    }
}

/** Where a bridge window goes: decided alone only when there is one obvious place. */
class BridgeLinkingTest {

    private val at = Instant.ofEpochSecond(1_795_900_000)
    private val work = MonitoredAccount("work", Provider.ANTHROPIC, "Work", at)
    private val home = MonitoredAccount("home", Provider.ANTHROPIC, "Home", at)
    private val chatgpt = MonitoredAccount("gpt", Provider.OPENAI, "ChatGPT", at)

    private fun window(id: String, account: MonitoredAccount, kind: WindowKind = WindowKind.WEEKLY, label: String = "All models") =
        UsageWindow(id, account.id, label, kind, CapacityState.Known(50), null, null, at, SourceType.MANUAL, ConfirmationState.USER_EDITED)

    private val fable = BridgeInbox.Unlinked("ANTHROPIC/claude/fable/10080", Provider.ANTHROPIC, "Claude weekly (fable)", 10080, "mac-1")
    private fun fedBy(windowKey: String, windowId: String, accountId: String = "work") =
        BridgeWindowLinkEntity(windowKey, "mac-1", accountId, windowId, "All models", 0)

    private fun places(targets: List<BridgeInbox.LinkTarget>) = targets.map { it.accountId to it.windowId }

    @Test
    fun theOneObviousPlaceIsLinkedWithoutAsking() {
        val weekly = window("w1", work)
        assertEquals("work" to "w1", BridgeInbox.autoTarget(fable, false, listOf(work), listOf(weekly), emptyList())
            ?.let { it.accountId to it.windowId })
        // No weekly window yet: a new one.
        assertEquals("work" to null, BridgeInbox.autoTarget(fable, false, listOf(work, chatgpt), emptyList(), emptyList())
            ?.let { it.accountId to it.windowId })
        // Two accounts, or two weekly windows: ask.
        assertNull(BridgeInbox.autoTarget(fable, false, listOf(work, home), listOf(weekly), emptyList()))
        assertNull(BridgeInbox.autoTarget(fable, false, listOf(work), listOf(weekly, window("w2", work)), emptyList()))
        // Unusual lengths have nothing in common but being unusual.
        val daily = BridgeInbox.Unlinked("OPENAI/codex/codex/1440", Provider.OPENAI, "Codex 24-hour", 1440, "mac-1")
        val threeHours = window("w3", chatgpt, WindowKind.CUSTOM, "GPT-5 messages (3-hour)")
        assertNull(BridgeInbox.autoTarget(daily, false, listOf(chatgpt), listOf(threeHours), emptyList()))
    }

    @Test
    fun aWindowAnotherBridgeWindowFeedsIsNeverTakenAutomatically() {
        val weekly = window("w1", work)
        val allModels = fedBy("ANTHROPIC/claude/weekly/10080", "w1")
        assertEquals(BridgeInbox.LinkTarget("work", null, "a new limit on Work"), BridgeInbox.autoTarget(fable, true, listOf(work), listOf(weekly), listOf(allModels)))
        // Its own earlier link does not count against it.
        val own = fedBy(fable.windowKey, "w1")
        assertEquals("w1", BridgeInbox.autoTarget(fable, false, listOf(work), listOf(weekly), listOf(own))?.windowId)
    }

    @Test
    fun twoWindowsOfOneLengthInASnapshotAreAsked() {
        // Claude reports an all-models week and a Fable week: either could pass for the account's weekly window.
        assertNull(BridgeInbox.autoTarget(fable, true, listOf(work), listOf(window("w1", work)), emptyList()))
        // With none there yet, each gets its own.
        assertEquals("work" to null, BridgeInbox.autoTarget(fable, true, listOf(work), emptyList(), emptyList())?.let { it.accountId to it.windowId })
    }

    @Test
    fun claudesTwoWeeksGoToTheWindowsNamedAfterThem() {
        val windows = listOf(window("w1", work), window("w2", work, label = "Fable only"))
        val allModels = fable.copy(windowKey = "ANTHROPIC/claude/all models/10080", label = "Claude weekly (all models)")
        assertEquals("w1", BridgeInbox.autoTarget(allModels, true, listOf(work), windows, emptyList())?.windowId)
        assertEquals("w2", BridgeInbox.autoTarget(fable, true, listOf(work), windows, emptyList())?.windowId)
        // A name match never takes a window something else feeds, nor guesses between accounts.
        assertNull(BridgeInbox.autoTarget(fable, true, listOf(work), windows, listOf(fedBy(allModels.windowKey, "w2"))))
        assertNull(BridgeInbox.autoTarget(fable, true, listOf(work, home), windows, emptyList()))
    }

    @Test
    fun antigravityNeverTakesOverTheGeminiAppsWindow() {
        val gemini = MonitoredAccount("gem", Provider.GOOGLE, "Gemini", at)
        val question = BridgeInbox.questionFor("GOOGLE/antigravity/gemini/10080", "mac-1")!!
        assertEquals("Antigravity weekly", question.label)
        val appLimit = window("g1", gemini, label = "Weekly limit")
        val first = BridgeInbox.autoTarget(question, false, listOf(gemini), listOf(appLimit), emptyList())
        assertEquals("gem" to null, first?.let { it.accountId to it.windowId })
        val own = window("g2", gemini, label = "Antigravity weekly")
        assertEquals("g2", BridgeInbox.autoTarget(question, false, listOf(gemini), listOf(appLimit, own), emptyList())?.windowId)
        // Nor does it take the card's headline from the app's own limit.
        assertEquals("g1", com.demeter.app.ui.screens.headlineWindow(listOf(own, appLimit))?.id)
    }

    @Test
    fun theUserIsOfferedEveryFreeWindowOfThatLengthOrSomethingNew() {
        val windows = listOf(
            window("w1", work),
            window("s1", work, WindowKind.SESSION, "Session"),
            window("w2", home),
            window("g1", chatgpt),
        )
        val feeds = listOf(fedBy("ANTHROPIC/claude/weekly/10080", "w2", "home"))
        val offered = BridgeInbox.linkTargets(fable, listOf(work, home, chatgpt), windows, feeds, canAddAccount = true)
        assertEquals(listOf("work" to "w1", "work" to null, "home" to null, null to null), places(offered))
        assertEquals(
            listOf("All models on Work", "a new limit on Work", "a new limit on Home", "a new Claude account"),
            offered.map { it.description },
        )
        val full = BridgeInbox.linkTargets(fable, listOf(work, home), windows, feeds, canAddAccount = false)
        assertEquals(listOf("work" to "w1", "work" to null, "home" to null), places(full))
    }

    @Test
    fun unlinkedQuestionsRememberWhichMacAsked() {
        val json = BridgeInbox.encodeUnlinked(listOf(fable, fable.copy(windowKey = "ANTHROPIC/claude/none/none", windowMinutes = null)))
        assertEquals(listOf(fable, fable.copy(windowKey = "ANTHROPIC/claude/none/none", windowMinutes = null)), BridgeInbox.decodeUnlinked(json))
        // A question saved before it named its Mac can't be answered; it waits for the next snapshot.
        val legacy = """[{"key":"OPENAI/codex/codex/10080","provider":"OPENAI","label":"Codex weekly","minutes":10080}]"""
        assertTrue(BridgeInbox.decodeUnlinked(legacy).isEmpty())
    }

    @Test
    fun anExistingLinkCanBeAskedAgain() {
        val question = BridgeInbox.questionFor(fedBy("ANTHROPIC/claude/fable/10080", "w1"))
        assertEquals(fable, question)
        val codex = BridgeInbox.questionFor(fedBy("OPENAI/codex/codex/300", "s1"))
        assertEquals("Codex 5-hour", codex?.label)
        assertEquals(Provider.OPENAI, codex?.provider)
        assertNull(BridgeInbox.questionFor(fedBy("not-a-key", "w1")))
    }
}
