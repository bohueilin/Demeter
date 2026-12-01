@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.demeter.app.ui.screens

import android.Manifest
import android.app.StatusBarManager
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon as PlatformIcon
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.demeter.app.R
import com.demeter.app.platform.NotificationHelper
import com.demeter.app.platform.TimeFormat
import com.demeter.app.platform.capture.FolderGrants
import com.demeter.app.platform.capture.ImportUndo
import com.demeter.app.platform.capture.ScreenshotInbox
import com.demeter.app.platform.tile.CheckUsageTileService
import com.demeter.app.platform.widget.UsageWidgetProvider
import com.demeter.app.ui.DemeterViewModel
import com.demeter.app.ui.theme.statusColors
import java.time.Duration
import java.time.Instant

/**
 * One place for everything that keeps Demeter current without typing: the Screenshot Inbox,
 * the Mac bridge, and the Android settings that let background checks keep running.
 */
@Composable
fun CaptureScreen(viewModel: DemeterViewModel, onBack: () -> Unit, onOpenReview: () -> Unit) {
    val context = LocalContext.current
    val version by viewModel.captureVersion
    val now by nowTicker()
    val settings = remember(version) { viewModel.capture }
    val tree = remember(version) { settings.screenshotTree }
    val granted = remember(version, tree) { tree != null && FolderGrants.isGranted(context, tree) }
    val sinceWeek = remember(now) { now.minus(Duration.ofDays(7)).epochSecond }
    val importedThisWeek by viewModel.repo.inboxImportedSince(ScreenshotInbox.SOURCE, sinceWeek)
        .collectAsStateWithLifecycle(initialValue = 0)
    val pending by viewModel.repo.pendingImports().collectAsStateWithLifecycle(initialValue = emptyList())
    val recent by remember(sinceWeek) { viewModel.recentAutomaticUpdates(sinceWeek) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    var showDisclosure by remember { mutableStateOf(false) }
    var passResult by remember { mutableStateOf<String?>(null) }
    var pickError by remember { mutableStateOf<String?>(null) }
    var widgetUnsupported by remember { mutableStateOf(false) }

    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        viewModel.logPermissionResult(granted)
    }
    val pickScreenshots = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            viewModel.enableScreenshotInbox(uri) { ok ->
                pickError = if (ok) null else "Android didn't keep access to that folder. Please choose it again."
                // Each automatic update announces itself with an Undo notification. Ask now,
                // while the reason is obvious, rather than letting updates arrive silently.
                if (ok && Build.VERSION.SDK_INT >= 33 && !NotificationHelper.canPost(context)) {
                    notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Automatic capture") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
        ) {
            Text(
                "Demeter can keep itself up to date. Everything here runs on this phone or your own " +
                    "Mac — Demeter still has no network access and never sees a password.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            // ---- Screenshots ----
            SectionTitle("Screenshots")
            if (tree == null) {
                Text(
                    "Take a screenshot of a usage page and Demeter updates the right account by itself. " +
                        "Screenshots of anything else leave nothing behind.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(12.dp))
                Button(onClick = { showDisclosure = true }) { Text("Turn on") }
            } else {
                StatusLine(
                    ok = granted,
                    text = if (granted) {
                        "Watching ${FolderGrants.displayPath(tree)}"
                    } else {
                        "Demeter can no longer read ${FolderGrants.displayPath(tree)}"
                    },
                )
                Text(
                    buildString {
                        append(
                            if (settings.lastPassAtEpochSec > 0) {
                                "Last checked ${TimeFormat.agoPhrase(Instant.ofEpochSecond(settings.lastPassAtEpochSec), now)}"
                            } else {
                                "Not checked yet"
                            },
                        )
                        append(" · $importedThisWeek imported this week")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .toggleable(
                            value = settings.autoApply,
                            role = Role.Switch,
                            onValueChange = { viewModel.setAutoApply(it) },
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Apply sure matches by themselves", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Each automatic update can be undone here or from its notification, until a " +
                                "newer reading replaces it. Off: every recognised screenshot waits in Review.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = settings.autoApply, onCheckedChange = null)
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (granted) {
                        FilledTonalButton(onClick = { viewModel.runCaptureNow { passResult = it } }) { Text("Check now") }
                    } else {
                        FilledTonalButton(onClick = { pickScreenshots.launch(FolderGrants.initialUri("Pictures/Screenshots")) }) {
                            Text("Choose folder again")
                        }
                    }
                    TextButton(
                        onClick = { viewModel.disableScreenshotInbox() },
                        // The Mac section below has its own "Turn off"; say which this is.
                        modifier = Modifier.semantics { contentDescription = "Turn off screenshot capture" },
                    ) { Text("Turn off") }
                }
                passResult?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                if (pending.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = onOpenReview) {
                        Text(if (pending.size == 1) "Review 1 screenshot" else "Review ${pending.size} screenshots")
                    }
                }
            }
            pickError?.let {
                Spacer(Modifier.height(6.dp))
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            // Shown even with the inbox off: turning it off must not take away the way back.
            if (recent.isNotEmpty()) RecentUpdates(recent, now, onUndo = viewModel::undoAutomaticUpdate)

            // ---- Mac bridge ----
            SectionTitle("Your Mac")
            BridgeSection(viewModel)

            // ---- Background ----
            SectionTitle("Keep it running")
            BackgroundSection(context)

            // ---- Shortcuts ----
            SectionTitle("Shortcuts")
            Text(
                "A Quick Settings tile opens the usage page Demeter knows least about — take a " +
                    "screenshot there and you're done. The widget shows what remains at a glance.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (Build.VERSION.SDK_INT >= 33) {
                    OutlinedButton(onClick = { requestTile(context) }) { Text("Add tile") }
                }
                OutlinedButton(onClick = { widgetUnsupported = !requestWidget(context) }) { Text("Add widget") }
            }
            // Some home screens can't take a widget from an app; the tap must not just do nothing.
            if (widgetUnsupported) {
                Text(
                    "Your home screen can't add widgets from here. Touch and hold an empty spot on it, " +
                        "choose Widgets, and find Demeter.",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            Spacer(Modifier.height(32.dp))
        }
    }

    if (showDisclosure) {
        AlertDialog(
            onDismissRequest = { showDisclosure = false },
            title = { Text("Let Demeter look at new screenshots?") },
            text = {
                Text(
                    "Demeter reads each new screenshot in the folder you choose — on this phone — to see " +
                        "whether it shows a usage page. It never copies, keeps, or sends images, and keeps " +
                        "nothing from other screenshots. Only screenshots taken from now on count.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showDisclosure = false
                    pickScreenshots.launch(FolderGrants.initialUri("Pictures/Screenshots"))
                }) { Text("Choose folder") }
            },
            dismissButton = { TextButton(onClick = { showDisclosure = false }) { Text("Not now") } },
        )
    }
}

@Composable
internal fun SectionTitle(text: String) {
    Spacer(Modifier.height(24.dp))
    HorizontalDivider()
    Spacer(Modifier.height(16.dp))
    Text(text, style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
    Spacer(Modifier.height(8.dp))
}

/** A check (fine), an amber warning (a risk to act on), or a red error (broken right now). */
@Composable
internal fun StatusLine(ok: Boolean, text: String, warning: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            if (ok) Icons.Filled.CheckCircle else Icons.Filled.Warning,
            contentDescription = null,
            tint = when {
                ok -> statusColors().healthy
                warning -> statusColors().useSoon
                else -> statusColors().urgent
            },
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

/**
 * The last week's screenshot updates (automatic or confirmed in Review) that can still be undone, each with its own Undo. The
 * notification's Undo goes away when it is dismissed, and is never posted when notifications
 * are off; this list stays. An update a newer reading has replaced drops off, because undoing
 * it would put an older reading back on top.
 */
@Composable
private fun RecentUpdates(rows: List<ImportUndo.Recent>, now: Instant, onUndo: (String) -> Unit) {
    Spacer(Modifier.height(16.dp))
    Text(
        // Lists Review-confirmed imports too, so "automatic" would be wrong.
        "Recent updates from screenshots",
        style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.semantics { heading() },
    )
    rows.forEach { row ->
        Row(
            Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(row.nickname, style = MaterialTheme.typography.bodyMedium)
                Text(
                    row.describe(now),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(
                onClick = { onUndo(row.importId) },
                modifier = Modifier.semantics { contentDescription = "Undo this update to ${row.nickname}" },
            ) { Text("Undo") }
        }
    }
}

/**
 * Android pauses apps that go unopened for months ("Pause app activity if unused"), which
 * would silently stop background checks. Offer the one switch that prevents it.
 */
@Composable
private fun BackgroundSection(context: Context) {
    var exempt by remember { mutableStateOf(isHibernationExempt(context)) }
    LifecycleResumeEffect(Unit) {
        exempt = isHibernationExempt(context)
        onPauseOrDispose { }
    }
    Text(
        "While capture is on, Demeter checks every 15 minutes and right after you take a screenshot. " +
            "Android may delay checks to save battery; the evidence age on each card always shows how fresh it is.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(10.dp))
    if (exempt) {
        StatusLine(ok = true, text = "Android won't pause Demeter for being unused")
    } else {
        StatusLine(ok = false, warning = true, text = "Android may pause Demeter if you don't open it for a few months")
        Spacer(Modifier.height(8.dp))
        FilledTonalButton(onClick = {
            val intent = Intent(Intent.ACTION_AUTO_REVOKE_PERMISSIONS, Uri.fromParts("package", context.packageName, null))
            runCatching { context.startActivity(intent) }
        }) { Text("Keep Demeter running") }
        Text(
            "In the screen that opens, turn off \"Pause app activity if unused\".",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun isHibernationExempt(context: Context): Boolean =
    if (Build.VERSION.SDK_INT >= 30) context.packageManager.isAutoRevokeWhitelisted else true

private fun requestTile(context: Context) {
    if (Build.VERSION.SDK_INT < 33) return
    val sbm = context.getSystemService(StatusBarManager::class.java) ?: return
    sbm.requestAddTileService(
        ComponentName(context, CheckUsageTileService::class.java),
        "Check usage",
        PlatformIcon.createWithResource(context, R.drawable.ic_notification),
        context.mainExecutor,
    ) { }
}

/** False when this home screen can't pin a widget for an app, so the caller can say so. */
private fun requestWidget(context: Context): Boolean {
    val manager = context.getSystemService(AppWidgetManager::class.java) ?: return false
    if (!manager.isRequestPinAppWidgetSupported) return false
    return manager.requestPinAppWidget(ComponentName(context, UsageWidgetProvider::class.java), null, null)
}
