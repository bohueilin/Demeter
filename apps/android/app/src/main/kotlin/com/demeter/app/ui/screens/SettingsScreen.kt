package com.demeter.app.ui.screens

import android.app.StatusBarManager
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.demeter.app.BuildConfig
import com.demeter.app.R
import com.demeter.app.data.BridgePairingEntity
import com.demeter.app.data.SampleData
import com.demeter.app.platform.EmailComposer
import com.demeter.app.platform.NotificationHelper
import com.demeter.app.platform.capture.BridgeInbox
import com.demeter.app.platform.capture.FolderGrants
import com.demeter.app.platform.tile.CheckUsageTileService
import com.demeter.app.platform.widget.UsageWidgetProvider
import com.demeter.app.platform.ProviderLinks
import com.demeter.app.ui.DemeterViewModel

@Composable
fun SettingsScreen(
    viewModel: DemeterViewModel,
    onBack: () -> Unit,
    onOpenCapture: () -> Unit,
    onOpenMac: () -> Unit,
    onOpenHistory: () -> Unit,
    onDeleted: () -> Unit,
) {
    val context = LocalContext.current
    val settings = viewModel.captureVersion.intValue.let { viewModel.capture }
    val accounts by viewModel.repo.accounts().collectAsStateWithLifecycle(initialValue = emptyList())
    val pairings by viewModel.repo.bridgePairings().collectAsStateWithLifecycle<List<BridgePairingEntity>?>(initialValue = null)
    val now by nowTicker()
    val canPost = rememberCanPost()
    var emailing by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }

    Page("Settings", onBack, snackbar = messageHost(viewModel)) {
        // A folder Android no longer lets Demeter read updates nothing, so it is not "On".
        fun status(folder: Uri?, off: String) = when {
            folder == null -> off
            FolderGrants.isGranted(context, folder) -> "On"
            else -> "Needs attention"
        }
        SectionTitle("Automatic")
        Card(Modifier.fillMaxWidth()) {
            SettingRow(
                "Read new screenshots",
                status(settings.screenshotTree, "Off. Take one of a usage page, and your numbers update."),
                onClick = onOpenCapture,
            )
            val waiting = pairings?.isEmpty() == true || BridgeInbox.decodeUnlinked(settings.bridgeUnlinkedJson).isNotEmpty()
            SettingRow(
                "Automatic updates",
                when (val status = status(settings.bridgeUri, "Off. Your Mac can send your numbers here by itself.")) {
                    "On" -> if (waiting) "Needs attention" else BridgeInbox.quietLine(pairings.orEmpty(), now) ?: status
                    else -> status
                },
                onClick = onOpenMac,
            )
        }

        SectionTitle("Reminders")
        Card(Modifier.fillMaxWidth()) {
            if (!canPost) {
                SettingRow("Notifications are off", "Reminders can't appear. Tap to turn them on.", MaterialTheme.colorScheme.error) {
                    NotificationHelper.openSettings(context)
                }
            }
            SwitchRow(
                "Set reminders for me",
                "One day before a weekly or monthly limit resets, and when it has.",
                settings.autoReminders,
                CARD_INSET,
                viewModel::setAutoReminders,
            )
            if (canPost) SettingRow("Send a test reminder", onClick = viewModel::testNotification)
        }

        SectionTitle("Quick access")
        Card(Modifier.fillMaxWidth()) {
            SettingRow("Add to your home screen", "A widget with the tool to use next") {
                if (!requestWidget(context)) {
                    viewModel.message.value = DemeterViewModel.Message("Touch and hold your home screen, then choose Widgets.")
                }
            }
            if (Build.VERSION.SDK_INT >= 33) {
                SettingRow("Add to Quick Settings", "One tap to a usage page") { requestTile(context) }
            }
        }

        SectionTitle("Your data")
        Card(Modifier.fillMaxWidth()) {
            SwitchRow(
                "Hide Demeter in recent apps",
                "Also blocks screenshots of Demeter itself.",
                viewModel.privacySecure.value,
                CARD_INSET,
                viewModel::setPrivacySecure,
            )
            SettingRow("Email a summary", "Your mail app opens with it. You press Send.") { emailing = true }
            SettingRow("History", "What Demeter did, and when", onClick = onOpenHistory)
            SettingRow("Export", "All your numbers as text, to keep or send") {
                viewModel.exportData { json ->
                    val send = Intent(Intent.ACTION_SEND)
                        .setType("application/json")
                        .putExtra(Intent.EXTRA_SUBJECT, "Demeter data export")
                        .putExtra(Intent.EXTRA_TEXT, json)
                    context.startActivity(Intent.createChooser(send, "Export"))
                }
            }
            SettingRow("Delete all data", color = MaterialTheme.colorScheme.error) { deleting = true }
        }

        SectionTitle("About")
        Card(Modifier.fillMaxWidth()) {
            SwitchRow(
                "Show example tools",
                "Made-up numbers, to see how Demeter works.",
                accounts.any { it.nickname.endsWith(SampleData.SUFFIX) },
                CARD_INSET,
            ) { if (it) viewModel.seedSamples() else viewModel.clearSamples {} }
            SettingRow("Report a problem", "Your mail app opens. You see everything before you press Send.") {
                EmailComposer.reportProblem(context, pairings.orEmpty().firstNotNullOfOrNull { it.lastStatus })
            }
            SettingRow("Privacy policy") { ProviderLinks.open(context, ProviderLinks.PRIVACY_POLICY) }
        }
        Text(
            "Demeter ${BuildConfig.VERSION_NAME}. Named after the goddess of the harvest: gather it before it's gone.\n\n" +
                "Your numbers stay on this phone. Demeter has no internet access. $INDEPENDENT",
            Modifier.padding(top = 16.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    if (emailing) EmailDialog(viewModel, context) { emailing = false }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text("Delete all data?") },
            text = {
                Text(
                    "Your tools, numbers, reminders, history and email address are deleted from this phone, " +
                        "and Demeter stops reading new ones. This can't be undone.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    deleting = false
                    viewModel.deleteAllData(onDeleted)
                }) { Text("Delete everything", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } },
        )
    }
}

private val CARD_INSET = 16.dp

@Composable
private fun SettingRow(title: String, detail: String? = null, color: Color = Color.Unspecified, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 56.dp).padding(horizontal = CARD_INSET, vertical = 8.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge, color = color)
        detail?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/** The address is kept as it is typed; emptying it takes the Email button off reminders again. */
@Composable
private fun EmailDialog(viewModel: DemeterViewModel, context: Context, onClose: () -> Unit) {
    var address by remember { mutableStateOf(viewModel.reminderEmail) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Email a summary") },
        text = {
            Column {
                Text("Your mail app opens with your numbers filled in, and you press Send. Reminders get an Email button too.")
                OutlinedTextField(
                    address,
                    {
                        address = it
                        viewModel.reminderEmail = it
                    },
                    Modifier.fillMaxWidth().padding(top = 12.dp),
                    label = { Text("Send to") },
                    placeholder = { Text("you@example.com") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onClose()
                    viewModel.buildSummaryEmail { subject, body -> EmailComposer.compose(context, viewModel.reminderEmail, subject, body) }
                },
                enabled = EmailComposer.looksValid(address),
            ) { Text("Open mail app") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
}

/** False when this home screen can't be asked to add a widget. */
private fun requestWidget(context: Context): Boolean {
    val manager = context.getSystemService(AppWidgetManager::class.java) ?: return false
    return manager.isRequestPinAppWidgetSupported &&
        manager.requestPinAppWidget(ComponentName(context, UsageWidgetProvider::class.java), null, null)
}

private fun requestTile(context: Context) {
    if (Build.VERSION.SDK_INT < 33) return
    context.getSystemService(StatusBarManager::class.java)?.requestAddTileService(
        ComponentName(context, CheckUsageTileService::class.java),
        "Check usage",
        Icon.createWithResource(context, R.drawable.ic_notification),
        context.mainExecutor,
    ) { }
}
