package com.demeter.app.bridge

import com.demeter.domain.model.Provider
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.X509EncodedKeySpec
import java.time.Duration
import java.time.Instant
import java.util.Base64

/**
 * A Mac bridge announcing its key (docs/bridge-protocol.md). Only a proposal: nothing is
 * trusted until the user confirms that [fingerprint] matches the one the Mac printed.
 */
data class PairingProposal(
    val bridgeId: String,
    val name: String,
    val publicKeyB64: String,
    val keyId: String,
    val createdAt: Instant,
) {
    val fingerprint: String get() = BridgeProtocol.fingerprint(keyId)
}

/** A bridge the user paired, with the last snapshot sequence Demeter accepted from it. */
data class PinnedBridge(
    val bridgeId: String,
    val keyId: String,
    val publicKeyB64: String,
    val lastSeq: Long,
)

/** One usage window as the bridge normalised it: percent used, epoch instants, minutes. */
data class BridgeWindow(
    val provider: Provider,
    val collector: String,
    val limitId: String,
    val windowMinutes: Int?,
    val usedPercent: Double?,
    val resetsAt: Instant?,
    val observedAt: Instant,
    val plan: String?,
    val feed: String,
    val feedBasis: String,
) {
    /** Stable identity for linking: a fallback Codex read updates the same window. */
    val windowKey: String
        get() {
            val family = if (collector == "codex-rollout") "codex" else collector
            return "${provider.name}/$family/$limitId/${windowMinutes ?: "none"}"
        }
}

data class CollectorHealth(val id: String, val status: String, val detail: String?)

data class BridgeSnapshot(
    val bridgeId: String,
    val keyId: String,
    val seq: Long,
    val issuedAt: Instant,
    val windows: List<BridgeWindow>,
    val collectors: List<CollectorHealth>,
)

sealed interface OpenResult {
    data class Accepted(val snapshot: BridgeSnapshot) : OpenResult

    /**
     * [reasonCode] is one of: malformed, unsupported_format, unknown_key, bad_signature,
     * unsupported_version, bridge_mismatch, replay, future_issued_at. [reason] is a plain
     * sentence for the audit log.
     */
    data class Rejected(val reasonCode: String, val reason: String) : OpenResult
}

/**
 * Both phone-side halves of Demeter Bridge protocol v1: reading a pairing file and opening a
 * signed snapshot. Pure: the caller supplies file contents, pinned bridges and `now`.
 */
object BridgeProtocol {
    const val PAIRING_FILE = "demeter-bridge-pairing.json"
    const val SNAPSHOT_FILE = "demeter-bridge.json"

    private const val PAIRING_FORMAT = "demeter.bridge.pairing/1"
    private const val ENVELOPE_FORMAT = "demeter.bridge/1"
    private val MAX_CLOCK_AHEAD: Duration = Duration.ofHours(24)

    /** First 16 bytes of SHA-256 over the SubjectPublicKeyInfo DER, as lowercase hex. */
    fun keyIdOf(spkiDer: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(spkiDer).take(16)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    /** "7F3A 91C2 0B4D 88E1 5A2C 9D03 E6F7 1B28": what the Mac prints and the user compares. */
    fun fingerprint(keyId: String): String = keyId.uppercase().chunked(4).joinToString(" ")

    /** Fails with a plain-language message on a bad format or a key id that does not match the key. */
    fun parsePairing(json: String): Result<PairingProposal> {
        val o = parseObject(json)
            ?: return failure("This file is not a readable Demeter Bridge pairing file.")
        if (o.opt("format") != PAIRING_FORMAT) {
            return failure("This file is not a Demeter Bridge pairing file this version understands.")
        }
        val bridgeId = o.opt("bridge_id") as? String
        val name = o.opt("name") as? String
        val publicKeyB64 = o.opt("public_key") as? String
        val keyId = o.opt("key_id") as? String
        val createdAt = epoch(o.opt("created_at"))
        if (bridgeId.isNullOrBlank() || name.isNullOrBlank() || publicKeyB64 == null ||
            keyId == null || createdAt == null
        ) {
            return failure("The pairing file is missing required fields.")
        }
        val der = decodeBase64(publicKeyB64)
        if (der == null || publicKey(der) == null) {
            return failure("The pairing file does not hold a valid P-256 public key.")
        }
        if (keyIdOf(der) != keyId) {
            return failure("The pairing file's key id does not match its public key, so it was ignored.")
        }
        return Result.success(PairingProposal(bridgeId, name, publicKeyB64, keyId, createdAt))
    }

    /** The pairing a snapshot file carries beside its signed part. As untrusted as a pairing file of its own. */
    fun pairingIn(envelopeJson: String): PairingProposal? =
        parseObject(envelopeJson)?.optJSONObject("pairing")?.let { parsePairing(it.toString()).getOrNull() }

    /** Applies the protocol's acceptance rules in order; a rejection changes nothing. */
    fun open(envelopeJson: String, pinned: List<PinnedBridge>, now: Instant): OpenResult {
        val envelope = parseObject(envelopeJson)
            ?: return rejected("malformed", "The file couldn't be read.")
        if (envelope.opt("format") != ENVELOPE_FORMAT) {
            return rejected("unsupported_format", "This version of Demeter can't read the file. Update Demeter or the Mac helper.")
        }
        val keyId = envelope.opt("key_id") as? String
        // Several pairings can share a key (a copied pairing file, or a bridge set up again with
        // its key kept). The key verifies the signature; the signed bridge_id then picks the pairing.
        val sameKey = pinned.filter { it.keyId == keyId }
        val key = sameKey.firstOrNull()
            ?: return rejected("unknown_key", "It was signed by a Mac that isn't paired with this phone.")

        val payloadBytes = decodeBase64(envelope.opt("payload"))
        val signature = decodeBase64(envelope.opt("sig"))
        if (payloadBytes == null || signature == null ||
            !verifies(key.publicKeyB64, payloadBytes, signature)
        ) {
            return rejected("bad_signature", "Its signature doesn't match your paired Mac.")
        }

        val payload = parseObject(String(payloadBytes, Charsets.UTF_8))
            ?: return rejected("malformed", "The file couldn't be read.")
        val version = whole(payload.opt("v"))
        if (version != 1L) {
            return rejected("unsupported_version", "This version of Demeter can't read the file (version ${version ?: "unknown"}).")
        }
        val bridge = sameKey.firstOrNull { it.bridgeId == payload.opt("bridge_id") }
            ?: return rejected(
                "bridge_mismatch",
                "The Mac helper was set up again. Unpair your Mac here, then pair it again.",
            )
        val seq = whole(payload.opt("seq"))
        val issuedAt = epoch(payload.opt("issued_at"))
        if (seq == null || issuedAt == null) {
            return rejected("malformed", "The file is incomplete.")
        }
        if (seq <= bridge.lastSeq) {
            return rejected("replay", "It isn't newer than the last one.")
        }
        if (issuedAt > now.plus(MAX_CLOCK_AHEAD)) {
            return rejected("future_issued_at", "It is dated in the future. Check your Mac's clock.")
        }

        val windows = items(payload.opt("windows")).mapNotNull(::parseWindow).distinctBy { it.windowKey }
        val collectors = items(payload.opt("collectors")).mapNotNull(::parseCollector)
        return OpenResult.Accepted(BridgeSnapshot(bridge.bridgeId, bridge.keyId, seq, issuedAt, windows, collectors))
    }

    /** Null for an unknown provider or any malformed field: one bad window never sinks the rest. */
    private fun parseWindow(item: Any?): BridgeWindow? {
        val o = item as? JSONObject ?: return null
        val provider = Provider.entries.firstOrNull { it.name == o.opt("provider") } ?: return null
        val collector = text(o.opt("collector")) ?: return null
        val limitId = text(o.opt("limit_id")) ?: return null
        val feed = text(o.opt("feed")) ?: return null
        val feedBasis = text(o.opt("feed_basis")) ?: return null
        val observedAt = epoch(o.opt("observed_at")) ?: return null

        val minutesRaw = o.opt("window_minutes")
        val windowMinutes = whole(minutesRaw)?.takeIf { it in 1..Int.MAX_VALUE }?.toInt()
        if (windowMinutes == null && !isNull(minutesRaw)) return null

        val usedRaw = o.opt("used_percent")
        val usedPercent = (usedRaw as? Number)?.toDouble()?.takeIf { it.isFinite() && it in 0.0..100.0 }
        if (usedPercent == null && !isNull(usedRaw)) return null

        val resetsRaw = o.opt("resets_at")
        val resetsAt = epoch(resetsRaw)
        if (resetsAt == null && !isNull(resetsRaw)) return null

        val planRaw = o.opt("plan")
        val plan = planRaw as? String
        if (plan == null && !isNull(planRaw)) return null

        return BridgeWindow(provider, collector, limitId, windowMinutes, usedPercent, resetsAt,
            observedAt, plan, feed, feedBasis)
    }

    private fun parseCollector(item: Any?): CollectorHealth? {
        val o = item as? JSONObject ?: return null
        val id = text(o.opt("id")) ?: return null
        val status = text(o.opt("status")) ?: return null
        val detailRaw = o.opt("detail")
        val detail = detailRaw as? String
        if (detail == null && !isNull(detailRaw)) return null
        return CollectorHealth(id, status, detail)
    }

    private fun verifies(publicKeyB64: String, data: ByteArray, signature: ByteArray): Boolean {
        val key = decodeBase64(publicKeyB64)?.let(::publicKey) ?: return false
        return try {
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(key)
                update(data)
                verify(signature)
            }
        } catch (e: Exception) {
            false // a malformed DER signature throws instead of returning false
        }
    }

    private fun publicKey(spkiDer: ByteArray): PublicKey? = try {
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(spkiDer))
        key.takeIf { it is ECPublicKey && it.params.curve.field.fieldSize == 256 }
    } catch (e: Exception) {
        null
    }

    // Android's JSONException is checked and the JVM's is not, so parsing catches Exception.
    private fun parseObject(json: String): JSONObject? = try {
        JSONObject(json)
    } catch (e: Exception) {
        null
    } catch (e: StackOverflowError) {
        null // brackets nested thousands deep: Android's parser has no limit of its own
    }

    private fun items(value: Any?): List<Any?> {
        val array = value as? JSONArray ?: return emptyList()
        return (0 until array.length()).map { array.opt(it) }
    }

    private fun isNull(value: Any?): Boolean = value == null || value == JSONObject.NULL

    private fun text(value: Any?): String? = (value as? String)?.takeIf { it.isNotBlank() }

    /** Integral numbers only; JSON decimals arrive as Double on Android, BigDecimal on the JVM. */
    private fun whole(value: Any?): Long? {
        val number = value as? Number ?: return null
        val d = number.toDouble()
        if (!d.isFinite() || d != Math.floor(d) || Math.abs(d) > 9.0e15) return null
        return d.toLong()
    }

    private fun epoch(value: Any?): Instant? = whole(value)?.takeIf { it > 0 }?.let(Instant::ofEpochSecond)

    private fun decodeBase64(value: Any?): ByteArray? = try {
        (value as? String)?.let { Base64.getDecoder().decode(it) }
    } catch (e: IllegalArgumentException) {
        null
    }

    private fun rejected(code: String, reason: String) = OpenResult.Rejected(code, reason)

    private fun <T> failure(message: String): Result<T> = Result.failure(IllegalArgumentException(message))
}
