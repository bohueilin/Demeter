@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import com.demeter.app.platform.NotificationHelper
import com.demeter.app.platform.TimeFormat
import com.demeter.app.ui.DemeterViewModel
import com.demeter.domain.model.MonitoredAccount
import com.demeter.domain.model.Provider
import kotlinx.coroutines.launch
import java.time.Instant

/**
 * Screenshots Demeter read but would not apply on its own. Each shows exactly what was read,
 * why it needs a person, and one tap to apply it to the right account — or to throw it away.
 */
@Composable
fun ReviewScreen(viewModel: DemeterViewModel, onBack: () -> Unit) {
    // Null until the first read: opened from "needs a quick look", the screen must not flash
    // "All caught up" before the waiting screenshots arrive.
    val pendingOrNull by viewModel.repo.pendingImports()
        .collectAsStateWithLifecycle<List<PendingImportEntity>?>(initialValue = null)
    val pending = pendingOrNull.orEmpty()
    val accounts by viewModel.repo.accounts().collectAsStateWithLifecycle(initialValue = emptyList())
    val now by nowTicker()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    // Discard deletes the reading for good, and sits one tap from Apply: confirm it.
    var confirmDiscard by remember { mutableStateOf<String?>(null) }

    confirmDiscard?.let { id ->
        AlertDialog(
            onDismissRequest = { confirmDiscard = null },
            title = { Text("Discard this screenshot?") },
            text = { Text("What Demeter read from it is deleted and can't be brought back. No account changes.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDiscard = null
                    viewModel.discardPending(id)
                }) { Text("Discard") }
            },
            dismissButton = { TextButton(onClick = { confirmDiscard = null }) { Text("Cancel") } },
        )
    }

    // Review is open: the "needs a quick look" notification has done its job.
    LaunchedEffect(Unit) { NotificationHelper.cancelNeedsReview(context) }

    // A card that disappears reads as "applied", so say so when nothing was.
    fun report(outcome: ReviewOutcome, provider: Provider? = null) {
        val message = when (outcome) {
            is ReviewOutcome.NothingNewer -> {
                val name = accounts.firstOrNull { it.id == outcome.accountId }?.nickname ?: "That account"
                "Nothing changed — $name already has these numbers or newer ones."
            }
            ReviewOutcome.AccountLimit ->
                provider?.let { "You already track $MAX_ACCOUNTS_PER_PROVIDER ${it.displayLabel} accounts." } ?: return
            else -> return
        }
        scope.launch { snackbar.showSnackbar(message) }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("Review screenshots") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        if (pendingOrNull == null) {
            Box(Modifier.fillMaxSize().padding(padding))
        } else if (pending.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(32.dp)) {
                    Text("All caught up.", style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Screenshots Demeter isn't sure about will wait here.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.padding(padding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(pending, key = { it.id }) { item ->
                    PendingCard(
                        item = item,
                        accounts = accounts,
                        now = now,
                        onApply = { accountId -> viewModel.applyPending(item.id, accountId) { report(it) } },
                        onApplyNew = { provider ->
                            viewModel.applyPendingAsNewAccount(item.id, provider) { report(it, provider) }
                        },
                        onDiscard = { confirmDiscard = item.id },
                        modifier = Modifier.animateItem(),
                    )
                }
            }
        }
    }
}

@Composable
private fun PendingCard(
    item: PendingImportEntity,
    accounts: List<MonitoredAccount>,
    now: Instant,
    onApply: (String) -> Unit,
    onApplyNew: (Provider) -> Unit,
    onDiscard: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val windows = remember(item.windowsJson) { ImportCodec.decode(item.windowsJson) }
    val guess = item.provider?.let { runCatching { Provider.valueOf(it) }.getOrNull() }
    // A recognised screen offers only that provider's accounts — applying a Claude screen to a
    // ChatGPT account is never right. "Show all" stays available in case the guess was wrong.
    var showAll by remember(item.id) { mutableStateOf(guess == null) }
    val choices = remember(accounts, guess, showAll) {
        if (showAll) accounts.sortedBy { if (it.provider == guess) 0 else 1 } else accounts.filter { it.provider == guess }
    }
    var chosen by remember(item.id, choices) {
        mutableStateOf(choices.singleOrNull { it.provider == guess }?.id)
    }
    val captured = Instant.ofEpochSecond(item.capturedAtEpochSec)

    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (guess != null) {
                    ProviderBadge(guess, diameter = 32.dp)
                    Spacer(Modifier.width(10.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        guess?.let { "${it.displayLabel} usage screen" } ?: "Usage screen",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        // The screen's own "Updated …" time when it showed one, else the capture.
                        "Usage as of ${TimeFormat.agoPhrase(captured, now)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(item.reason, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(10.dp))
            windows.forEach { w ->
                val remaining = when {
                    w.exhausted -> "used up"
                    w.remainingPercent != null -> "${w.remainingPercent}% left"
                    else -> "remaining not shown"
                }
                val reset = w.resetAt?.let { "resets ${TimeFormat.parsedResetLabel(it, w.resetTimeShown)}" }
                    ?: w.resetText ?: "no reset time read"
                Text(
                    "• ${w.label}: $remaining · $reset",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(12.dp))
            Text("Apply to", style = MaterialTheme.typography.labelMedium)
            Spacer(Modifier.height(6.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                choices.forEach { acct ->
                    FilterChip(
                        selected = chosen == acct.id,
                        onClick = { chosen = acct.id },
                        label = { Text(if (showAll) "${acct.nickname} · ${acct.provider.displayLabel}" else acct.nickname) },
                    )
                }
            }
            if (!showAll && guess != null) {
                TextButton(onClick = { showAll = true }) { Text("Not ${guess.displayLabel}? Show all accounts") }
            }
            Spacer(Modifier.height(10.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Button(onClick = { chosen?.let(onApply) }, enabled = chosen != null && windows.isNotEmpty()) {
                    Text("Apply")
                }
                // Nothing read means nothing to put in a new account; Discard is the only way on.
                if (guess != null && windows.isNotEmpty() && accounts.count { it.provider == guess } < MAX_ACCOUNTS_PER_PROVIDER) {
                    TextButton(onClick = { onApplyNew(guess) }) { Text("Add as new ${guess.displayLabel} account") }
                }
                TextButton(onClick = onDiscard) { Text("Discard") }
            }
        }
    }
}
