package com.demeter.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.demeter.app.data.SampleData
import com.demeter.app.platform.ProviderLinks
import com.demeter.app.platform.TimeFormat
import com.demeter.app.ui.DemeterViewModel
import com.demeter.domain.model.UsageWindow
import java.time.Instant
import java.time.ZoneId

/** One tool: the limit Today shows, large, then its other limits. Tap any of them to correct it. */
@Composable
fun AccountDetailScreen(
    viewModel: DemeterViewModel,
    accountId: String,
    onBack: () -> Unit,
    onUpdate: () -> Unit,
    onTypeIn: (windowId: String?) -> Unit,
    onEditReminder: (windowId: String) -> Unit,
    onOpenHistory: () -> Unit,
    onRemoved: () -> Unit,
) {
    val context = LocalContext.current
    val account by viewModel.repo.accountFlow(accountId).collectAsStateWithLifecycle(initialValue = null)
    val states by viewModel.repo.windowStates().collectAsStateWithLifecycle(initialValue = emptyList())
    val rules by viewModel.repo.rules().collectAsStateWithLifecycle(initialValue = emptyList())
    val now by nowTicker()
    val name = account?.nickname.orEmpty()

    val recorded = remember(states, now) { states.map { it.at(now) }.filter { it.accountId == accountId } }
    val limits = upcoming(recorded, now) + awaitingReading(recorded, now)
    val main = leadWindow(limits, now)
    val others = (limits - setOfNotNull(main)).sortedBy { it.resetAt ?: Instant.MAX }

    var menuOpen by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    var remindersFor by remember { mutableStateOf<UsageWindow?>(null) }

    @Composable
    fun Bell(limit: UsageWindow) = ReminderBell(
        limit.label,
        on = rules.any { it.windowId == limit.id && it.enabled },
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        onClick = { remindersFor = limit },
    )

    Page(
        name,
        onBack,
        actions = {
            IconButton(onClick = { menuOpen = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "More") }
            DropdownMenu(menuOpen, onDismissRequest = { menuOpen = false }) {
                listOfNotNull(
                    // An example is known by its name, and gets its own once it holds real numbers.
                    ("Rename" to { renaming = true }).takeUnless { name.endsWith(SampleData.SUFFIX) },
                    "Add another limit" to { onTypeIn(null) },
                    "History" to onOpenHistory,
                    "Remove from Demeter" to { removing = true },
                ).forEach { (label, action) ->
                    DropdownMenuItem(text = { Text(label) }, onClick = {
                        menuOpen = false
                        action()
                    })
                }
            }
        },
        mainButton = { MainButton(if (main == null) "Add my numbers" else "Update my numbers", onClick = onUpdate) },
        snackbar = messageHost(viewModel),
    ) {
        account?.let { tool ->
            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp)) {
                if (main == null) {
                    Text(
                        "No numbers yet. Add them from a screenshot of its usage page.",
                        Modifier.padding(24.dp),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                } else {
                    Column(Modifier.clickable(onClickLabel = "Type it in") { onTypeIn(main.id) }.padding(20.dp)) {
                        MainLimit(main, now) {
                            ProviderBadge(tool.provider)
                            Spacer(Modifier.width(12.dp))
                            Text(main.label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                            Bell(main)
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            OutlinedButton(onClick = { ProviderLinks.openHome(context, tool.provider) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text("Open ${tool.provider.displayLabel}")
            }
            if (!isRanked(tool)) {
                Text(
                    "Demeter keeps ${tool.provider.displayLabel} last and never suggests it.",
                    Modifier.padding(top = 12.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (others.isNotEmpty()) {
            SectionTitle("Other limits")
            Card(Modifier.fillMaxWidth()) {
                others.forEach { limit ->
                    Row(
                        Modifier.clickable(onClickLabel = "Type it in") { onTypeIn(limit.id) }
                            .heightIn(min = 64.dp).padding(start = 16.dp, top = 8.dp, end = 4.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val needsNumber = limit.resetHasPassed(now, ZoneId.systemDefault())
                        Column(Modifier.weight(1f)) {
                            Text(limit.label, style = MaterialTheme.typography.bodyLarge)
                            Text(
                                if (needsNumber) NEEDS_NUMBER else resetLine(limit, now),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        percentLeft(limit)?.takeUnless { needsNumber }?.let {
                            Column(horizontalAlignment = Alignment.End) {
                                Text("$it% left", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                Text(
                                    TimeFormat.agoPhrase(limit.observedAt, now),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Bell(limit)
                    }
                }
            }
        }
    }

    remindersFor?.let { limit ->
        QuickReminderSheet(
            name = name,
            limit = limit,
            rule = rules.firstOrNull { it.windowId == limit.id },
            viewModel = viewModel,
            onAllOptions = {
                remindersFor = null
                onEditReminder(limit.id)
            },
            onDismiss = { remindersFor = null },
        )
    }
    if (renaming) {
        NameDialog("Rename", "Save", current = name, onDismiss = { renaming = false }) {
            renaming = false
            viewModel.renameAccount(accountId, it)
        }
    }
    if (removing) {
        AlertDialog(
            onDismissRequest = { removing = false },
            title = { Text("Remove $name?") },
            text = {
                Text(
                    "Its numbers, reminders and history are deleted from this phone. " +
                        "Your ${account?.provider?.displayLabel} account itself is not touched.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    removing = false
                    viewModel.deleteAccount(accountId, onRemoved)
                }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { removing = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ColumnScope.MainLimit(limit: UsageWindow, now: Instant, heading: @Composable RowScope.() -> Unit) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Row(verticalAlignment = Alignment.CenterVertically, content = heading)
    if (limit.resetHasPassed(now, ZoneId.systemDefault())) {
        Text(NEEDS_NUMBER, Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleMedium)
        return
    }
    percentLeft(limit)?.let {
        Spacer(Modifier.height(8.dp))
        AmountLeft(it, 44.sp, MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(8.dp))
        AmountBar(it, MaterialTheme.colorScheme.tertiary, MaterialTheme.colorScheme.surfaceVariant, height = 8.dp)
    }
    Text(resetLine(limit, now), Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleMedium)
    limit.resetAt?.let {
        val date = TimeFormat.parsedResetLabel(it, limit.resetTimeShown)
        Text(if (limit.projection == null) date else "Should reset again $date", style = MaterialTheme.typography.bodyMedium, color = quiet)
    }
    if (!isOld(limit, now)) paceLine(limit, now)?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = quiet) }
    if (limit.projection == null) {
        Text(
            "${limit.source.displayLabel} ${TimeFormat.agoPhrase(limit.observedAt, now)}. Tap to correct it.",
            Modifier.padding(top = 8.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = quiet,
        )
    }
}
