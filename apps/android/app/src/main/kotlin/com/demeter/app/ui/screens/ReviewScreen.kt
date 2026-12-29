@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.demeter.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.demeter.app.data.DemeterRepository.ReviewOutcome
import com.demeter.app.data.ImportCodec
import com.demeter.app.data.MAX_ACCOUNTS_PER_PROVIDER
import com.demeter.app.data.PendingImportEntity
import com.demeter.app.data.UsageScreenParser
import com.demeter.app.platform.NotificationHelper
import com.demeter.app.platform.TimeFormat
import com.demeter.app.platform.capture.ScreenshotInbox
import com.demeter.app.ui.DemeterViewModel
import com.demeter.domain.model.MonitoredAccount
import com.demeter.domain.model.Provider
import java.time.Instant

/**
 * Pictures Demeter read but wasn't sure about: what it read, why it asks, and Save or Don't save.
 * The page closes by itself once every picture has an answer.
 */
@Composable
fun ReviewScreen(viewModel: DemeterViewModel, onBack: () -> Unit) {
    // Null until the first read, so the page neither flashes "Nothing waiting" nor closes too early.
    val stored by viewModel.repo.pendingImports()
        .collectAsStateWithLifecycle<List<PendingImportEntity>?>(initialValue = null)
    val accounts by viewModel.repo.accounts().collectAsStateWithLifecycle(initialValue = emptyList())
    val now by nowTicker()
    val pending = remember(stored, now) { stored?.let { ImportCodec.stillWaiting(it, now) } }
    val context = LocalContext.current
    var answered by remember { mutableStateOf(false) }
    var discarding by remember { mutableStateOf<String?>(null) }

    // This page is what the "needs a look" notification was for.
    LaunchedEffect(Unit) { NotificationHelper.cancelNeedsReview(context) }
    LaunchedEffect(pending) { if (answered && pending?.isEmpty() == true) onBack() }

    fun report(outcome: ReviewOutcome, tool: Provider?) {
        when (outcome) {
            is ReviewOutcome.NothingNewer -> "Demeter already had these numbers."
            ReviewOutcome.AccountLimit -> "Demeter keeps up to $MAX_ACCOUNTS_PER_PROVIDER ${tool?.displayLabel} accounts."
            else -> null
        }?.let { viewModel.message.value = DemeterViewModel.Message(it) }
    }

    Page("Is this right?", onBack, snackbar = messageHost(viewModel)) {
        if (pending?.isEmpty() == true) {
            Text(
                "Nothing is waiting. Pictures Demeter isn't sure about show up here.",
                style = MaterialTheme.typography.bodyLarge,
            )
        }
        pending.orEmpty().forEach { item ->
            key(item.id) {
                PendingCard(
                    item, accounts, now,
                    // Answered from the tap on: the picture can leave the list before the save reports back.
                    onSave = { accountId ->
                        answered = true
                        viewModel.applyPending(item.id, accountId) { report(it, null) }
                    },
                    onSaveNew = { tool ->
                        answered = true
                        viewModel.applyPendingAsNewAccount(item.id, tool) { report(it, tool) }
                    },
                    onDiscard = { discarding = item.id },
                )
            }
        }
    }

    // Discarding deletes the reading for good, and sits one tap from Save.
    discarding?.let { id ->
        AlertDialog(
            onDismissRequest = { discarding = null },
            title = { Text("Don't save these numbers?") },
            text = { Text("What Demeter read is deleted. The picture itself stays in your gallery.") },
            confirmButton = {
                TextButton(onClick = {
                    discarding = null
                    answered = true
                    viewModel.discardPending(id)
                }) { Text("Don't save") }
            },
            dismissButton = { TextButton(onClick = { discarding = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun PendingCard(
    item: PendingImportEntity,
    accounts: List<MonitoredAccount>,
    now: Instant,
    onSave: (accountId: String) -> Unit,
    onSaveNew: (Provider) -> Unit,
    onDiscard: () -> Unit,
) {
    val limits = remember(item.windowsJson) { ImportCodec.decode(item.windowsJson) }
    val guess = Provider.entries.firstOrNull { it.name == item.provider }
    // Only the recognised tool's accounts at first: saving Claude's page to ChatGPT is never right.
    var showAll by remember { mutableStateOf(guess == null) }
    val choices = accounts.filter { showAll || it.provider == guess }
    val canAdd = guess != null && accounts.count { it.provider == guess } < MAX_ACCOUNTS_PER_PROVIDER
    // An account's id, or "" for a new one. Chosen for the person only when there is one answer.
    var chosen by remember(choices.size) {
        mutableStateOf(choices.singleOrNull { it.provider == guess }?.id ?: "".takeIf { choices.isEmpty() && canAdd })
    }

    Card(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
        Column(Modifier.fillMaxWidth().padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                guess?.let {
                    ProviderBadge(it)
                    Spacer(Modifier.width(12.dp))
                }
                Column {
                    Text(guess?.displayLabel ?: "Which tool is this?", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    Text(
                        (if (ScreenshotInbox.UNKNOWN_DATE in item.reason) "Date unknown, added " else "Screenshot ") +
                            TimeFormat.agoPhrase(Instant.ofEpochSecond(item.capturedAtEpochSec), now),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(item.reason, Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.bodyLarge)
            limits.forEach { limit ->
                Text(limit.label, style = MaterialTheme.typography.titleSmall)
                Text(limit.inWords(now), Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.bodyMedium)
            }
            // One obvious place to save it needs no question.
            if (limits.isNotEmpty() && (showAll || choices.isNotEmpty())) {
                Text("Save to", Modifier.padding(top = 4.dp), style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    choices.forEach {
                        Choice(
                            chosen == it.id,
                            it.nickname,
                            onClick = { chosen = it.id },
                            icon = { ProviderBadge(it.provider, diameter = 24.dp) },
                        )
                    }
                    if (canAdd) Choice(chosen == "", "New ${guess?.displayLabel} account", onClick = { chosen = "" })
                }
            }
            if (!showAll && accounts.any { it.provider != guess }) {
                TextButton(onClick = { showAll = true }, FlushLeft) { Text("Not ${guess?.displayLabel}?") }
            }
            Row(Modifier.align(Alignment.End).padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onDiscard) { Text("Don't save") }
                Button(
                    onClick = { chosen?.let { if (it.isEmpty()) guess?.let(onSaveNew) else onSave(it) } },
                    enabled = chosen != null && limits.isNotEmpty(),
                ) { Text(if (choices.isEmpty() && canAdd) "Add ${guess?.displayLabel}" else "Save") }
            }
        }
    }
}

/** "72% left, resets Sat, in 2 days" */
internal fun UsageScreenParser.ParsedWindow.inWords(now: Instant): String {
    val left = when {
        exhausted -> "used up"
        remainingPercent != null -> "$remainingPercent% left"
        else -> "amount not shown"
    }
    return left + ", " + (resetAt?.let { "resets ${TimeFormat.untilReset(it, resetTimeShown, now)}" } ?: "no reset time")
}
