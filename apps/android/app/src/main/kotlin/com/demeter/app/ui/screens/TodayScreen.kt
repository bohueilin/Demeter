@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.demeter.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.demeter.app.platform.ProviderLinks
import com.demeter.app.platform.TimeFormat
import com.demeter.app.ui.DemeterViewModel
import com.demeter.app.ui.theme.DemeterColors
import com.demeter.domain.model.DashboardPolicy
import com.demeter.domain.model.FreshnessPolicy
import com.demeter.domain.model.MonitoredAccount
import com.demeter.domain.model.Provider
import com.demeter.domain.model.SourceType
import com.demeter.domain.model.UsageWindow
import java.time.Instant
import java.time.ZoneId

/**
 * The one question the app answers: which AI tool to use next. The red card says it; the rest
 * of the list is what comes after.
 */
@Composable
fun TodayScreen(
    viewModel: DemeterViewModel,
    onAddTool: () -> Unit,
    onOpenTool: (accountId: String) -> Unit,
    onOpenSettings: () -> Unit,
    onUpdate: (accountId: String?) -> Unit,
    onEditReminder: (accountId: String, windowId: String) -> Unit,
    onOpenReview: () -> Unit,
    onOpenCapture: () -> Unit,
    onOpenAutomatic: () -> Unit,
) {
    // Null until the first read, so "add your tools" never flashes before the tools arrive.
    val loaded by viewModel.repo.accounts().collectAsStateWithLifecycle<List<MonitoredAccount>?>(initialValue = null)
    val accounts = loaded.orEmpty()
    val states by viewModel.repo.windowStates().collectAsStateWithLifecycle(initialValue = emptyList())
    val rules by viewModel.repo.rules().collectAsStateWithLifecycle(initialValue = emptyList())
    val now by nowTicker()
    // Each limit as it stands right now: a fixed weekly reset that has passed is rolled forward
    // to its current cycle, never left showing last week's numbers.
    val limits = remember(states, now) { states.map { it.at(now) }.groupBy { it.accountId } }

    val order = byUrgency(accounts, limits, now)
    val next = nextToUse(order, limits, now)
    val (ranked, unranked) = order.filter { it.id != next?.id }.partition(::isRanked)

    var remindersFor by remember { mutableStateOf<Pair<MonitoredAccount, UsageWindow>?>(null) }
    remindersFor?.let { (account, limit) ->
        QuickReminderSheet(
            name = account.nickname,
            limit = limit,
            rule = rules.firstOrNull { it.windowId == limit.id },
            viewModel = viewModel,
            onAllOptions = {
                remindersFor = null
                onEditReminder(account.id, limit.id)
            },
            onDismiss = { remindersFor = null },
        )
    }

    val notice = todayNotice(viewModel, accounts, limits, rules, onOpenReview, onOpenCapture, onOpenAutomatic, onAddTool)
    // Pulling asks for the Mac's latest file, so there is nothing to pull for without one.
    val canPull = viewModel.captureVersion.intValue.let { viewModel.capture.bridgeUri != null }
    val pull = rememberPullToRefreshState()
    var refreshing by remember { mutableStateOf(false) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Demeter", Modifier.padding(start = 4.dp), fontWeight = FontWeight.SemiBold) }, // in line with the cards
                actions = {
                    IconButton(onClick = onAddTool) { Icon(Icons.Filled.Add, contentDescription = "Add a tool") }
                    IconButton(onClick = onOpenSettings) { Icon(Icons.Filled.Settings, contentDescription = "Settings") }
                },
            )
        },
        snackbarHost = { SnackbarHost(messageHost(viewModel)) },
        bottomBar = {
            if (accounts.isNotEmpty()) MainButton(if (limits.isEmpty()) "Add my numbers" else "Update my numbers") { onUpdate(null) }
        },
    ) { padding ->
        Box(
            Modifier.fillMaxSize().padding(padding).pullToRefresh(refreshing, pull, enabled = canPull) {
                refreshing = true
                viewModel.runCaptureNow {
                    refreshing = false
                    viewModel.message.value = DemeterViewModel.Message(it)
                }
            },
            Alignment.TopCenter,
        ) {
            LazyColumn(
                Modifier.widthIn(max = PAGE_WIDTH).fillMaxSize(),
                contentPadding = PaddingValues(start = 20.dp, top = 4.dp, end = 20.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (viewModel.picturesReading.intValue > 0) {
                    item(key = "reading") {
                        Column(Modifier.animateItem()) {
                            Text("Reading your picture…", style = MaterialTheme.typography.bodyMedium)
                            Spacer(Modifier.height(6.dp))
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                    }
                }
                if (loaded != null) {
                    item(key = "next") {
                        val limit = next?.let { currentLead(limits[it.id].orEmpty(), now) }
                        when {
                            accounts.isEmpty() -> CalmCard(
                                "Which AI tools do you use?",
                                "Add them, and Demeter tells you which one to use next.",
                                Modifier.animateItem(),
                                "Choose my tools" to onAddTool,
                            )
                            next != null && limit != null -> UseNextCard(
                                next, limit, leadLine(limit, limits[next.id].orEmpty(), now), now,
                                reminderOn = rules.any { it.windowId == limit.id && it.enabled },
                                onOpen = { onOpenTool(next.id) },
                                onReminders = { remindersFor = next to limit },
                                onOpenAutomatic = onOpenAutomatic,
                                modifier = Modifier.animateItem(),
                            )
                            else -> {
                                val (title, body) = nothingToRush(order, limits, now)
                                CalmCard(title, body, Modifier.animateItem())
                            }
                        }
                    }
                }
                notice?.let { item(key = "notice") { NoticeCard(it, Modifier.animateItem()) } }
                if (ranked.isNotEmpty()) item(key = "then") { ListLabel(if (next != null) "After that" else "Your tools") }
                fun rows(tools: List<MonitoredAccount>) = items(tools, key = { it.id }) { account ->
                    val recorded = limits[account.id].orEmpty()
                    val limit = currentLead(recorded, now)
                    ToolRow(
                        account = account,
                        limit = limit,
                        line = when {
                            recorded.isEmpty() -> "No numbers yet"
                            limit == null -> NEEDS_NUMBER
                            isUsedUp(limit) -> leadLine(limit, recorded, now)
                            else -> blockedBy(recorded, now)?.let { waitLine(it, now) } ?: leadLine(limit, recorded, now)
                        },
                        // Never read, already reset, or rolled forward: nothing to show, only a number to ask for.
                        ask = when {
                            recorded.isEmpty() -> "Add"
                            limit == null || limit.projection != null -> "Update"
                            else -> null
                        },
                        isWaiting = blockedBy(recorded, now) != null, // some left, but not to use now
                        now = now,
                        reminderOn = limit != null && rules.any { it.windowId == limit.id && it.enabled },
                        onOpen = { onOpenTool(account.id) },
                        onUpdate = { onUpdate(account.id) },
                        onReminders = { limit?.let { remindersFor = account to it } },
                        // Positions animate; the numbers themselves never do.
                        modifier = Modifier.animateItem(),
                    )
                }
                rows(ranked)
                if (unranked.isNotEmpty()) item(key = "also") { ListLabel("Tracked, never suggested") }
                rows(unranked)
            }
            if (canPull) PullToRefreshDefaults.Indicator(pull, refreshing)
        }
    }
}

/** The tool to use next, if one stands out: the first in line that is free to use right now. */
internal fun nextToUse(
    order: List<MonitoredAccount>,
    limits: Map<String, List<UsageWindow>>,
    now: Instant,
    zone: ZoneId = ZoneId.systemDefault(),
): MonitoredAccount? {
    val free = order.filter { isRanked(it) && blockedBy(limits[it.id].orEmpty(), now, zone) == null }
    val best = DashboardPolicy.suggestedNext(
        free.mapNotNull { currentLead(limits[it.id].orEmpty(), now, zone) }, now, zone,
    )
    return free.firstOrNull { it.id == best?.accountId }
}

/** What to say when no tool stands out: a title and one line. */
internal fun nothingToRush(
    order: List<MonitoredAccount>,
    limits: Map<String, List<UsageWindow>>,
    now: Instant,
    zone: ZoneId = ZoneId.systemDefault(),
): Pair<String, String> {
    val ranked = order.filter(::isRanked)
    val tools = ranked.ifEmpty { order }
    // What is known of a tool since its last reset: its main limit, or the 5-hour one it waits for.
    fun knownLimit(tool: MonitoredAccount): UsageWindow? {
        val recorded = limits[tool.id].orEmpty()
        return currentLead(recorded, now, zone)?.takeIf { it.projection == null } ?: blockedBy(recorded, now, zone)
    }
    // The others may well be free to use.
    val known = tools.mapNotNull { tool -> knownLimit(tool)?.let { tool to it } }
    // Perplexity alone is never suggested, so that isn't promised.
    val then = if (ranked.isEmpty()) "Then Demeter can show what's left and when it resets." else "Then Demeter can tell you which tool to use next."
    if (known.isEmpty()) return "Add your numbers" to then

    fun soonest(limits: List<Pair<MonitoredAccount, UsageWindow>>): Pair<String, String>? =
        limits.filter { it.second.resetAt != null }.minByOrNull { it.second.resetAt!! }?.let { (tool, limit) ->
            tool.nickname to TimeFormat.untilReset(limit.resetAt!!, limit.resetTimeShown, now, zone)
        }
    // What keeps each of them from being used now: its used-up main limit, or its 5-hour one.
    val waiting = known.mapNotNull { (tool, lead) ->
        (lead.takeIf(::isUsedUp) ?: blockedBy(limits[tool.id].orEmpty(), now, zone))?.let { tool to it }
    }
    if (waiting.size < known.size) {
        val (tool, reset) = soonest(known) ?: return "Add a reset time" to then
        // Only Perplexity: Demeter never suggests it, however much would be lost.
        if (ranked.isEmpty()) return "Next reset: $tool" to "It resets $reset."
        return "Nothing to rush" to "Next reset: $tool, $reset."
    }
    // A tool that only waits for its 5-hour limit still has some left, and so may Perplexity.
    val someLeft = order.any { tool -> knownLimit(tool)?.let { !isUsedUp(it) } == true }
    tools.firstOrNull { tool -> known.none { it.first == tool } }?.let {
        val why = if (someLeft) "There is nothing else to suggest." else "Every tool with a number is used up."
        return "Try ${it.nickname}" to "$why Add ${it.nickname}'s number to see what's left."
    }
    val title = if (someLeft) "Nothing to suggest" else "Everything is used up"
    val (tool, reset) = soonest(waiting) ?: return title to "Demeter doesn't know yet when the next tool comes back."
    return title to "$tool is back first: $reset."
}

/** "Current session: used up. Back in 2h 59m" */
private fun waitLine(limit: UsageWindow, now: Instant): String =
    "${limit.label}: used up. Back ${TimeFormat.untilReset(limit.resetAt!!, limit.resetTimeShown, now)}"

/** When [lead] resets, naming it when it only stands in for the tool's main limit, which has reset. */
internal fun leadLine(lead: UsageWindow, recorded: List<UsageWindow>, now: Instant, zone: ZoneId = ZoneId.systemDefault()): String {
    val standsIn = isSideQuota(lead) || lead.id != headlineWindow(recorded)?.id
    return (if (standsIn) "${lead.label} · " else "") + resetLine(lead, now, zone)
}

@Composable
private fun ListLabel(text: String) = Text(
    text,
    style = MaterialTheme.typography.titleSmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.padding(top = 10.dp).semantics { heading() },
)

/** The one thing to act on. Nothing else on the page is red. */
@Composable
private fun UseNextCard(
    account: MonitoredAccount,
    limit: UsageWindow,
    line: String,
    now: Instant,
    reminderOn: Boolean,
    onOpen: () -> Unit,
    onReminders: () -> Unit,
    onOpenAutomatic: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val percent = percentLeft(limit) ?: 0 // a suggestion always has a number
    val isCurrent = FreshnessPolicy.isCurrent(limit, now)
    // The Mac reads Antigravity's limit, which Gemini's usage page doesn't show.
    val onlyMacKnows = !isCurrent && limit.source == SourceType.BRIDGE && account.provider == Provider.GOOGLE
    Card(
        onClick = onOpen,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = DemeterColors.UseNext, contentColor = Color.White),
    ) {
        Column(Modifier.padding(start = 20.dp, top = 16.dp, end = 20.dp, bottom = 20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ProviderBadge(account.provider, diameter = 48.dp)
                Spacer(Modifier.width(14.dp))
                Text(
                    nextTitle(account.nickname, limit, now),
                    Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                )
                ReminderBell(account.nickname, reminderOn, Color.White, onReminders)
            }
            Spacer(Modifier.height(12.dp))
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                AmountLeft(percent, 44.sp, MaterialTheme.typography.titleLarge)
                Text(
                    "${limit.source.displayLabel} ${TimeFormat.agoPhrase(limit.observedAt, now)}",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.align(Alignment.Bottom).padding(bottom = 6.dp),
                )
            }
            Spacer(Modifier.height(8.dp))
            AmountBar(percent, Color.White, Color.White.copy(alpha = 0.3f), height = 8.dp)
            Spacer(Modifier.height(12.dp))
            Text(line, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            // An old number overstates what is left, so no pace is worked out from it.
            val pace = if (isCurrent) paceLine(limit, now) else "You may have less by now."
            pace?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = {
                    when {
                        onlyMacKnows -> onOpenAutomatic()
                        isCurrent -> ProviderLinks.openHome(context, account.provider)
                        else -> ProviderLinks.openUsage(context, account.provider)
                    }
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = DemeterColors.UseNext),
            ) {
                Text(
                    if (onlyMacKnows) "Check automatic updates" else "Open ${account.provider.displayLabel}",
                    style = MaterialTheme.typography.titleMedium,
                )
            }
        }
    }
}

/** Stands where the red card would, when there is nothing to hurry about. */
@Composable
private fun CalmCard(title: String, body: String, modifier: Modifier = Modifier, action: Pair<String, () -> Unit>? = null) {
    Card(
        modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
    ) {
        Column(Modifier.padding(24.dp)) {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text(body, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            action?.let { (label, onClick) ->
                Spacer(Modifier.height(20.dp))
                Button(onClick, Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text(label, style = MaterialTheme.typography.titleMedium) }
            }
        }
    }
}

@Composable
private fun ToolRow(
    account: MonitoredAccount,
    limit: UsageWindow?,
    line: String,
    ask: String?,
    isWaiting: Boolean,
    now: Instant,
    reminderOn: Boolean,
    onOpen: () -> Unit,
    onUpdate: () -> Unit,
    onReminders: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val percent = limit?.takeIf { ask == null }?.let(::percentLeft)
    val isLarge = isLargeText()
    val amount: @Composable () -> Unit = {
        if (percent != null) {
            Column(horizontalAlignment = if (isLarge) Alignment.Start else Alignment.End) {
                AmountLeft(percent, 22.sp, MaterialTheme.typography.bodyMedium)
                Text(TimeFormat.agoPhrase(limit.observedAt, now), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
        }
    }
    Card(
        onClick = onOpen,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
    ) {
        Row(Modifier.padding(start = 14.dp, top = 12.dp, end = 4.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            ProviderBadge(account.provider)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(account.nickname, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            line,
                            // Large text wraps as "Resets Mon, / in 4 days", not "Resets Mon, in 4 / days".
                            style = MaterialTheme.typography.bodyMedium.copy(lineBreak = LineBreak.Heading),
                            color = colors.onSurfaceVariant,
                        )
                        if (isLarge) amount()
                    }
                    if (!isLarge) {
                        Spacer(Modifier.width(8.dp))
                        amount()
                    }
                }
                if (percent != null) {
                    Spacer(Modifier.height(8.dp))
                    AmountBar(percent, if (isWaiting || isOld(limit, now)) colors.outline else colors.tertiary, colors.surfaceVariant)
                }
            }
            if (ask != null) {
                TextButton(onClick = onUpdate) { Text(ask) }
            } else {
                ReminderBell(account.nickname, reminderOn, colors.onSurfaceVariant, onReminders)
            }
        }
    }
}
