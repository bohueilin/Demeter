@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.demeter.app.ui.screens

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.demeter.app.platform.NotificationHelper
import com.demeter.app.platform.TimeFormat
import com.demeter.app.ui.DemeterViewModel
import com.demeter.domain.model.WindowState
import com.demeter.domain.reminder.AT_RESET_LEAD_MINUTES
import com.demeter.domain.reminder.DeliveryDecision
import com.demeter.domain.reminder.EvidencePolicy
import com.demeter.domain.reminder.LEAD_TIME_CHOICES_MINUTES
import com.demeter.domain.reminder.ReminderPolicy
import com.demeter.domain.reminder.ReminderRule
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** Everything about one limit's reminders, with a preview of what they would say. */
@Composable
fun ReminderEditorScreen(viewModel: DemeterViewModel, accountId: String, windowId: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val account by viewModel.repo.accountFlow(accountId).collectAsStateWithLifecycle(initialValue = null)
    val now by nowTicker()
    var limit by remember { mutableStateOf<WindowState?>(null) }
    var rule by remember {
        mutableStateOf(
            ReminderRule(
                id = UUID.randomUUID().toString(),
                accountId = accountId,
                windowId = windowId,
                leadMinutes = emptyList(),
                evidencePolicy = EvidencePolicy.LAST_KNOWN,
                remindWhenUnknown = false,
                minRemainingPercent = 10,
                quietStartMinuteOfDay = null,
                quietEndMinuteOfDay = null,
                enabled = true,
            ),
        )
    }
    var blocked by remember { mutableStateOf(false) }

    LaunchedEffect(windowId) {
        limit = viewModel.repo.windowStateFor(windowId)
        rule = viewModel.repo.ruleForWindow(windowId)
            ?: rule.copy(leadMinutes = limit?.window?.let { quickLeads(it).takeLast(2) }.orEmpty())
    }

    fun save(onDone: () -> Unit) = viewModel.saveRule(rule.copy(enabled = rule.enabled && rule.leadMinutes.isNotEmpty()), onDone)
    val askToNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        viewModel.logPermissionResult(granted)
        blocked = !granted
        save { if (granted) onBack() }
    }

    Page(
        "Reminders",
        onBack,
        mainButton = {
            MainButton("Save") {
                if (rule.enabled && Build.VERSION.SDK_INT >= 33 && !NotificationHelper.canPost(context)) {
                    askToNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    save(onBack)
                }
            }
        },
    ) {
        SwitchRow("${account?.nickname.orEmpty()} · ${limit?.window?.label.orEmpty()}", null, rule.enabled) { rule = rule.copy(enabled = it) }
        if (blocked) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Saved, but notifications are off, so reminders can't appear.",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                TextButton(onClick = { NotificationHelper.openSettings(context) }) { Text("Turn on") }
            }
        }
        if (!rule.enabled) return@Page

        SectionTitle("When")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val length = limit?.window?.effectiveDuration?.toMinutes() ?: Long.MAX_VALUE
            LEAD_TIME_CHOICES_MINUTES.filter { it < length || it in rule.leadMinutes }.forEach { lead ->
                val on = lead in rule.leadMinutes
                FilterChip(
                    selected = on,
                    onClick = {
                        val leads = if (on) rule.leadMinutes - lead else rule.leadMinutes + lead
                        rule = rule.copy(leadMinutes = leads.sortedDescending())
                    },
                    label = { Text(leadChipLabel(lead)) },
                )
            }
        }
        SwitchRow(
            "Quiet from 10 PM to 7 AM",
            "Night reminders wait until morning, or come just before the reset.",
            rule.quietStartMinuteOfDay != null,
        ) {
            rule = rule.copy(quietStartMinuteOfDay = (22 * 60).takeIf { _ -> it }, quietEndMinuteOfDay = (7 * 60).takeIf { _ -> it })
        }

        SectionTitle("Only if at least this much is left")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0, 1, 10, 25, 50).forEach { percent ->
                FilterChip(
                    selected = rule.minRemainingPercent == percent,
                    onClick = { rule = rule.copy(minRemainingPercent = percent) },
                    label = { Text(if (percent == 0) "Any amount" else "$percent%") },
                )
            }
        }
        SwitchRow(
            "Also when the amount isn't known",
            "The reminder then only says when it resets.",
            rule.remindWhenUnknown,
        ) { rule = rule.copy(remindWhenUnknown = it) }

        SectionTitle("If your number is old")
        EvidencePolicy.entries.forEach { policy ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp)
                    .selectable(rule.evidencePolicy == policy, role = Role.RadioButton) { rule = rule.copy(evidencePolicy = policy) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(rule.evidencePolicy == policy, onClick = null, Modifier.padding(end = 12.dp))
                Column {
                    Text(policy.displayLabel, style = MaterialTheme.typography.bodyLarge)
                    Text(policy.description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        SectionTitle("What it would say now")
        Card(Modifier.fillMaxWidth()) {
            val (title, body) = limit?.let { preview(account?.nickname.orEmpty(), it, rule, now) } ?: return@Card
            Column(Modifier.padding(16.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(body, style = MaterialTheme.typography.bodyMedium)
            }
        }
        Text(
            "Android may deliver a reminder a little late.",
            Modifier.padding(top = 12.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** The reminder as [rule] would send it now, decided and worded by the code that really sends it. */
private fun preview(name: String, state: WindowState, rule: ReminderRule, now: Instant): Pair<String, String> {
    val zone = ZoneId.systemDefault()
    val limit = state.at(now)
    val resetAt = limit.resetAt ?: return "Nothing yet" to "Demeter doesn't know when this limit resets."
    if (rule.leadMinutes.isEmpty()) return "No reminder" to "Choose when, above."
    // With only "When it resets" chosen, show that notice, as it would arrive.
    val lead = rule.leadMinutes.filter { it > 0 }.minOrNull() ?: AT_RESET_LEAD_MINUTES
    val at = if (lead == AT_RESET_LEAD_MINUTES) maxOf(now, limit.resetCertainBy(zone) ?: now) else now
    return when (val decision = ReminderPolicy.evaluateAtDelivery(rule, state.window, state.cadence, resetAt, lead, at, zone)) {
        is DeliveryDecision.Deliver ->
            NotificationHelper.reminderText(name, state.window, decision, resetAt, state.cadence, now, zone)
        is DeliveryDecision.Suppress -> "No reminder" to decision.reason
    }
}

/** "3 days before", or "When it resets". */
internal fun leadChipLabel(lead: Int): String =
    if (lead == AT_RESET_LEAD_MINUTES) "When it resets" else TimeFormat.leadPhrase(lead) + " before"
