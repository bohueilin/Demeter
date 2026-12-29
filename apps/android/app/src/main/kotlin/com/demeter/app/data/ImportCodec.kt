package com.demeter.app.data

import com.demeter.domain.model.WindowKind
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

/**
 * Stores the windows parsed from a screenshot that is waiting in Review. Only the parsed
 * values are kept — never the image or its recognised text.
 */
object ImportCodec {

    fun encode(windows: List<UsageScreenParser.ParsedWindow>): String =
        JSONArray().also { arr ->
            windows.forEach { w ->
                arr.put(
                    JSONObject()
                        .put("label", w.label)
                        .put("kind", w.kind.name)
                        .put("used", w.usedPercent ?: JSONObject.NULL)
                        .put("remaining", w.remainingPercent ?: JSONObject.NULL)
                        .put("resetAt", w.resetAt?.epochSecond ?: JSONObject.NULL)
                        .put("resetText", w.resetText ?: JSONObject.NULL)
                        .put("exhausted", w.exhausted)
                        .put("saysUsedOrLeft", w.saysUsedOrLeft)
                        .put("resetTimeShown", w.resetTimeShown),
                )
            }
        }.toString()

    fun decode(json: String): List<UsageScreenParser.ParsedWindow> = runCatching {
        val arr = JSONArray(json)
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            UsageScreenParser.ParsedWindow(
                label = o.optString("label").takeIf { it.isNotBlank() } ?: return@mapNotNull null,
                kind = runCatching { WindowKind.valueOf(o.optString("kind")) }.getOrDefault(WindowKind.CUSTOM),
                usedPercent = o.intOrNull("used"),
                remainingPercent = o.intOrNull("remaining"),
                resetAt = o.longOrNull("resetAt")?.let(Instant::ofEpochSecond),
                resetText = o.optString("resetText").takeIf { !o.isNull("resetText") && it.isNotBlank() },
                exhausted = o.optBoolean("exhausted", false),
                // Entries queued before these flags existed read as the parser's defaults.
                saysUsedOrLeft = o.optBoolean("saysUsedOrLeft", true),
                resetTimeShown = o.optBoolean("resetTimeShown", true),
            )
        }
    }.getOrDefault(emptyList())

    /**
     * The pictures in Review with only what still counts: limits that have reset since are left
     * out, and so is a picture with nothing else on it.
     */
    fun stillWaiting(pending: List<PendingImportEntity>, now: Instant): List<PendingImportEntity> = pending.mapNotNull { picture ->
        val windows = decode(picture.windowsJson)
        if (ScreenImporter.allReset(windows, now)) return@mapNotNull null
        picture.copy(windowsJson = encode(windows.filterNot { ScreenImporter.hasReset(it, now) }))
    }

    private fun JSONObject.intOrNull(key: String): Int? = if (isNull(key) || !has(key)) null else optInt(key)

    private fun JSONObject.longOrNull(key: String): Long? = if (isNull(key) || !has(key)) null else optLong(key)
}
