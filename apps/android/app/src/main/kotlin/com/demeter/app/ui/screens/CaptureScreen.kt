@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.demeter.app.ui.screens

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.demeter.app.platform.NotificationHelper
import com.demeter.app.platform.TimeFormat
import com.demeter.app.platform.capture.FolderGrants
import com.demeter.app.ui.DemeterViewModel
import com.demeter.app.ui.theme.statusColors
import java.time.Duration
import java.time.Instant

/** Lets Demeter read new usage screenshots by itself, so step three of updating disappears. */
@Composable
fun CaptureScreen(viewModel: DemeterViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val version by viewModel.captureVersion
    val now by nowTicker()
    val settings = remember(version) { viewModel.capture }
    val tree = remember(version) { settings.screenshotTree }
    val readable = remember(version, tree) { tree != null && FolderGrants.isGranted(context, tree) }
    val sinceWeek = remember(now) { now.minus(Duration.ofDays(7)).epochSecond }
    val recent by remember(sinceWeek) { viewModel.recentAutomaticUpdates(sinceWeek) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    var explaining by remember { mutableStateOf(false) }

    fun say(text: String) {
        viewModel.message.value = DemeterViewModel.Message(text)
    }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        viewModel.logPermissionResult(it)
    }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            viewModel.enableScreenshotInbox(uri) { kept ->
                if (!kept) say("Android didn't keep access to that folder. Please choose it again.")
                // Each automatic update comes with an Undo notification: ask while the reason is clear.
                if (kept && Build.VERSION.SDK_INT >= 33 && !NotificationHelper.canPost(context)) {
                    notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        }
    }

    Page("Read new screenshots", onBack, snackbar = messageHost(viewModel)) {
        if (tree == null) {
            Text(
                "Take a screenshot of a usage page, and your numbers update. You don't need to open Demeter.",
                style = MaterialTheme.typography.bodyLarge,
            )
            Spacer(Modifier.height(16.dp))
            Button(onClick = { explaining = true }) { Text("Turn on") }
        } else {
            val folder = FolderGrants.displayPath(tree)
            val usual = folder.endsWith("Screenshots")
            StatusLine(
                ok = readable && usual,
                when {
                    !readable -> "Demeter can no longer read $folder"
                    usual -> "Reading new screenshots in $folder"
                    else -> "Reading new pictures in $folder. Phones usually save screenshots in a folder called Screenshots."
                },
                warning = readable,
            )
            if (settings.lastPassAtEpochSec > 0) {
                Text(
                    "Last look: ${TimeFormat.agoPhrase(Instant.ofEpochSecond(settings.lastPassAtEpochSec), now)}",
                    Modifier.padding(start = 28.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            FlowRow(FlushLeft.padding(top = 8.dp)) {
                if (readable) TextButton(onClick = { viewModel.runCaptureNow(::say) }) { Text("Look now") }
                TextButton(onClick = { pickFolder.launch(FolderGrants.screenshotsUri()) }) {
                    Text(if (readable) "Change folder" else "Choose it again")
                }
                TextButton(onClick = viewModel::disableScreenshotInbox) { Text("Turn off") }
            }
            SwitchRow(
                "Save without asking",
                "When Demeter is sure about a screenshot. You can undo each one.",
                settings.autoApply,
                onChange = viewModel::setAutoApply,
            )
            KeepRunning(context)
        }

        // Shown even when off: turning it off must not take away the way back.
        if (recent.isNotEmpty()) {
            SectionTitle("Read this week")
            Card(Modifier.fillMaxWidth()) {
                recent.forEach { update ->
                    Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                            Text(update.nickname, style = MaterialTheme.typography.bodyLarge)
                            Text(
                                update.describe(now),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(
                            onClick = { viewModel.undoAutomaticUpdate(update.importId) },
                            modifier = Modifier.semantics { contentDescription = "Undo this update to ${update.nickname}" },
                        ) { Text("Undo") }
                    }
                }
            }
        }
    }

    if (explaining) {
        AlertDialog(
            onDismissRequest = { explaining = false },
            title = { Text("Choose your screenshots folder") },
            text = {
                Text(
                    "Android opens it next. Check that it says Screenshots, tap \"Use this folder\", then \"Allow\".\n\n" +
                        "Demeter looks at each new screenshot on this phone, and only keeps the numbers of a usage page. " +
                        "It never copies or sends a picture.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    explaining = false
                    pickFolder.launch(FolderGrants.screenshotsUri())
                }) { Text("Continue") }
            },
            dismissButton = { TextButton(onClick = { explaining = false }) { Text("Not now") } },
        )
    }
}

/** A check (fine), an amber warning (a risk to act on), or a red error (broken right now). */
@Composable
internal fun StatusLine(ok: Boolean, text: String, warning: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            if (ok) Icons.Filled.CheckCircle else Icons.Filled.Warning,
            contentDescription = null,
            tint = when {
                ok -> statusColors().good
                warning -> statusColors().warning
                else -> statusColors().broken
            },
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge)
    }
}

/**
 * Android pauses apps that go unopened for months, which would silently stop the reading.
 * Says so, with the one switch that prevents it, only while that can happen.
 */
@Composable
internal fun KeepRunning(context: Context) {
    var mayPause by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        mayPause = Build.VERSION.SDK_INT >= 30 && !context.packageManager.isAutoRevokeWhitelisted
        onPauseOrDispose { }
    }
    if (!mayPause) return
    Column(Modifier.fillMaxWidth().padding(top = 16.dp)) {
        StatusLine(ok = false, warning = true, text = "Android may pause Demeter if you don't open it for months")
        Text(
            "To prevent it, turn off \"Pause app activity if unused\" on the next page.",
            Modifier.padding(start = 28.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FilledTonalButton(
            onClick = {
                val intent = Intent(Intent.ACTION_AUTO_REVOKE_PERMISSIONS, Uri.fromParts("package", context.packageName, null))
                runCatching { context.startActivity(intent) }
            },
            modifier = Modifier.padding(start = 28.dp, top = 8.dp),
        ) { Text("Keep it running") }
    }
}
