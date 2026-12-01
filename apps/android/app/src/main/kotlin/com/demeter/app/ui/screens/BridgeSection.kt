@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.demeter.app.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.demeter.app.bridge.PairingProposal
import com.demeter.app.platform.TimeFormat
import com.demeter.app.platform.capture.BridgeInbox
import com.demeter.app.platform.capture.FolderGrants
import com.demeter.app.ui.DemeterViewModel
import java.time.Instant

/**
 * Pairing and status for the Mac bridge. Trust is established by the person comparing two
 * fingerprints — the one the Mac printed and the one shown here — never automatically.
 */
@Composable
internal fun BridgeSection(viewModel: DemeterViewModel) {
    val context = LocalContext.current
    val version by viewModel.captureVersion
    val now by nowTicker()
    val tree = remember(version) { viewModel.capture.bridgeTree }
    val granted = remember(version, tree) { tree != null && FolderGrants.isGranted(context, tree) }
    val pairings by viewModel.repo.bridgePairings().collectAsStateWithLifecycle(initialValue = emptyList())
    val links by viewModel.repo.bridgeLinks().collectAsStateWithLifecycle(initialValue = emptyList())
    val accounts by viewModel.repo.accounts().collectAsStateWithLifecycle(initialValue = emptyList())
    val unlinked = remember(version) { BridgeInbox.decodeUnlinked(viewModel.capture.bridgeUnlinkedJson) }
    var proposal by remember { mutableStateOf<PairingProposal?>(null) }
    LaunchedEffect(version, tree, pairings) { proposal = viewModel.loadBridgeProposal() }

    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) viewModel.chooseBridgeFolder(uri)
    }

    Text(
        "A small helper on your Mac asks Codex for its own usage report and hands Demeter a signed " +
            "snapshot — exact reset times and what remains, with no typing. It never touches " +
            "passwords, tokens, or cookies.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(10.dp))

    if (tree == null || !granted) {
        Text(
            "1. On your Mac, run:  python3 apps/bridge/demeter_bridge.py setup\n" +
                "2. With your phone connected, choose the DemeterBridge folder below.\n" +
                "3. Check that the fingerprint matches the one your Mac printed.",
            style = MaterialTheme.typography.bodySmall,
        )
        Spacer(Modifier.height(10.dp))
        if (tree != null) StatusLine(ok = false, text = "Demeter can no longer read ${FolderGrants.displayPath(tree)}")
        FilledTonalButton(onClick = { pickFolder.launch(FolderGrants.initialUri("Documents/DemeterBridge")) }) {
            Text(if (tree == null) "Choose bridge folder" else "Choose folder again")
        }
        return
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
                    Button(onClick = { viewModel.confirmBridgePairing(p) }) { Text("It matches — pair") }
                    TextButton(onClick = { proposal = null }) { Text("Not now") }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }

    if (pairings.isEmpty() && proposal == null) {
        StatusLine(ok = false, text = "Waiting for your Mac — run setup, then come back here")
        Spacer(Modifier.height(6.dp))
        TextButton(onClick = { viewModel.runCaptureNow { } }) { Text("Check again") }
    }

    pairings.forEach { pairing ->
        val issued = pairing.lastIssuedAtEpochSec?.let(Instant::ofEpochSecond)
        StatusLine(
            ok = issued != null,
            text = if (issued != null) {
                "${pairing.name}: last snapshot ${TimeFormat.agoPhrase(issued, now)}"
            } else {
                "Paired with ${pairing.name} — no snapshot yet"
            },
        )
        Text(
            "Fingerprint ${com.demeter.app.bridge.BridgeProtocol.fingerprint(pairing.keyId)}",
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        pairing.lastStatus?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        links.filter { it.bridgeId == pairing.bridgeId }.forEach { link ->
            val account = accounts.firstOrNull { it.id == link.accountId }
            Text(
                "• ${link.label} → ${account?.nickname ?: "removed account"}",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Spacer(Modifier.height(6.dp))
        TextButton(onClick = { viewModel.unpairBridge(pairing.bridgeId) }) { Text("Unpair ${pairing.name}") }
    }

    unlinked.forEach { u ->
        val choices = accounts.filter { it.provider == u.provider }
        Spacer(Modifier.height(10.dp))
        Text(
            "Your Mac reports ${u.label}. Which ${u.provider.displayLabel} account is it?",
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.height(6.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            choices.forEach { acct ->
                FilterChip(selected = false, onClick = { viewModel.linkBridgeWindow(u, acct.id) }, label = { Text(acct.nickname) })
            }
            OutlinedButton(onClick = { viewModel.linkBridgeWindowToNewAccount(u) }) { Text("New ${u.provider.displayLabel} account") }
        }
    }
}
