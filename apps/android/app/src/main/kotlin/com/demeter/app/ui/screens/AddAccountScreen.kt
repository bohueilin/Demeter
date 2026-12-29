package com.demeter.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.demeter.app.data.MAX_ACCOUNTS_PER_PROVIDER
import com.demeter.app.data.SampleData
import com.demeter.app.ui.DemeterViewModel
import com.demeter.domain.model.Provider

internal const val INDEPENDENT =
    "Demeter is an independent app. It is not affiliated with OpenAI, Anthropic, Google, Perplexity or Meta, " +
        "and it never signs in to your accounts."

/** Pick the tools you use, several at once. Only a second account of the same tool needs a name. */
@Composable
fun AddAccountScreen(viewModel: DemeterViewModel, onBack: () -> Unit, onAdded: (accountId: String?) -> Unit) {
    val accounts by viewModel.repo.accounts().collectAsStateWithLifecycle(initialValue = emptyList())
    // Examples don't count: real tools replace them.
    val own = accounts.filterNot { it.nickname.endsWith(SampleData.SUFFIX) }
    var chosen by rememberSaveable { mutableStateOf(setOf<Provider>()) }
    var naming by remember { mutableStateOf<Provider?>(null) }
    var adding by remember { mutableStateOf(false) } // a second tap would add every tool twice

    Page(
        "Choose your AI tools",
        onBack,
        mainButton = {
            MainButton("Continue", enabled = chosen.isNotEmpty() && !adding) {
                adding = true
                viewModel.addTools(chosen.toList()) { onAdded(it.singleOrNull()) }
            }
        },
    ) {
        Card(Modifier.fillMaxWidth()) {
            Provider.entries.forEach { tool ->
                val added = own.count { it.provider == tool }
                val row = Modifier.fillMaxWidth().heightIn(min = 68.dp)
                Row(
                    when {
                        added == 0 -> row.toggleable(tool in chosen, role = Role.Checkbox) { chosen = if (it) chosen + tool else chosen - tool }
                        added < MAX_ACCOUNTS_PER_PROVIDER -> row.clickable { naming = tool }
                        else -> row
                    },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ProviderBadge(tool, Modifier.padding(start = 16.dp, end = 14.dp))
                    Column(Modifier.weight(1f).padding(top = 10.dp, bottom = 10.dp, end = 16.dp)) {
                        Text(tool.displayLabel, style = MaterialTheme.typography.titleMedium)
                        if (added > 0) {
                            Text(
                                if (added < MAX_ACCOUNTS_PER_PROVIDER) "Added. Tap to add another account." else "Added",
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (added == 0) Checkbox(tool in chosen, onCheckedChange = null, Modifier.padding(end = 20.dp))
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(INDEPENDENT, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }

    naming?.let { tool ->
        NameDialog("Another ${tool.displayLabel} account", "Add", onDismiss = { naming = null }) { name ->
            naming = null
            adding = true
            // The tools already ticked are added with it.
            viewModel.addAccount(tool, name) { id ->
                viewModel.addTools(chosen.toList()) { added -> onAdded(id.takeIf { added.isEmpty() }) }
            }
        }
    }
}

/** Asks for the name an account goes by in Demeter: for a second account, or to rename one. */
@Composable
internal fun NameDialog(title: String, action: String, current: String = "", onDismiss: () -> Unit, onName: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                name, { name = it },
                label = { Text("Name") },
                placeholder = { Text("Claude work") },
                singleLine = true,
            )
        },
        confirmButton = { TextButton(onClick = { onName(name) }, enabled = name.isNotBlank()) { Text(action) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
