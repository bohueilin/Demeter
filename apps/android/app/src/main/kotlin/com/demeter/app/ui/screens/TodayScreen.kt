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
import com.demeter.domain.model.MonitoredAccount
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

    val notice = todayNotice(viewModel, accounts, limits, rules, onOpenReview, onOpenCapture, onAddTool)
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
        Box(Modifier.fillMaxSize().padding(padding), Alignment.TopCenter) {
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
    val tools = order.filter(::isRanked).ifEmpty { order }
    // The tools with a number since their last reset. The others may well be free to use.
    val known = tools.mapNotNull { tool ->
        currentLead(limits[tool.id].orEmpty(), now, zone)?.takeIf { it.projection == null }?.let { tool to it }
    }
    if (known.isEmpty()) return "Add your numbers" to "Then Demeter can tell you which tool to use next."

    fun soonest(limits: List<Pair<MonitoredAccount, UsageWindow>>): Pair<String, String>? =
        limits.filter { it.second.resetAt != null }.minByOrNull { it.second.resetAt!! }?.let { (tool, limit) ->
            tool.nickname to TimeFormat.untilReset(limit.resetAt!!, limit.resetTimeShown, now, zone)
        }
    // What keeps each of them from being used now: its used-up main limit, or its 5-hour one.
    val waiting = known.mapNotNull { (tool, lead) ->
        (lead.takeIf(::isUsedUp) ?: blockedBy(limits[tool.id].orEmpty(), now, zone))?.let { tool to it }
    }
    if (waiting.size < known.size) {
        val (tool, reset) = soonest(known) ?: return "Nothing to rush" to "No reset is coming up."
        return "Nothing to rush" to "Next reset: $tool, $reset."
    }
    tools.firstOrNull { tool -> known.none { it.first == tool } }?.let {
        return "Try ${it.nickname}" to "Every tool with a number is used up. Add ${it.nickname}'s number to see what's left."
    }
    val (tool, reset) = soonest(waiting) ?: return "Everything is used up" to "Demeter doesn't know yet when it comes back."
    return "Everything is used up" to "$tool is back first: $reset."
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
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val percent = percentLeft(limit) ?: 0 // a suggestion always has a number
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
                    "Use ${account.nickname} next",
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
            val pace = if (isOld(limit, now)) "You may have less by now." else paceLine(limit, now)
            pace?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = { ProviderLinks.openHome(context, account.provider) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = DemeterColors.UseNext),
            ) { Text("Open ${account.provider.displayLabel}", style = MaterialTheme.typography.titleMedium) }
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
            Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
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
    now: Instant,
    reminderOn: Boolean,
    onOpen: () -> Unit,
    onUpdate: () -> Unit,
    onReminders: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val percent = limit?.takeIf { ask == null }?.let(::percentLeft)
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
                    }
                    if (percent != null) {
                        Spacer(Modifier.width(8.dp))
                        Column(horizontalAlignment = Alignment.End) {
                            AmountLeft(percent, 22.sp, MaterialTheme.typography.bodyMedium)
                            Text(
                                TimeFormat.agoPhrase(limit.observedAt, now),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                }
                if (percent != null) {
                    Spacer(Modifier.height(8.dp))
                    AmountBar(percent, if (isOld(limit, now)) colors.outline else colors.tertiary, colors.surfaceVariant)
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
