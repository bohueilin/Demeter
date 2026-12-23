package com.demeter.app.ui.screens

import android.content.Context
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Help
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.PriorityHigh
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.demeter.app.R
import com.demeter.app.platform.ProviderLinks
import com.demeter.app.platform.TimeFormat
import com.demeter.domain.model.EvidenceAxis
import com.demeter.domain.model.DashboardPolicy
import com.demeter.domain.model.MonitoredAccount
import com.demeter.domain.model.Provider
import com.demeter.domain.model.UsageAxis
import com.demeter.domain.model.UsageWindow
import com.demeter.domain.model.WindowKind
import com.demeter.app.ui.theme.statusColors
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId

/** Shared 30-second clock so countdowns and freshness labels stay honest on screen. */
@Composable
fun nowTicker(): State<Instant> = produceState(initialValue = Instant.now()) {
    while (true) {
        delay(30_000)
        value = Instant.now()
    }
}

data class AxisBadge(val text: String, val color: Color, val icon: ImageVector)

@Composable
fun usageBadge(axis: UsageAxis, window: UsageWindow, now: Instant): AxisBadge {
    val colors = statusColors()
    return when (axis) {
        UsageAxis.HEALTHY -> AxisBadge("Healthy", colors.healthy, Icons.Filled.Check)
        UsageAxis.USE_SOON -> AxisBadge("Use soon", colors.useSoon, Icons.Filled.Schedule)
        // A date-only reset counts in days ("today", "tomorrow"), as the card's subtitle does.
        UsageAxis.URGENT -> AxisBadge(
            "Use it — resets ${window.resetAt?.let { TimeFormat.untilReset(it, window.resetTimeShown, now) } ?: "soon"}",
            colors.urgent,
            Icons.Filled.PriorityHigh,
        )
        UsageAxis.EXHAUSTED -> AxisBadge("Exhausted", colors.exhausted, Icons.Filled.HourglassEmpty)
        UsageAxis.RESET_PASSED -> AxisBadge("Reset likely happened", colors.useSoon, Icons.Filled.Refresh)
        // A projected cycle's capacity exists at the provider — Demeter just hasn't seen it
        // since the reset. Say that, rather than implying the provider hides it.
        UsageAxis.UNKNOWN -> if (window.projection != null) {
            AxisBadge("New cycle — not checked yet", colors.unknown, Icons.Filled.Refresh)
        } else {
            AxisBadge("Remaining not available", colors.unknown, Icons.Filled.Help)
        }
    }
}

@Composable
fun evidenceBadge(axis: EvidenceAxis, window: UsageWindow, now: Instant): AxisBadge {
    val colors = statusColors()
    val updated = "Updated ${TimeFormat.agoPhrase(window.observedAt, now)}"
    return when (axis) {
        EvidenceAxis.CURRENT -> AxisBadge(updated, colors.healthy, Icons.Filled.Check)
        EvidenceAxis.AGING -> AxisBadge(updated, colors.useSoon, Icons.Filled.Schedule)
        EvidenceAxis.STALE -> AxisBadge("Stale · $updated", colors.staleEvidence, Icons.Filled.Error)
    }
}

@Composable
fun blockedBadge(): AxisBadge =
    AxisBadge("Notifications off", statusColors().urgent, Icons.Filled.NotificationsOff)

@Composable
fun Badge(badge: AxisBadge, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .background(badge.color.copy(alpha = 0.14f), RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(badge.icon, contentDescription = null, tint = badge.color, modifier = Modifier.size(14.dp))
        // Status hue lives in the icon + pill; the words stay onSurface so the product's
        // truth claims ("Updated 25m ago", "Stale") read at >= 7.8:1 instead of 2.3-3.7:1.
        Text(badge.text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface)
    }
}

/**
 * A reset in the past means the recorded figure describes a cycle that has already ended. A
 * reset the screen gave only by date counts as passed once that local day is over, not at its
 * midnight: until then it may still be hours away.
 */
fun resetPassed(window: UsageWindow, now: Instant): Boolean =
    window.resetHasPassed(now, ZoneId.systemDefault())

/** How full a ring may be drawn: null (track only) when the figure is unknown or out of date. */
fun ringPercent(window: UsageWindow, now: Instant): Int? {
    if (resetPassed(window, now)) return null
    return when (val cap = window.capacity) {
        is com.demeter.domain.model.CapacityState.Known -> cap.remainingPercent
        is com.demeter.domain.model.CapacityState.Exhausted -> 0
        is com.demeter.domain.model.CapacityState.UnknownLimit -> null
    }
}

/**
 * The value a card leads with. Unknown limits lead with the reset countdown, never a fake %,
 * and a passed reset never shows last cycle's figure as if it still applied.
 */
fun primaryMetric(window: UsageWindow, now: Instant, zone: ZoneId = ZoneId.systemDefault()): Pair<String, String> {
    if (window.resetHasPassed(now, zone)) return "Reset" to "passed"
    return when (val cap = window.capacity) {
        is com.demeter.domain.model.CapacityState.Known ->
            "${cap.remainingPercent}%" to "left"

        is com.demeter.domain.model.CapacityState.Exhausted ->
            "0%" to "left"

        is com.demeter.domain.model.CapacityState.UnknownLimit -> {
            val resetAt = window.resetAt
            when {
                resetAt == null -> "—" to "until reset"
                // A date-only reset has no countdown, only its day: "Tomorrow" / "resets".
                !window.resetTimeShown ->
                    TimeFormat.untilReset(resetAt, false, now, zone).replaceFirstChar { it.uppercase() } to "resets"
                else -> TimeFormat.untilPhrase(resetAt, now).removePrefix("in ") to "until reset"
            }
        }
    }
}

/**
 * Circular capacity gauge. A known percentage fills the ring in its status color; an
 * unknown limit draws only the track and leads with the reset countdown in the center —
 * the ring never invents a fill for capacity we don't actually know.
 */
@Composable
fun UsageRing(
    percent: Int?,
    color: Color,
    centerTop: String,
    centerBottom: String,
    modifier: Modifier = Modifier,
    diameter: Dp = 88.dp,
    strokeWidth: Dp = 9.dp,
) {
    // Unknown-limit rings are ONLY a track, so it must read against the card
    // (outline: 3.06:1 light / 3.44:1 dark). Known-percentage rings keep the quiet
    // surfaceVariant track instead — there the legibility that matters is the
    // fill-vs-track boundary (3.3–7.3:1), which an outline track would collapse
    // to ~1:1 against the healthy fill.
    val track = if (percent == null) {
        MaterialTheme.colorScheme.outline
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    // The box grows with the user's font scale so the sp-sized center text never
    // collides with the ring stroke at accessibility text sizes.
    val ringScale = LocalDensity.current.fontScale
    Box(modifier.size(diameter * ringScale), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val sw = strokeWidth.toPx()
            val topLeft = Offset(sw / 2f, sw / 2f)
            val arcSize = Size(size.width - sw, size.height - sw)
            drawArc(
                color = track, startAngle = -90f, sweepAngle = 360f, useCenter = false,
                topLeft = topLeft, size = arcSize,
                style = Stroke(width = sw, cap = StrokeCap.Round),
            )
            if (percent != null) {
                drawArc(
                    color = color, startAngle = -90f,
                    sweepAngle = percent.coerceIn(0, 100) / 100f * 360f, useCenter = false,
                    topLeft = topLeft, size = arcSize,
                    style = Stroke(width = sw, cap = StrokeCap.Round),
                )
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                centerTop,
                // Percentages ("81%") get the big size step; longer countdowns
                // ("23h 59m") stay at titleMedium so they never paint over the
                // ring stroke or wrap inside it.
                style = if (centerTop.length <= 5) {
                    MaterialTheme.typography.titleLarge
                } else {
                    MaterialTheme.typography.titleMedium
                },
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                // Short values stay on one line; longer phrases ("already passed")
                // may stack on two rather than clip mid-word.
                maxLines = if (centerTop.length <= 5) 1 else 2,
            )
            Text(
                centerBottom,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// ---- Which window a card leads with ----

/**
 * Prefers the broad recurring budget (the weekly "all models" allowance) over the short
 * 5-hour session. The session churns every few hours and is noisy at a glance; the weekly
 * limit is the number people actually plan around. Everything else still shows as a note.
 */
fun headlineWindow(windows: List<UsageWindow>): UsageWindow? =
    windows.minWithOrNull(
        compareBy<UsageWindow> { headlineRank(it.kind) }
            // Antigravity is a side quota of a Gemini account; the app's own limit leads.
            .thenBy { if (it.label.startsWith("Antigravity")) 1 else 0 }
            // Within a kind, the aggregate ("All models") outranks a model-specific limit.
            .thenBy { if (it.label.contains("all", ignoreCase = true)) 0 else 1 }
            .thenBy { it.label },
    )

/**
 * The windows worth showing: a limit whose reset has passed says nothing about now, so it is
 * left out rather than shown as expired. A window with no reset time stays — its figure holds.
 */
fun upcoming(windows: List<UsageWindow>, now: Instant, zone: ZoneId = ZoneId.systemDefault()): List<UsageWindow> =
    windows.filterNot { it.resetHasPassed(now, zone) }

/**
 * Expired limits that will come round again and need a new reading. One-time checkpoints
 * ("Full reset · Nov 6") don't return, so once passed they are simply gone.
 */
fun awaitingReading(windows: List<UsageWindow>, now: Instant, zone: ZoneId = ZoneId.systemDefault()): List<UsageWindow> =
    windows.filter { it.kind != WindowKind.CUSTOM && it.resetHasPassed(now, zone) }

/** The upcoming window an account leads with; an expired one only when it has nothing else. */
fun leadWindow(windows: List<UsageWindow>, now: Instant, zone: ZoneId = ZoneId.systemDefault()): UsageWindow? =
    headlineWindow(upcoming(windows, now, zone)) ?: headlineWindow(windows)

/**
 * Whether an account competes for "what to use next". Perplexity is tracked for reference: it
 * always sits last, with no rank, and is never suggested.
 */
fun isRanked(account: MonitoredAccount): Boolean = account.provider != Provider.PERPLEXITY

/**
 * Accounts by what to use next: most left against the soonest reset first (see
 * DashboardPolicy.capacityAtRisk), then figures with nothing to lose yet, then used-up ones by
 * how soon they return, then expired, then never read, and unranked ones last. Ties keep their order. Today and the
 * widget both use this.
 */
fun byUrgency(
    accounts: List<MonitoredAccount>,
    windows: Map<String, List<UsageWindow>>,
    now: Instant,
    zone: ZoneId = ZoneId.systemDefault(),
): List<MonitoredAccount> {
    val lead = accounts.associate { it.id to leadWindow(windows[it.id].orEmpty(), now, zone) }
    fun score(a: MonitoredAccount) = lead[a.id]?.let { DashboardPolicy.capacityAtRisk(it, now, zone) } ?: 0.0
    fun tier(a: MonitoredAccount): Int {
        if (!isRanked(a)) return 5
        val w = lead[a.id] ?: return 4
        return when (DashboardPolicy.usageAxis(w, now, zone)) {
            UsageAxis.RESET_PASSED -> 3
            UsageAxis.EXHAUSTED -> 2
            else -> if (score(a) > 0) 0 else 1
        }
    }
    return accounts.sortedWith(
        compareBy<MonitoredAccount> { tier(it) }.thenByDescending { score(it) }.thenBy(nullsLast()) { lead[it.id]?.resetAt },
    )
}

/** Stands in for the reset line when there is none. */
fun noResetNote(window: UsageWindow): String =
    if (window.label.startsWith("Antigravity")) "Reset is set when you first use it" else "No reset time known"

/** "3d" of runway as an amount: "about 20% a day uses it all"; null under a day. */
fun paceNote(window: UsageWindow, now: Instant): String? =
    DashboardPolicy.percentPerDay(window, now)?.let { "about $it% a day uses it all" }

/** What a card without a current reading asks for, naming the page when Demeter knows it. */
fun needsReading(provider: Provider): String =
    if (provider == Provider.MUSE) {
        "No current reading. In Muse, open Settings and take a screenshot. Or tap to enter it."
    } else {
        "No current reading. Open the usage page and take a screenshot. Or tap to enter it."
    }

fun headlineRank(kind: WindowKind): Int = when (kind) {
    WindowKind.WEEKLY -> 0
    WindowKind.MONTHLY -> 1
    WindowKind.CREDITS -> 2
    WindowKind.SESSION -> 3
    WindowKind.CUSTOM -> 4
}

// ---- Provider identity & launch ----

/** Bundled marks for providers that have one; others render as a monogram. */
@DrawableRes
fun providerLogoRes(provider: Provider): Int? = when (provider) {
    Provider.OPENAI -> R.drawable.ic_provider_openai
    Provider.ANTHROPIC -> R.drawable.ic_provider_anthropic
    Provider.GOOGLE -> R.drawable.ic_provider_google
    Provider.MUSE -> R.drawable.ic_provider_muse
    Provider.PERPLEXITY -> R.drawable.ic_provider_perplexity
}

/**
 * Identity colour per provider. Each clears 3:1 as a selection border against its own 12%
 * tint in both themes; the two monogram providers also clear 4.5:1 for white text
 * (Perplexity 5.02:1, Muse 5.03:1).
 */
fun providerAccent(provider: Provider): Color = when (provider) {
    Provider.OPENAI -> Color(0xFF10877A)
    Provider.ANTHROPIC -> Color(0xFFAD5528)
    Provider.GOOGLE -> Color(0xFF1A63DC)
    Provider.PERPLEXITY -> Color(0xFF1F7A85)
    Provider.MUSE -> Color(0xFF0F67EC)
}

/**
 * Hands the provider's URL to the system, which opens their official app if installed (or the
 * browser otherwise). Demeter never loads it itself — that is why this needs no INTERNET
 * permission and leaves the app's no-network guarantee intact.
 */
fun openProvider(context: Context, provider: Provider) = ProviderLinks.openHome(context, provider)

/** Opens the provider's usage page (or its app when it has no addressable one). */
fun openUsagePage(context: Context, provider: Provider) = ProviderLinks.openUsage(context, provider)

/** Circular provider badge: the bundled mark on white, or a monogram in the identity colour. */
@Composable
fun ProviderBadge(provider: Provider, modifier: Modifier = Modifier, diameter: Dp = 40.dp) {
    val logo = providerLogoRes(provider)
    Box(
        modifier
            .size(diameter)
            .clip(CircleShape)
            .background(if (logo != null) Color.White else providerAccent(provider)),
        contentAlignment = Alignment.Center,
    ) {
        if (logo != null) {
            Image(
                painter = painterResource(logo),
                contentDescription = provider.displayLabel,
                modifier = Modifier.size(diameter * 0.75f),
            )
        } else {
            Text(
                provider.displayLabel.take(1),
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = (diameter.value * 0.45f).sp,
                modifier = Modifier.semantics { contentDescription = provider.displayLabel },
            )
        }
    }
}
