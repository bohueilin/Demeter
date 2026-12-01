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
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.demeter.app.data.ImportCodec
import com.demeter.app.data.PendingImportEntity
import com.demeter.app.platform.TimeFormat
import com.demeter.app.ui.DemeterViewModel
import com.demeter.domain.model.MonitoredAccount
import com.demeter.domain.model.Provider
import java.time.Instant

/**
 * Screenshots Demeter read but would not apply on its own. Each shows exactly what was read,
 * why it needs a person, and one tap to apply it to the right account — or to throw it away.
 */
@Composable
fun ReviewScreen(viewModel: DemeterViewModel, onBack: () -> Unit) {
    val pending by viewModel.repo.pendingImports().collectAsStateWithLifecycle(initialValue = emptyList())
    val accounts by viewModel.repo.accounts().collectAsStateWithLifecycle(initialValue = emptyList())
    val now by nowTicker()

    Scaffold(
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
        if (pending.isEmpty()) {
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
                        onApply = { accountId -> viewModel.applyPending(item.id, accountId) },
                        onApplyNew = { provider -> viewModel.applyPendingAsNewAccount(item.id, provider) },
                        onDiscard = { viewModel.discardPending(item.id) },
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
    // Offer the guessed provider's accounts first; any account can still be picked.
    val choices = remember(accounts, guess) { accounts.sortedBy { if (it.provider == guess) 0 else 1 } }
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
                        "Screenshot taken ${TimeFormat.agoPhrase(captured, now)}",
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
                        label = { Text("${acct.nickname} · ${acct.provider.displayLabel}") },
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { chosen?.let(onApply) }, enabled = chosen != null && windows.isNotEmpty()) {
                    Text("Apply")
                }
                if (guess != null && accounts.none { it.provider == guess }) {
                    TextButton(onClick = { onApplyNew(guess) }) { Text("Add as new ${guess.displayLabel} account") }
                }
                TextButton(onClick = onDiscard) { Text("Discard") }
            }
        }
    }
}
