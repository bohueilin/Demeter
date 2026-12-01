package com.demeter.app.platform.capture

import com.demeter.app.data.UsageScreenParser
import com.demeter.app.platform.OcrLine
import com.demeter.domain.model.Provider
import java.time.Instant
import java.time.ZoneId

/** What the Screenshot Inbox needs to know about one screenshot. Null = not a usage screen. */
internal object ScreenAnalysis {

    data class Analysis(
        val provider: Provider?,
        val windows: List<UsageScreenParser.ParsedWindow>,
        /** Null when Demeter may apply it on its own; otherwise the plain-language reason. */
        val needsReviewBecause: String?,
    )

    fun analyze(lines: List<OcrLine>, capturedAt: Instant, zone: ZoneId): Analysis? = null
}
