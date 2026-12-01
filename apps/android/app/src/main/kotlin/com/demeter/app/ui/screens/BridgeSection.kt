package com.demeter.app.ui.screens

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.demeter.app.ui.DemeterViewModel

/** Pairing and status for the Mac bridge. */
@Composable
internal fun BridgeSection(viewModel: DemeterViewModel) {
    Text(
        "A small helper on your Mac can pass Demeter Codex's own usage report.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
