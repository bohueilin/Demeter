package com.demeter.app

import com.demeter.app.bridge.BridgeProtocol
import com.demeter.app.bridge.OpenResult
import com.demeter.app.bridge.PinnedBridge
import com.demeter.domain.model.Provider
import org.json.JSONObject
import org.junit.Assert.assertEquals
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
