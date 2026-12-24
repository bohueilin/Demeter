package com.demeter.app.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import com.demeter.app.bridge.BridgeProtocol
import com.demeter.app.bridge.PairingProposal
import com.demeter.app.data.BridgePairingEntity
import com.demeter.app.data.MAX_ACCOUNTS_PER_PROVIDER
import com.demeter.app.platform.ProviderLinks
import com.demeter.app.platform.TimeFormat
import com.demeter.app.platform.capture.BridgeInbox
import com.demeter.app.platform.capture.FolderGrants
import com.demeter.app.ui.DemeterViewModel
import com.demeter.domain.model.Provider
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant

/**
 * Pairing and status for the Mac helper. Trust is established by the person comparing two
 * fingerprints — the one the Mac printed and the one shown here — never automatically.
 */
@Composable
fun MacHelperScreen(viewModel: DemeterViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val version by viewModel.captureVersion
    val now by nowTicker()
    val tree = remember(version) { viewModel.capture.bridgeTree }
    val granted = remember(version, tree) { tree != null && FolderGrants.isGranted(context, tree) }
    val pairings by viewModel.repo.bridgePairings().collectAsStateWithLifecycle(initialValue = emptyList())
    val links by viewModel.repo.bridgeLinks().collectAsStateWithLifecycle(initialValue = emptyList())
    val accounts by viewModel.repo.accounts().collectAsStateWithLifecycle(initialValue = emptyList())
    val windows by viewModel.repo.latestWindows().collectAsStateWithLifecycle(initialValue = emptyList())
    // A question from a Mac that is no longer paired could not be answered, so it isn't asked.
    val unlinked = remember(version) { BridgeInbox.decodeUnlinked(viewModel.capture.bridgeUnlinkedJson) }
        .filter { q -> pairings.any { it.bridgeId == q.bridgeId } }
    val ignored = remember(version) { viewModel.capture.bridgeIgnoredKeys.sorted() }
    var proposal by remember { mutableStateOf<PairingProposal?>(null) }
    // "Check again" found nothing. Cleared once a pairing file shows up, so the line never
    // sits under (or, after "Not now", returns without) a fingerprint card that proves otherwise.
    var nothingYet by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(version, tree, pairings) {
        proposal = viewModel.loadBridgeProposal()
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

    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) viewModel.chooseBridgeFolder(uri)
    }

    confirmUnpair?.let { pairing ->
        AlertDialog(
            onDismissRequest = { confirmUnpair = null },
            title = { Text("Unpair ${pairing.name}?") },
            text = {
                Text(
                    "Its limits keep their last numbers but stop updating. To use it again, you compare " +
                        "fingerprints and say where each limit goes.",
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
                    "Demeter stops reading the folder and unpairs your Mac. Limits it updated keep their last " +
                        "numbers. To use it again, choose the folder, compare fingerprints, and say where each limit goes.",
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

    Page("Mac helper", onBack) {
        Text(
            "A small helper on your Mac asks Codex, Claude Code and Antigravity for their own usage numbers and passes " +
                "them to this phone every 15 minutes while it's connected. It never touches passwords, tokens or cookies.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))

        if (tree == null || !granted) {
            Step(1, "Set it up on your Mac", "A few commands in the Terminal, with this phone connected.") {
                TextButton(onClick = { ProviderLinks.open(context, ProviderLinks.MAC_HELPER) }, FlushLeft) { Text("Open the instructions") }
            }
            Step(2, "Choose the DemeterBridge folder", "Your Mac puts it in Documents on this phone.") {
                if (tree != null) StatusLine(ok = false, text = "Demeter can no longer read ${FolderGrants.displayPath(tree)}")
                Row(
                    Modifier.padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilledTonalButton(onClick = { pickFolder.launch(FolderGrants.initialUri("Documents/DemeterBridge")) }) {
                        Text(if (tree == null) "Choose the folder" else "Choose folder again")
                    }
                    if (tree != null) TurnOffMacButton { confirmTurnOff = true }
                }
            }
            Step(3, "Compare the fingerprint", "Pair only if it matches the one your Mac printed.")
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
                        "Only pair if this fingerprint matches the one your Mac printed:",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        p.fingerprint,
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
            StatusLine(ok = false, text = "Waiting for your Mac. Run setup, then come back here.")
            Spacer(Modifier.height(6.dp))
            TextButton(onClick = {
                viewModel.runCaptureNow {
                    // Look for the pairing file before saying nothing came, so the line can't flash
                    // (and be read aloud) just before the fingerprint card replaces it.
                    scope.launch {
                        proposal = viewModel.loadBridgeProposal()
                        nothingYet = proposal == null
                    }
                }
            }) { Text("Check again") }
            if (nothingYet) {
                Text(
                    "Nothing from your Mac yet. Is this phone connected to it with USB debugging allowed?",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }

        pairings.forEach { pairing ->
            val issued = pairing.lastIssuedAtEpochSec?.let(Instant::ofEpochSecond)
            // The Mac sends every 15 minutes, so an hour without a snapshot means something stopped.
            val fresh = issued != null && Duration.between(issued, now) <= Duration.ofHours(1)
            StatusLine(
                ok = fresh,
                warning = !fresh,
                text = when {
                    issued == null -> "Paired with ${pairing.name}. No numbers yet."
                    fresh -> "${pairing.name}: last numbers ${TimeFormat.agoPhrase(issued, now)}"
                    else -> "${pairing.name}: last numbers ${TimeFormat.agoPhrase(issued, now)}. Is your Mac awake and this phone connected?"
                },
            )
            Text(
                "Fingerprint ${BridgeProtocol.fingerprint(pairing.keyId)}",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            pairing.lastStatus?.let { status ->
                if (status.startsWith(BridgeInbox.IGNORED)) {
                    val at = pairing.lastCheckedAtEpochSec?.let { " (${TimeFormat.agoPhrase(Instant.ofEpochSecond(it), now)})" }.orEmpty()
                    StatusLine(ok = false, warning = true, text = status + at)
                } else {
                    // Collector health from the last snapshot, as old as the line above says.
                    Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            links.filter { it.bridgeId == pairing.bridgeId }.forEach { link ->
                val account = accounts.firstOrNull { it.id == link.accountId }
                val label = windows.firstOrNull { it.id == link.windowId }?.label ?: link.label
                val question = BridgeInbox.questionFor(link)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "• $label → ${account?.nickname ?: "removed tool"}",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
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
            TextButton(onClick = { confirmUnpair = pairing }) { Text("Unpair ${pairing.name}") }
        }

        if (pairings.isNotEmpty()) {
            // Windows the user said not to track, listed with the linked ones so they can come back.
            ignored.forEach { key ->
                val label = BridgeInbox.questionFor(key, "")?.label ?: key
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "• $label → not tracked",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = { viewModel.trackBridgeWindowAgain(key) },
                        modifier = Modifier.semantics { contentDescription = "Track $label again" },
                    ) { Text("Track it again") }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { viewModel.runCaptureNow { checkResult = it } }) { Text("Check now") }
                TurnOffMacButton { confirmTurnOff = true }
            }
            checkResult?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        } else {
            TurnOffMacButton { confirmTurnOff = true }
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
