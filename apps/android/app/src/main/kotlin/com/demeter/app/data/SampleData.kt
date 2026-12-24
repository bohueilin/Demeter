package com.demeter.app.data

import com.demeter.domain.model.ConfirmationState
import com.demeter.domain.model.Provider
import com.demeter.domain.model.SourceType
import com.demeter.domain.model.WindowKind
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * "See an example": five tools with made-up numbers, one of them worth using soon and one
 * already used up. Clearly marked, and removed in one tap from Today.
 */
object SampleData {

    /** Ends every example account's name, until real numbers are saved to it. */
    const val SUFFIX = " (sample)"

    /** Marks every seeded row: made-up figures, never the user's own. */
    const val NOTE = "Sample data"

    /** Marks a sample window removed because its account started holding real evidence. */
    const val ADOPTION_TOMBSTONE_NOTE = "Removed — sample data replaced by your own"

    suspend fun seed(db: DemeterDb) {
        val now = Instant.now()

        suspend fun tool(provider: Provider, checkedAgo: Duration, vararg limits: Limit) {
            val accountId = UUID.randomUUID().toString()
            db.accountDao().upsert(AccountEntity(accountId, provider.name, provider.displayLabel + SUFFIX, now.epochSecond))
            limits.forEach { limit ->
                db.evidenceDao().insert(
                    WindowEvidenceEntity(
                        windowId = UUID.randomUUID().toString(),
                        accountId = accountId,
                        label = limit.label,
                        kind = limit.kind.name,
                        capacityType = if (limit.left == 0) "EXHAUSTED" else "KNOWN",
                        remainingPercent = limit.left.takeIf { it > 0 },
                        resetAtEpochSec = now.plus(limit.resetsIn).epochSecond,
                        durationMinutes = limit.kind.defaultDuration?.toMinutes(),
                        observedAtEpochSec = now.minus(checkedAgo).epochSecond,
                        source = SourceType.SCREENSHOT.name,
                        confirmation = ConfirmationState.USER_EDITED.name,
                        note = NOTE,
                    ),
                )
            }
        }

        val hour = Duration.ofHours(1)
        val day = Duration.ofDays(1)
        tool(
            Provider.ANTHROPIC, Duration.ofMinutes(25),
            Limit("Weekly limit", WindowKind.WEEKLY, 72, day.multipliedBy(2).plus(hour)),
            Limit("5-hour limit", WindowKind.SESSION, 64, hour.multipliedBy(3)),
        )
        tool(
            Provider.OPENAI, Duration.ofMinutes(25),
            Limit("Weekly limit", WindowKind.WEEKLY, 55, day.multipliedBy(4)),
            Limit("5-hour limit", WindowKind.SESSION, 88, hour.multipliedBy(4)),
        )
        tool(Provider.GOOGLE, hour.multipliedBy(3), Limit("Weekly limit", WindowKind.WEEKLY, 68, day.multipliedBy(6)))
        tool(Provider.MUSE, hour.multipliedBy(3), Limit("Weekly limit", WindowKind.WEEKLY, 0, day.multipliedBy(3)))
        tool(Provider.PERPLEXITY, hour.multipliedBy(3), Limit("Monthly limit", WindowKind.MONTHLY, 90, day.multipliedBy(12)))
    }

    private class Limit(val label: String, val kind: WindowKind, val left: Int, val resetsIn: Duration)
}
