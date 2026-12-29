package com.demeter.app.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.demeter.app.platform.ProviderLinks
import com.demeter.app.ui.DemeterViewModel
import com.demeter.domain.model.MonitoredAccount
import com.demeter.domain.model.Provider
import com.demeter.domain.model.WindowState

/** How many screenshots can be chosen at once: more than all five tools need. */
private const val MAX_PICTURES = 10

/**
 * The three steps that give Demeter its numbers, each doable from here. The same page teaches
 * them the first time and is the "Update" button ever after.
 *
 * @param accountId the tool to update, or null for any of them.
 */
@Composable
fun UpdateScreen(
    viewModel: DemeterViewModel,
    accountId: String?,
    onBack: () -> Unit,
    onSaved: () -> Unit,
    onReview: () -> Unit,
    onTypeIn: (accountId: String, windowId: String?) -> Unit,
    onOpenAutomatic: () -> Unit,
) {
    val context = LocalContext.current
    val accounts by viewModel.repo.accounts().collectAsStateWithLifecycle(initialValue = emptyList())
    // Null until the first read, so the title never flashes "Add" for a tool that has numbers.
    val states by viewModel.repo.windowStates().collectAsStateWithLifecycle<List<WindowState>?>(initialValue = null)
    val now by nowTicker()
    val tools = accounts.filter { accountId == null || it.id == accountId }
    val firstTime = states?.none { limit -> tools.any { it.id == limit.window.accountId } } == true
    // Saved, because the person leaves for the tool's own page between the steps.
    var opened by rememberSaveable { mutableStateOf(setOf<Provider>()) }
    val reading = viewModel.picturesReading.intValue > 0

    val pick = rememberLauncherForActivityResult(PickMultipleVisualMedia(MAX_PICTURES)) { pictures ->
        if (pictures.isNotEmpty()) {
            viewModel.readPictures(pictures, accountId) {
                if (it.needReview > 0) onReview() else if (it.saved.isNotEmpty()) onSaved()
            }
        }
    }

    Page(
        when {
            firstTime -> "Add my numbers"
            accountId == null -> "Update my numbers"
            else -> "Update ${tools.firstOrNull()?.nickname.orEmpty()}"
        },
        onBack,
        snackbar = messageHost(viewModel),
    ) {
        val oneIsEnough = "One is enough to start. ".takeIf { tools.size > 1 }.orEmpty()
        Step(1, "Open the usage page", if (firstTime) oneIsEnough + "You may need to sign in there." else null) {
            tools.distinctBy { it.provider }.forEach { tool ->
                Row(Modifier.padding(top = 8.dp).heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                    ProviderBadge(tool.provider, diameter = 36.dp)
                    Spacer(Modifier.width(12.dp))
                    val open: @Composable () -> Unit = {
                        FilledTonalButton(
                            onClick = {
                                opened = opened + tool.provider
                                ProviderLinks.openUsage(context, tool.provider)
                            },
                            modifier = Modifier.semantics { contentDescription = "Open ${tool.provider.displayLabel}'s usage page" },
                        ) { Text(if (tool.provider in opened) "Open again" else "Open") }
                    }
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(tool.provider.displayLabel, style = MaterialTheme.typography.bodyLarge)
                        usagePageHint(tool.provider)?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (isLargeText()) open()
                    }
                    if (!isLargeText()) open()
                }
            }
        }
        Step(2, "Take a screenshot there", "Press Power and Volume down together. It should show a percentage and a reset date.")
        Step(
            3, "Come back here and choose it",
            when {
                viewModel.capture.screenshotTree != null -> "Demeter reads new screenshots by itself, so it may be done already."
                tools.size > 1 -> "You can choose several at once."
                else -> null
            },
        ) {
            Button(
                onClick = { pick.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
                modifier = Modifier.padding(top = 12.dp).fillMaxWidth().heightIn(min = 52.dp),
                enabled = !reading,
            ) { Text(if (reading) "Reading…" else "Choose screenshots", style = MaterialTheme.typography.titleMedium) }

            fun typeIn(tool: MonitoredAccount) =
                onTypeIn(tool.id, leadWindow(states.orEmpty().map { it.at(now) }.filter { it.accountId == tool.id }, now)?.id)
            var choosing by remember { mutableStateOf(false) }
            Box {
                TextButton(
                    onClick = { if (tools.size == 1) typeIn(tools.single()) else choosing = true },
                    enabled = tools.isNotEmpty(),
                    modifier = FlushLeft.padding(top = 4.dp),
                ) { Text("Type it in instead") }
                DropdownMenu(choosing, onDismissRequest = { choosing = false }) {
                    tools.forEach { tool ->
                        DropdownMenuItem(
                            text = { Text(tool.nickname) },
                            onClick = {
                                choosing = false
                                typeIn(tool)
                            },
                            leadingIcon = { ProviderBadge(tool.provider, diameter = 24.dp) },
                        )
                    }
                }
            }
        }
        // Offered once the steps are familiar, and only for tools a Mac can ask.
        if (states != null && !firstTime && viewModel.capture.bridgeUri == null && tools.any { it.provider in MAC_TOOLS }) {
            Text("Have a Mac? It can send some of these numbers by itself.", Modifier.padding(top = 16.dp), style = MaterialTheme.typography.bodyMedium)
            TextButton(onOpenAutomatic, FlushLeft) { Text("Set up automatic updates") }
        }
    }
}

private val MAC_TOOLS = setOf(Provider.OPENAI, Provider.ANTHROPIC, Provider.GOOGLE)

/** Where to look, for the tools whose page isn't obvious once opened. */
private fun usagePageHint(provider: Provider): String? = when (provider) {
    Provider.OPENAI -> "The page may say Codex. The limit is the same for ChatGPT."
    Provider.MUSE -> "Then tap Settings"
    else -> null
}
