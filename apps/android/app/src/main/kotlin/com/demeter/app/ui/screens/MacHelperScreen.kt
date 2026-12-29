@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.demeter.app.ui.screens

import android.content.Intent
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.demeter.app.bridge.PairingProposal
import com.demeter.app.data.BridgePairingEntity
import com.demeter.app.data.MAX_ACCOUNTS_PER_PROVIDER
import com.demeter.app.platform.ProviderLinks
import com.demeter.app.platform.TimeFormat
import com.demeter.app.platform.capture.BridgeInbox
import com.demeter.app.platform.capture.FolderGrants
import com.demeter.app.ui.DemeterViewModel
import com.demeter.domain.model.Provider
import com.demeter.domain.model.SourceType
import kotlinx.coroutines.launch
import java.time.Instant

/**
 * Automatic updates from the person's Mac: pairing and status. Trust is established by the person
 * comparing two codes — the one the Mac printed and the one shown here — never automatically.
 */
@Composable
fun MacHelperScreen(viewModel: DemeterViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val version by viewModel.captureVersion
    val now by nowTicker()
    val source = remember(version) { viewModel.capture.bridgeUri }
    val granted = remember(version, source) { source != null && FolderGrants.isGranted(context, source) }
    val pairings by viewModel.repo.bridgePairings().collectAsStateWithLifecycle(initialValue = emptyList())
    val links by viewModel.repo.bridgeLinks().collectAsStateWithLifecycle(initialValue = emptyList())
    val accounts by viewModel.repo.accounts().collectAsStateWithLifecycle(initialValue = emptyList())
    val windows by viewModel.repo.latestWindows().collectAsStateWithLifecycle(initialValue = emptyList())
    // A question from a Mac that is no longer paired could not be answered, so it isn't asked.
    val unlinked = remember(version) { BridgeInbox.decodeUnlinked(viewModel.capture.bridgeUnlinkedJson) }
        .filter { q -> pairings.any { it.bridgeId == q.bridgeId } }
    val ignored = remember(version) { viewModel.capture.bridgeIgnoredKeys.sorted() }
    var proposal by remember { mutableStateOf<PairingProposal?>(null) }
    // A cloud file can take seconds to arrive: nothing is said to be missing before it has been looked for.
    var looked by remember(source) { mutableStateOf(false) }
    // "Check again" found nothing. Cleared once a pairing shows up, so the line never
    // sits under (or, after "Not now", returns without) a code card that proves otherwise.
    var nothingYet by remember { mutableStateOf(false) }
    val usesCable = source != null && DocumentsContract.isTreeUri(source)
    val scope = rememberCoroutineScope()
    LaunchedEffect(version, source, pairings) {
        proposal = viewModel.loadBridgeProposal()
        looked = true
        if (proposal != null) nothingYet = false
    }
    var checkResult by remember { mutableStateOf<String?>(null) }
    var changing by remember { mutableStateOf<String?>(null) } // windowKey whose link is being changed
    var confirmUnpair by remember { mutableStateOf<BridgePairingEntity?>(null) }
    var confirmTurnOff by remember { mutableStateOf(false) }

    fun choicesFor(q: BridgeInbox.Unlinked) = BridgeInbox.linkTargets(
        q, accounts, windows, links,
        canAddAccount = accounts.count { it.provider == q.provider } < MAX_ACCOUNTS_PER_PROVIDER,
    )

    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.chooseBridge(uri)
    }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) viewModel.chooseBridge(uri)
    }
    // Any type: cloud apps disagree on what a .json file is, and would grey it out.
    val chooseFile = { pickFile.launch(arrayOf("*/*")) }
    val chooseFolder = { pickFolder.launch(FolderGrants.initialUri("Documents/DemeterBridge")) }

    confirmUnpair?.let { pairing ->
        AlertDialog(
            onDismissRequest = { confirmUnpair = null },
            title = { Text("Unpair ${pairing.name}?") },
            text = {
                Text(
                    "Its limits keep their last numbers but stop updating. To use it again, you compare " +
                        "the code and say where each limit goes.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmUnpair = null
                    viewModel.unpairBridge(pairing.bridgeId)
                }) { Text("Unpair") }
            },
            dismissButton = { TextButton(onClick = { confirmUnpair = null }) { Text("Cancel") } },
        )
    }
    if (confirmTurnOff) {
        AlertDialog(
            onDismissRequest = { confirmTurnOff = false },
            // Not "Turn off your Mac?": that reads as powering the Mac down.
            title = { Text("Stop updates from your Mac?") },
            text = {
                Text(
                    "Demeter stops reading your Mac's numbers and unpairs it. Limits it updated keep their last " +
                        "numbers. To use it again, choose the file, compare the code, and say where each limit goes.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmTurnOff = false
                    viewModel.disableBridge()
                }) { Text("Turn off") }
            },
            dismissButton = { TextButton(onClick = { confirmTurnOff = false }) { Text("Cancel") } },
        )
    }

    Page("Automatic updates", onBack, snackbar = messageHost(viewModel)) {
        if (source == null || !granted) {
            Text(
                "Your Mac can send your numbers here a few times a day, while it's awake.\n\n" +
                    "It covers ChatGPT and Codex, Claude, and Gemini's Antigravity limit. Muse and Perplexity still need a screenshot.",
                style = MaterialTheme.typography.bodyLarge,
            )
            Spacer(Modifier.height(10.dp))
            Step(1, "Set up your Mac", "You do this once. Your Mac then saves your numbers in your own cloud folder, such as Google Drive.") {
                TextButton(onClick = {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, ProviderLinks.MAC_HELPER)
                    context.startActivity(Intent.createChooser(send, "Send the guide to your Mac"))
                }, FlushLeft) { Text("Send the guide to your Mac") }
            }
            Step(2, "Choose the file", "Open your cloud there, with the same account as on your Mac. Then search for demeter-bridge.json.") {
                if (source != null) StatusLine(ok = false, text = "Demeter can no longer read ${FolderGrants.displayPath(source)}")
                FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = chooseFile) { Text(if (source == null) "Choose the file" else "Choose the file again") }
                    TextButton(onClick = chooseFolder) { Text("I use a cable") }
                    if (source != null) TurnOffMacButton { confirmTurnOff = true }
                }
            }
            Step(3, "Compare the code", "Pair only if your Mac shows the same one.")
            Text(
                "The file holds percentages, reset times, your plan's name and your Mac's name. It isn't encrypted. " +
                    "It never holds a password.",
                Modifier.padding(top = 8.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@Page
        }

        proposal?.let { p ->
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        "Pair with “${p.name}”?",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Pair only if your Mac shows this same code:",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        // Two even lines are easier to compare; TalkBack reads one character at a time.
                        p.fingerprint.take(19) + "\n" + p.fingerprint.drop(20),
                        Modifier.semantics { contentDescription = p.fingerprint.toList().joinToString(" ") },
                        style = MaterialTheme.typography.titleMedium,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { viewModel.confirmBridgePairing(p) }) { Text("It matches, pair") }
                        TextButton(onClick = { proposal = null }) { Text("Not now") }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        if (pairings.isEmpty() && proposal == null) {
            if (!looked) {
                Text("Looking for your Mac's numbers…", style = MaterialTheme.typography.bodyLarge)
                return@Page
            }
            StatusLine(ok = false, warning = true, text = if (usesCable) {
                "Nothing from your Mac here yet. Finish the setup on your Mac, then check again."
            } else {
                "No numbers from your Mac yet. Check that this phone is online and the setup on your Mac is finished, then check again."
            })
            Spacer(Modifier.height(6.dp))
            TextButton(onClick = {
                viewModel.runCaptureNow {
                    // Look for the pairing file before saying nothing came, so the line can't flash
                    // (and be read aloud) just before the code card replaces it.
                    scope.launch {
                        proposal = viewModel.loadBridgeProposal()
                        nothingYet = proposal == null
                    }
                }
            }) { Text("Check again") }
            if (nothingYet) {
                Text(
                    if (usesCable) "Still nothing. Is this phone connected to your Mac?" else "Still nothing. Check that you chose demeter-bridge.json.",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }

        pairings.forEach { pairing ->
            val issued = pairing.lastIssuedAtEpochSec?.let(Instant::ofEpochSecond)
            val quiet = BridgeInbox.quietLine(listOf(pairing), now)
            StatusLine(
                ok = quiet == null && issued != null,
                warning = true,
                text = quiet ?: if (issued == null) {
                    "Paired with ${pairing.name}. No numbers yet."
                } else {
                    "On. ${pairing.name} sent its file ${TimeFormat.agoPhrase(issued, now)}"
                },
            )
            if (quiet != null) {
                Text(
                    if (usesCable) {
                        "Check that your Mac is awake and connected to this phone."
                    } else {
                        "Check that your Mac is awake and online, and that its cloud app is running. If it asks to use your cloud files, choose Allow."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            pairing.lastStatus?.let { status ->
                if (status.startsWith(BridgeInbox.IGNORED)) {
                    val at = pairing.lastCheckedAtEpochSec?.let { " (${TimeFormat.agoPhrase(Instant.ofEpochSecond(it), now)})" }.orEmpty()
                    StatusLine(ok = false, warning = true, text = status + at)
                } else if (!status.split(" · ").all { it.endsWith(" OK") }) {
                    // What a tool on the Mac couldn't do last time. Those that could show below, with their numbers.
                    Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            links.filter { it.bridgeId == pairing.bridgeId }.forEach { link ->
                val account = accounts.firstOrNull { it.id == link.accountId }
                val window = windows.firstOrNull { it.id == link.windowId }
                val label = window?.label ?: link.label
                // When the Mac read it, which can be hours before the file came.
                val read = window?.takeIf { it.source == SourceType.BRIDGE }?.let { "Read ${TimeFormat.agoPhrase(it.observedAt, now)}" } ?: "No newer number from your Mac"
                val question = BridgeInbox.questionFor(link)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${account?.nickname ?: "Removed tool"} · $label", style = MaterialTheme.typography.bodyLarge)
                        Text(read, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (question != null) {
                        // Several windows can each show "Change": say which one, as Undo does.
                        TextButton(
                            onClick = { changing = link.windowKey },
                            modifier = Modifier.semantics { contentDescription = "Change where $label goes" },
                        ) { Text("Change") }
                    }
                }
                if (question != null && changing == link.windowKey) {
                    LinkPicker(
                        prompt = "Where should your Mac's ${question.label} go?",
                        provider = question.provider,
                        choices = choicesFor(question),
                        current = BridgeInbox.LinkTarget(link.accountId, link.windowId, ""),
                        stateKey = link,
                        onLink = {
                            viewModel.linkBridgeWindow(question, it, seen = link)
                            changing = null
                        },
                        onCancel = { changing = null },
                    )
                }
            }
            // With one Mac, "Turn off" does the same.
            if (pairings.size > 1) TextButton(onClick = { confirmUnpair = pairing }) { Text("Unpair ${pairing.name}") }
        }

        unlinked.forEach { q ->
            Spacer(Modifier.height(10.dp))
            LinkPicker(
                prompt = "Your Mac reports ${q.label}. Where should it go?",
                provider = q.provider,
                choices = choicesFor(q),
                current = null,
                // Answered once per reading of the questions: the answer's save bumps [version],
                // which drops this question — or, if the answer no longer applied, asks it afresh.
                stateKey = q.windowKey to version,
                onLink = { viewModel.linkBridgeWindow(q, it, seen = null) },
                onIgnore = { viewModel.ignoreBridgeWindow(q) },
                ignoreDescription = "Don't track ${q.label}",
            )
        }

        if (pairings.isNotEmpty()) {
            // Windows the user said not to track, listed with the linked ones so they can come back.
            ignored.forEach { key ->
                val label = BridgeInbox.questionFor(key, "")?.label ?: key
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "$label · not tracked",
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = { viewModel.trackBridgeWindowAgain(key) },
                        modifier = Modifier.semantics { contentDescription = "Track $label again" },
                    ) { Text("Track it again") }
                }
            }
            TextButton(onClick = { viewModel.runCaptureNow { checkResult = it } }) { Text("Check now") }
            checkResult?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = chooseFile) { Text(if (usesCable) "Use a cloud file instead" else "Choose another file") }
            if (usesCable) TextButton(onClick = chooseFolder) { Text("Choose another folder") }
            TurnOffMacButton { confirmTurnOff = true }
        }

        KeepRunning(context)
    }
}

/** A bare "Turn off" can read as switching the Mac itself off. */
@Composable
private fun TurnOffMacButton(onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.semantics { contentDescription = "Turn off updates from your Mac" },
    ) { Text("Turn off") }
}

/**
 * Asks where one bridge window goes. Choosing only selects; nothing changes until the button,
 * which names exactly what will happen, is pressed.
 */
@Composable
private fun LinkPicker(
    prompt: String,
    provider: Provider,
    choices: List<BridgeInbox.LinkTarget>,
    current: BridgeInbox.LinkTarget?,
    stateKey: Any,
    onLink: (BridgeInbox.LinkTarget) -> Unit,
    onCancel: (() -> Unit)? = null,
    onIgnore: (() -> Unit)? = null,
    ignoreDescription: String = "Don't track this",
) {
    // Kept per question ([stateKey]), not per list of [choices]: the account an answer adds
    // changes the choices before the question goes, and must not re-arm the button for a second.
    var picked by remember(stateKey) { mutableStateOf(current) }
    // One answer per press: a double tap on "a new … account" must not make two accounts.
    var sent by remember(stateKey) { mutableStateOf(false) }
    // The pick as offered now: its wording may have changed, or another window taken it.
    val selected = picked?.let { p -> choices.firstOrNull { it.accountId == p.accountId && it.windowId == p.windowId } }
    Text(prompt, style = MaterialTheme.typography.bodyMedium)
    Column(Modifier.selectableGroup()) {
        choices.forEach { choice ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .selectable(selected = selected == choice, role = Role.RadioButton, onClick = { picked = choice }),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = selected == choice, onClick = null)
                Spacer(Modifier.width(8.dp))
                Text(choice.description.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
    if (choices.none { it.accountId == null }) {
        Text(
            "Demeter tracks up to $MAX_ACCOUNTS_PER_PROVIDER ${provider.displayLabel} accounts, so a new one can't be added.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Button(
            onClick = {
                // Checked here too: a second tap can land before the disabled state is drawn.
                val choice = selected
                if (!sent && choice != null) {
                    sent = true
                    onLink(choice)
                }
            },
            enabled = selected != null && !sent,
        ) {
            Text(selected?.let { "Link to ${it.description}" } ?: "Link")
        }
        onCancel?.let { TextButton(onClick = it) { Text("Cancel") } }
    }
    onIgnore?.let { ignore ->
        // Shares [sent] with "Link": one answer per question, whichever is pressed first.
        TextButton(
            onClick = {
                if (!sent) {
                    sent = true
                    ignore()
                }
            },
            enabled = !sent,
            modifier = Modifier.semantics { contentDescription = ignoreDescription },
        ) { Text("Don't track this") }
    }
}
