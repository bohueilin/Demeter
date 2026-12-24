@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package com.demeter.app.ui.screens

import android.Manifest
import android.os.Build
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsNone
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.demeter.app.platform.NotificationHelper
import com.demeter.app.platform.TimeFormat
import com.demeter.app.ui.DemeterViewModel
import com.demeter.domain.model.UsageWindow
import com.demeter.domain.reminder.AT_RESET_LEAD_MINUTES
import com.demeter.domain.reminder.ReminderRule
import java.time.Duration

/** The warnings most people want for a limit of this length, plus the notice when it resets. */
internal fun quickLeads(limit: UsageWindow): List<Int> {
    val short = limit.effectiveDuration?.let { it < Duration.ofDays(1) } == true
    return (if (short) listOf(120, 60) else listOf(3 * 24 * 60, 2 * 24 * 60, 24 * 60)) + AT_RESET_LEAD_MINUTES
}

/**
 * The bell: tap when to be reminded, and it is saved. Only the chosen times change here; quiet
 * hours, the least amount left and any other times stay as set under "More options".
 */
@Composable
internal fun QuickReminderSheet(
    name: String,
    limit: UsageWindow,
    rule: ReminderRule?,
    viewModel: DemeterViewModel,
    onAllOptions: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val canPost = rememberCanPost()
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        viewModel.logPermissionResult(it)
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 28.dp)) {
            Text("Remind me", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            Text("$name · ${limit.label}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(16.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                quickLeads(limit).forEach { lead ->
                    val selected = rule != null && rule.enabled && lead in rule.leadMinutes
                    FilterChip(
                        selected = selected,
                        onClick = {
                            viewModel.toggleQuickLead(limit.accountId, limit.id, lead)
                            if (!selected && !canPost && Build.VERSION.SDK_INT >= 33) {
                                permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        },
                        label = { Text(leadChipLabel(lead)) },
                    )
                }
            }
            // Name the times this sheet has no chip for, including those a rule that is off
            // remembers: choosing a chip brings them back.
            val otherLeads = rule?.leadMinutes.orEmpty() - quickLeads(limit).toSet()
            if (otherLeads.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    (if (rule?.enabled == true) "Also on: " else "Turning one on also brings back: ") +
                        TimeFormat.leadsDescription(otherLeads),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!canPost && rule?.enabled == true) {
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Notifications are off, so reminders can't appear.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { NotificationHelper.openSettings(context) }) { Text("Turn on") }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "Android may deliver a reminder a little late.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = onAllOptions, Modifier.align(Alignment.End)) { Text("More options") }
        }
    }
}

/** Opens [QuickReminderSheet]: filled when a reminder is on, struck through when it could not appear. */
@Composable
internal fun ReminderBell(name: String, on: Boolean, tint: Color, onClick: () -> Unit) {
    val (icon, state) = when {
        !on -> Icons.Filled.NotificationsNone to "off"
        rememberCanPost() -> Icons.Filled.Notifications to "on"
        else -> Icons.Filled.NotificationsOff to "on, but notifications are off"
    }
    IconButton(onClick) { Icon(icon, contentDescription = "Reminders for $name, $state", tint = tint) }
}
