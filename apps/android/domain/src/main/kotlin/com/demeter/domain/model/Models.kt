package com.demeter.domain.model

import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/**
 * Providers Demeter tracks. The enum name is persisted, so entries are only ever added.
 * Display labels name the product people actually open, not the company.
 */
enum class Provider(val displayLabel: String) {
    OPENAI("ChatGPT"),
    ANTHROPIC("Claude"),
    GOOGLE("Gemini"),
    MUSE("Muse"),
    PERPLEXITY("Perplexity"),
}

/** Where a number came from, worded to go before its age: "Screenshot 14 min ago". */
enum class SourceType(val displayLabel: String) {
    MANUAL("Typed in"),
    PASTE("Pasted"),
    SCREENSHOT("Screenshot"),
    /** Read by the paired Mac helper from the provider's own usage report. */
    BRIDGE("From your Mac"),
}

/**
 * How the user reviewed this evidence. Orthogonal to extraction confidence and to
 * source authority: opening a field never makes OCR more accurate, and a user-edited
 * value becomes confirmed manual evidence rather than higher-confidence extraction.
 */
enum class ConfirmationState {
    UNREVIEWED,
    BULK_CONFIRMED,
    INDIVIDUALLY_CONFIRMED,
    USER_EDITED,
}

enum class WindowKind(val displayLabel: String, val defaultDuration: Duration?) {
    SESSION("5-hour", Duration.ofHours(5)),
    WEEKLY("Weekly", Duration.ofDays(7)),
    MONTHLY("Monthly", Duration.ofDays(30)),
    CREDITS("Credits", null),
    CUSTOM("Other", null);

    /** What a limit of this kind is called unless the person names it. */
    val usualName: String get() = if (this == CREDITS) displayLabel else "$displayLabel limit"
}

/**
 * Remaining capacity as a sealed hierarchy so "limit not exposed" and "0% left"
 * cannot be confused. Null is never used to mean zero.
 */
sealed interface CapacityState {
    /** Provider or user evidence gives a usable remaining percentage. */
    data class Known(val remainingPercent: Int) : CapacityState

    /** Evidence explicitly says no usable capacity remains. */
    data object Exhausted : CapacityState

    /** The provider does not expose a limit; remaining usage is not available. */
    data class UnknownLimit(val note: String? = null) : CapacityState
}

data class MonitoredAccount(
    val id: String,
    val provider: Provider,
    val nickname: String,
    val createdAt: Instant,
)

/**
 * One allowance measured over a period. Multiple windows per account are first-class
 * and are never aggregated into a single number.
 */
data class UsageWindow(
    val id: String,
    val accountId: String,
    val label: String,
    val kind: WindowKind,
    val capacity: CapacityState,
    val resetAt: Instant?,
    val windowDuration: Duration?,
    val observedAt: Instant,
    val source: SourceType,
    val confirmation: ConfirmationState,
    /**
     * Non-null only on a projected cycle: the stored reset passed and a documented or
     * learned fixed cadence rolled it forward. Projected windows never carry a percentage.
     */
    val projection: Projection? = null,
    /**
     * False when the screen gave the reset's date but not its time ("resets on October 31").
     * [resetAt] is then the earliest the reset can be, local midnight, and the reset may come
     * at any moment of that local day.
     */
    val resetTimeShown: Boolean = true,
) {
    val effectiveDuration: Duration? get() = windowDuration ?: kind.defaultDuration

    /**
     * When the reset has surely happened: the reset itself, or for a date-only reading the end
     * of that local day. Warnings still count down to [resetAt], the earliest it can be; only
     * "it has reset" waits for this.
     */
    fun resetCertainBy(zone: ZoneId): Instant? = resetAt?.let { resetCertainBy(it, resetTimeShown, zone) }

    /** True once the recorded figure surely belongs to a cycle that has ended. */
    fun resetHasPassed(now: Instant, zone: ZoneId): Boolean = resetCertainBy(zone)?.isAfter(now) == false
}

internal fun resetCertainBy(resetAt: Instant, timeShown: Boolean, zone: ZoneId): Instant =
    if (timeShown) resetAt else resetAt.atZone(zone).toLocalDate().plusDays(1).atStartOfDay(zone).toInstant()

/**
 * A window's latest evidence plus how its reset recurs; `at(now)` is what screens show. The
 * zone only matters for a date-only reset, which is a calendar day on this device.
 */
data class WindowState(val window: UsageWindow, val cadence: ResetCadence) {
    fun at(now: Instant, zone: ZoneId = ZoneId.systemDefault()): UsageWindow =
        CyclePolicy.current(window, cadence, now, zone)
}
