package com.demeter.app.ui.screens

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.demeter.app.R
import com.demeter.app.data.ImportEvidence
import com.demeter.app.platform.NotificationHelper
import com.demeter.app.platform.TimeFormat
import com.demeter.app.ui.DemeterViewModel
import com.demeter.domain.model.CapacityState
import com.demeter.domain.model.DashboardPolicy
import com.demeter.domain.model.EvidenceAxis
import com.demeter.domain.model.FreshnessPolicy
import com.demeter.domain.model.MonitoredAccount
import com.demeter.domain.model.Provider
import com.demeter.domain.model.UsageWindow
import com.demeter.domain.model.WindowKind
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Shared 30-second clock so countdowns and ages stay honest on screen. */
@Composable
fun nowTicker(): State<Instant> = produceState(initialValue = Instant.now()) {
    while (true) {
        delay(30_000)
        value = Instant.now()
    }
}

/** Whether reminders can appear; checked on every return, as the person may have been to Android's settings. */
@Composable
fun rememberCanPost(): Boolean {
    val context = LocalContext.current
    var canPost by remember { mutableStateOf(NotificationHelper.canPost(context)) }
    LifecycleResumeEffect(Unit) {
        canPost = NotificationHelper.canPost(context)
        onPauseOrDispose { }
    }
    return canPost
}

/** One of several choices. The check says which is chosen: in the dark, the fill alone hardly shows. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Choice(selected: Boolean, label: String, onClick: () -> Unit, icon: (@Composable () -> Unit)? = null) = FilterChip(
    selected, onClick, label = { Text(label) },
    leadingIcon = if (selected) { { Icon(Icons.Filled.Check, null, Modifier.size(FilterChipDefaults.IconSize)) } } else icon,
)

/** Text so large that a row has no room for two columns. */
@Composable
internal fun isLargeText() = LocalDensity.current.fontScale >= 1.3f

// ---- Which limit speaks for a tool ----

/**
 * The limit a tool leads with: the broad weekly one people plan around, not the 5-hour one that
 * comes and goes. The others are listed on the tool's own page.
 */
fun headlineWindow(windows: List<UsageWindow>): UsageWindow? =
    windows.minWithOrNull(
        compareBy<UsageWindow> { headlineRank(it.kind) }
            // Antigravity is a side quota of a Gemini account; the app's own limit leads.
            .thenBy { if (isSideQuota(it)) 1 else 0 }
            // Within a kind, the aggregate ("All models") outranks a model-specific limit.
            .thenBy { if (it.label.contains("all", ignoreCase = true)) 0 else 1 }
            .thenBy { if (ImportEvidence.MAIN_NAME.matches(it.label)) 0 else 1 }
            // Then the newest number: a limit typed in long ago never hides the page's own.
            .thenByDescending { it.observedAt }
            .thenBy { it.label },
    )

internal fun isSideQuota(window: UsageWindow) = window.label.startsWith("Antigravity")

/** ChatGPT's "Full reset · Nov 6": an extra reset the person can use until it expires. */
internal fun isFullReset(window: UsageWindow) = window.label.startsWith("Full reset")

fun headlineRank(kind: WindowKind): Int = when (kind) {
    WindowKind.WEEKLY -> 0
    WindowKind.MONTHLY -> 1
    WindowKind.CREDITS -> 2
    WindowKind.SESSION -> 3
    WindowKind.CUSTOM -> 4
}

/**
 * The limits worth showing: one whose reset has passed says nothing about now, so it is left
 * out rather than shown as expired. A limit with no reset time stays: its figure holds.
 */
fun upcoming(windows: List<UsageWindow>, now: Instant, zone: ZoneId = ZoneId.systemDefault()): List<UsageWindow> =
    windows.filterNot { it.resetHasPassed(now, zone) }

/**
 * Limits that have reset and need a new number. One-time checkpoints ("Full reset · Nov 6")
 * don't return, so once passed they are simply gone.
 */
fun awaitingReading(windows: List<UsageWindow>, now: Instant, zone: ZoneId = ZoneId.systemDefault()): List<UsageWindow> =
    windows.filter { it.kind != WindowKind.CUSTOM && it.resetHasPassed(now, zone) }

/**
 * The upcoming limit a tool leads with. Null when it needs a number first: nothing was read yet,
 * or its limits have reset and only a one-time checkpoint is still ahead.
 */
fun currentLead(windows: List<UsageWindow>, now: Instant, zone: ZoneId = ZoneId.systemDefault()): UsageWindow? =
    headlineWindow(upcoming(windows, now, zone))
        ?.takeUnless { it.kind == WindowKind.CUSTOM && awaitingReading(windows, now, zone).isNotEmpty() }

/** The limit a tool leads with; an expired one only when it has nothing current. */
fun leadWindow(windows: List<UsageWindow>, now: Instant, zone: ZoneId = ZoneId.systemDefault()): UsageWindow? =
    currentLead(windows, now, zone) ?: headlineWindow(windows)

/** Percent left; null when the tool doesn't say, or Demeter hasn't seen it since the reset. */
fun percentLeft(window: UsageWindow): Int? = when (val cap = window.capacity) {
    is CapacityState.Known -> cap.remainingPercent.coerceAtLeast(0)
    is CapacityState.Exhausted -> 0
    is CapacityState.UnknownLimit -> null
}

fun isUsedUp(window: UsageWindow): Boolean = percentLeft(window) == 0

/**
 * The used-up 5-hour limit that keeps a tool from being used right now, whatever its weekly
 * limit still holds. Null when the tool is free to use.
 */
fun blockedBy(windows: List<UsageWindow>, now: Instant, zone: ZoneId = ZoneId.systemDefault()): UsageWindow? =
    upcoming(windows, now, zone)
        .filter { it.kind == WindowKind.SESSION && it.resetAt != null && isUsedUp(it) && !isSideQuota(it) }
        .maxByOrNull { it.resetAt!! }

/**
 * Whether an account competes for "use next". Perplexity is tracked for reference: it always
 * sits last and is never suggested.
 */
fun isRanked(account: MonitoredAccount): Boolean = account.provider != Provider.PERPLEXITY

/**
 * Tools in the order to use them: most left against the soonest reset first (see
 * DashboardPolicy.capacityAtRisk), then those waiting for a 5-hour limit, then those with
 * nothing to lose yet, used up, expired, never read, and unranked ones last. Ties keep their
 * order. Today and the widget both use this.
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
        if (!isRanked(a)) return 6
        val w = lead[a.id] ?: return 5
        return when {
            w.resetHasPassed(now, zone) -> 4
            isUsedUp(w) -> 3
            score(a) <= 0 -> 2
            blockedBy(windows[a.id].orEmpty(), now, zone) != null -> 1
            else -> 0
        }
    }
    return accounts.sortedWith(
        compareBy<MonitoredAccount> { tier(it) }.thenByDescending { score(it) }.thenBy(nullsLast()) { lead[it.id]?.resetAt },
    )
}

// ---- Saying it in words ----

const val NEEDS_NUMBER = "Has reset. Needs a new number."

/** The line about a limit's reset, for a limit that [upcoming] keeps. */
fun resetLine(window: UsageWindow, now: Instant, zone: ZoneId = ZoneId.systemDefault()): String {
    val resetAt = window.resetAt
        ?: return if (isSideQuota(window)) "Starts when you first use it" else "No reset time yet"
    val at = TimeFormat.untilReset(resetAt, window.resetTimeShown, now, zone)
    return when {
        // Rolled forward from the last reset seen: the new cycle's number is still to come.
        window.projection != null -> NEEDS_NUMBER
        isUsedUp(window) -> "Used up. Back $at"
        isFullReset(window) -> "Expires $at"
        else -> "Resets $at"
    }
}

/** An old number overstates what is left: usage only grows until the reset. */
fun isOld(window: UsageWindow, now: Instant): Boolean =
    FreshnessPolicy.evidenceAxis(window.observedAt, window.effectiveDuration, now) == EvidenceAxis.STALE

/** The title for the tool to use next. An old number can name the wrong tool, so it asks for a look first. */
fun nextTitle(name: String, window: UsageWindow, now: Instant): String =
    if (FreshnessPolicy.isCurrent(window, now)) "Use $name next" else "Check $name first"

/** "That's about 36% a day until then."; null under a day, or with nothing to use up. */
fun paceLine(window: UsageWindow, now: Instant, zone: ZoneId = ZoneId.systemDefault()): String? =
    DashboardPolicy.percentPerDay(window, now, zone)?.let { "That's about $it% a day until then." }

@DrawableRes
internal fun providerLogoRes(provider: Provider): Int = when (provider) {
    Provider.OPENAI -> R.drawable.ic_provider_openai
    Provider.ANTHROPIC -> R.drawable.ic_provider_anthropic
    Provider.GOOGLE -> R.drawable.ic_provider_google
    Provider.MUSE -> R.drawable.ic_provider_muse
    Provider.PERPLEXITY -> R.drawable.ic_provider_perplexity
}

// ---- Shared pieces of screens ----

/** The provider's mark on white. The name is always written beside it, so it says nothing itself. */
@Composable
fun ProviderBadge(provider: Provider, modifier: Modifier = Modifier, diameter: Dp = 40.dp) {
    Box(
        modifier.size(diameter).clip(CircleShape).background(Color.White),
        contentAlignment = Alignment.Center,
    ) {
        Image(painterResource(providerLogoRes(provider)), contentDescription = null, Modifier.size(diameter * 0.75f))
    }
}

/** "72% left" in one piece: it never breaks across lines, and TalkBack reads it in one go. */
@Composable
fun AmountLeft(percent: Int, size: TextUnit, style: TextStyle) = Text(
    buildAnnotatedString {
        withStyle(SpanStyle(fontSize = size, fontWeight = FontWeight.Bold)) { append("$percent%") }
        append("\u00A0left")
    },
    style = style,
    lineHeight = size * 1.1f,
)

/** How much is left, as a bar. The number is always written beside it. */
@Composable
fun AmountBar(percent: Int, color: Color, track: Color, modifier: Modifier = Modifier, height: Dp = 4.dp) {
    Box(modifier.fillMaxWidth().height(height).clip(CircleShape).background(track)) {
        Box(Modifier.fillMaxWidth(percent.coerceIn(0, 100) / 100f).fillMaxHeight().clip(CircleShape).background(color))
    }
}

/** Wide enough to read, narrow enough that lines don't stretch across a tablet. */
val PAGE_WIDTH = 640.dp

/** A page below Today: back, a title, one scrolling column, and at most one main button under it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Page(
    title: String,
    onBack: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
    mainButton: @Composable () -> Unit = {},
    snackbar: SnackbarHostState = remember { SnackbarHostState() },
    content: @Composable ColumnScope.() -> Unit,
) {
    Scaffold(
        modifier = Modifier.imePadding(),
        topBar = {
            TopAppBar(
                title = { Text(title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
                actions = actions,
            )
        },
        bottomBar = mainButton,
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = PAGE_WIDTH).fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(start = 20.dp, top = 4.dp, end = 20.dp, bottom = 24.dp),
                content = content,
            )
        }
    }
}

/** The one main thing to do on a page, always in reach at the bottom. */
@Composable
fun MainButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 8.dp), Alignment.Center) {
        Button(onClick, Modifier.widthIn(max = PAGE_WIDTH).fillMaxWidth().heightIn(min = 52.dp), enabled) {
            Text(text, style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
fun SectionTitle(text: String) = Text(
    text,
    style = MaterialTheme.typography.titleMedium,
    fontWeight = FontWeight.SemiBold,
    modifier = Modifier.padding(top = 24.dp, bottom = 8.dp).semantics { heading() },
)

/** For a text button under some text: takes back the button's own side padding, so the words line up. */
val FlushLeft: Modifier = Modifier.offset(x = (-12).dp)

/** The whole row is the switch, so TalkBack reads its title with it. [inset] is for a row in a card. */
@Composable
fun SwitchRow(title: String, detail: String?, checked: Boolean, inset: Dp = 0.dp, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .toggleable(checked, role = Role.Switch, onValueChange = onChange).padding(horizontal = inset, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            detail?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

/**
 * Shows [DemeterViewModel.message] once, with its Undo. Leaving the page ends it, unless it was
 * set just as the page closed: then it is for the next one.
 */
@Composable
fun messageHost(viewModel: DemeterViewModel): SnackbarHostState {
    val snackbar = remember { SnackbarHostState() }
    val message = viewModel.message.value
    LaunchedEffect(message) {
        if (message == null) return@LaunchedEffect
        var seen = false
        launch {
            delay(1_000)
            seen = true
        }
        try {
            val result = snackbar.showSnackbar(
                message.text,
                actionLabel = "Undo".takeIf { message.undo.isNotEmpty() },
                duration = SnackbarDuration.Long,
            )
            seen = true
            if (result == SnackbarResult.ActionPerformed) viewModel.undo(message.undo)
        } finally {
            if (seen && viewModel.message.value == message) viewModel.message.value = null
        }
    }
    return snackbar
}
