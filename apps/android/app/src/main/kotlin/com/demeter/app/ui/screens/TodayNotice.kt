package com.demeter.app.ui.screens

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.demeter.app.data.ImportCodec
import com.demeter.app.data.SampleData
import com.demeter.app.platform.NotificationHelper
import com.demeter.app.platform.capture.BridgeInbox
import com.demeter.app.platform.capture.FolderGrants
import com.demeter.app.ui.DemeterViewModel
import com.demeter.domain.model.MonitoredAccount
import com.demeter.domain.model.SourceType
import com.demeter.domain.model.UsageWindow
import com.demeter.domain.reminder.ReminderRule

internal class Notice(val text: String, val action: String, val onAction: () -> Unit, val onDismiss: (() -> Unit)? = null)

/**
 * The one thing Today may ask of the person, most important first. Never two at once: a page
 * full of requests hides the answer they came for.
 */
@Composable
internal fun todayNotice(
    viewModel: DemeterViewModel,
    accounts: List<MonitoredAccount>,
    limits: Map<String, List<UsageWindow>>,
    rules: List<ReminderRule>,
    onOpenReview: () -> Unit,
    onOpenCapture: () -> Unit,
    onOpenAutomatic: () -> Unit,
    onAddTool: () -> Unit,
): Notice? {
    val context = LocalContext.current
    val stored by viewModel.repo.pendingImports().collectAsStateWithLifecycle(initialValue = emptyList())
    val pairings by viewModel.repo.bridgePairings().collectAsStateWithLifecycle(initialValue = emptyList())
    val now by nowTicker()
    val pending = remember(stored, now) { ImportCodec.stillWaiting(stored, now) }
    val settings = viewModel.captureVersion.intValue.let { viewModel.capture }
    val canPost = rememberCanPost()
    // One offer a visit: whatever the answer, it isn't met with the next request.
    var answered by rememberSaveable { mutableStateOf(false) }
    val askToNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        viewModel.logPermissionResult(granted)
        answered = true
    }

    val (examples, own) = accounts.partition { it.nickname.endsWith(SampleData.SUFFIX) }
    val tree = settings.screenshotTree
    val quietMac = if (settings.bridgeUri != null) BridgeInbox.quietLine(pairings, now) else null
    return when {
        pending.isNotEmpty() -> Notice(
            if (pending.size == 1) "1 picture needs a look." else "${pending.size} pictures need a look.",
            "Look", onOpenReview,
        )
        tree != null && !FolderGrants.isGranted(context, tree) ->
            Notice("Demeter can no longer read your screenshots.", "Fix", onOpenCapture)
        examples.isNotEmpty() -> if (own.isEmpty()) {
            Notice("These are example numbers.", "Use my own", { viewModel.clearSamples(onAddTool) })
        } else {
            Notice("Some of these tools are examples.", "Remove them", { viewModel.clearSamples {} })
        }
        answered -> null
        quietMac != null -> Notice(quietMac, "Check", onOpenAutomatic, onDismiss = { answered = true })
        !canPost && !settings.reminderNudgeDismissed && rules.any { it.enabled && own.any { a -> a.id == it.accountId } } -> Notice(
            "Get a reminder before a limit resets?", "Turn on",
            {
                if (Build.VERSION.SDK_INT >= 33) {
                    askToNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    NotificationHelper.openSettings(context)
                }
            },
            onDismiss = {
                answered = true
                viewModel.dismissReminderNudge()
            },
        )
        !settings.anyInboxEnabled && !settings.captureNudgeDismissed &&
            own.any { a -> limits[a.id].orEmpty().any { it.source == SourceType.SCREENSHOT } } -> Notice(
            "Next time, just take the screenshot. Demeter can pick it up by itself.",
            "Set up", onOpenCapture,
            onDismiss = {
                answered = true
                viewModel.dismissCaptureNudge()
            },
        )
        else -> null
    }
}

@Composable
internal fun NoticeCard(notice: Notice, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Card(
        modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = colors.tertiaryContainer, contentColor = colors.onTertiaryContainer),
    ) {
        @Composable
        fun Buttons() {
            notice.onDismiss?.let { TextButton(onClick = it) { Text("Not now", color = colors.onTertiaryContainer) } }
            TextButton(onClick = notice.onAction) {
                Text(notice.action, color = colors.onTertiaryContainer, fontWeight = FontWeight.Bold)
            }
        }
        if (notice.onDismiss == null) {
            Row(Modifier.padding(start = 16.dp, top = 4.dp, end = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(notice.text, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                Buttons()
            }
        } else {
            Column(Modifier.fillMaxWidth().padding(start = 16.dp, top = 14.dp, end = 4.dp, bottom = 4.dp)) {
                Text(notice.text, Modifier.padding(end = 12.dp), style = MaterialTheme.typography.bodyLarge)
                Row(Modifier.align(Alignment.End)) { Buttons() }
            }
        }
    }
}
