package com.demeter.app.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.demeter.app.platform.TimeFormat
import com.demeter.app.ui.DemeterViewModel
import java.time.Instant

/** What Demeter did and why, newest first: for one tool, or for everything. */
@Composable
fun HistoryScreen(viewModel: DemeterViewModel, accountId: String?, onBack: () -> Unit) {
    val events by remember(accountId) {
        viewModel.repo.reminderDao.run { if (accountId == null) events() else eventsForAccount(accountId) }
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val accounts by viewModel.repo.accounts().collectAsStateWithLifecycle(initialValue = emptyList())
    val now by nowTicker()
    Page("History", onBack) {
        if (events.isEmpty()) Text("Nothing yet.", style = MaterialTheme.typography.bodyLarge)
        Card(Modifier.fillMaxWidth()) {
            events.take(50).forEach {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Text(it.message, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        listOfNotNull(
                            accounts.firstOrNull { tool -> accountId == null && tool.id == it.accountId }?.nickname,
                            TimeFormat.agoPhrase(Instant.ofEpochSecond(it.atEpochSec), now),
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
