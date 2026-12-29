@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.demeter.app.ui.screens

import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.demeter.app.data.PasteParser
import com.demeter.app.data.UsageScreenParser
import com.demeter.app.platform.TimeFormat
import com.demeter.app.ui.DemeterViewModel
import com.demeter.domain.model.CapacityState
import com.demeter.domain.model.SourceType
import com.demeter.domain.model.UsageWindow
import com.demeter.domain.model.WindowKind
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/** What the page says about the number typed in; the last two need no number. */
private enum class Amount(val label: String) { LEFT("left"), USED("used"), USED_UP("Used up"), NOT_SHOWN("It doesn't say") }

/**
 * One limit, typed in as the usage page shows it. Nothing is filled in for the person except a
 * reset Demeter already knows, and nothing is saved until every question has an answer: a number
 * nobody read must never be stored.
 *
 * @param windowId the limit to correct, or null to add one.
 */
@Composable
fun WindowEditorScreen(
    viewModel: DemeterViewModel,
    accountId: String,
    windowId: String?,
    onSaved: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val account by viewModel.repo.accountFlow(accountId).collectAsStateWithLifecycle(initialValue = null)
    val states by viewModel.repo.windowStates().collectAsStateWithLifecycle(initialValue = emptyList())
    val now by nowTicker()

    var known by remember { mutableStateOf<UsageWindow?>(null) } // the limit being corrected
    var kind by rememberSaveable { mutableStateOf(WindowKind.WEEKLY) }
    var name by rememberSaveable { mutableStateOf("") }
    var number by rememberSaveable { mutableStateOf("") }
    var amount by rememberSaveable { mutableStateOf<Amount?>(null) }
    var resetText by rememberSaveable { mutableStateOf("") }
    var noReset by rememberSaveable { mutableStateOf(false) }
    var source by rememberSaveable { mutableStateOf(SourceType.MANUAL) }
    var pasteNote by remember { mutableStateOf("") }
    var pasted by remember { mutableStateOf(emptyList<UsageScreenParser.ParsedWindow>()) }
    var removing by remember { mutableStateOf(false) }
    var filled by rememberSaveable { mutableStateOf(false) } // once: what the person changed since stays

    fun resetWords(at: Instant, timeShown: Boolean) =
        if (timeShown) TimeFormat.resetLabel(at) else TimeFormat.parsedResetLabel(at, false).substringBefore(" ·")
    val knownReset = known?.takeUnless { it.resetHasPassed(Instant.now(), ZoneId.systemDefault()) }?.let { w -> w.resetAt?.let { resetWords(it, w.resetTimeShown) } }

    LaunchedEffect(windowId) {
        val limit = windowId?.let { viewModel.repo.windowStateFor(it) }?.at(Instant.now()) ?: return@LaunchedEffect
        known = limit
        if (filled) return@LaunchedEffect
        filled = true
        kind = limit.kind
        name = limit.label
        if (!limit.resetHasPassed(Instant.now(), ZoneId.systemDefault())) {
            limit.resetAt?.let { resetText = resetWords(it, limit.resetTimeShown) }
        }
    }

    // Untouched, the known reset is kept to the second; retyped, it is read like a screenshot.
    val reset = known?.takeIf { resetText == knownReset }?.let { it.resetAt!! to it.resetTimeShown }
        ?: UsageScreenParser.typedReset(resetText, now)
            ?.takeIf { (at, timeShown) -> at.plus(if (timeShown) Duration.ZERO else Duration.ofDays(1)).isAfter(now) }
    val typed = number.toIntOrNull()?.takeIf { it in 0..100 }
    val left = when (amount) {
        Amount.LEFT -> typed
        Amount.USED -> typed?.let { 100 - it }
        Amount.USED_UP -> 0
        Amount.NOT_SHOWN, null -> null
    }
    val usualName = kind.usualName
    val taken = windowId == null && states.any { it.window.accountId == accountId && it.window.label.equals(usualName, ignoreCase = true) }
    val needsName = windowId == null && (kind == WindowKind.CUSTOM || taken)
    val ready = (left != null || amount == Amount.NOT_SHOWN) && (noReset || reset != null) && !(needsName && name.isBlank())

    fun paste() {
        val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
        val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
        pasted = UsageScreenParser.parseText(text)
        if (pasted.size > 1) return // the dialog below shows them all
        val one = PasteParser.parse(text)
        one.percent?.let {
            number = "$it"
            amount = when (one.isLeft) {
                true -> Amount.LEFT
                false -> Amount.USED
                null -> null
            }
        }
        one.reset?.let { (at, timeShown) ->
            resetText = resetWords(at, timeShown)
            noReset = false
        }
        if (windowId == null) one.kind?.let { kind = it }
        val found = one.percent != null || one.reset != null
        if (found) source = SourceType.PASTE
        pasteNote = if (found) {
            "Filled in from the text you copied. Check it, then save."
        } else {
            "The text you copied doesn't look like a usage page."
        }
    }

    @Composable
    fun WhichLimit() {
        SectionTitle("Which limit?")
        Chips(WindowKind.entries, { it.displayLabel }, { it == kind }) { kind = it }
        if (needsName || windowId != null) {
            OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Its name on the page") }, singleLine = true)
        }
    }

    Page(
        if (windowId == null) "Type in the numbers" else known?.label.orEmpty(),
        onBack,
        mainButton = {
            MainButton("Save", enabled = ready) {
                viewModel.recordEvidence(
                    accountId = accountId,
                    windowId = windowId,
                    label = name.trim().ifEmpty { usualName },
                    kind = kind,
                    capacity = when {
                        left == null -> CapacityState.UnknownLimit()
                        left == 0 -> CapacityState.Exhausted
                        else -> CapacityState.Known(left)
                    },
                    resetAt = reset?.first.takeUnless { noReset },
                    duration = kind.defaultDuration,
                    source = source,
                    resetTimeShown = noReset || reset?.second != false,
                    onDone = onSaved,
                )
            }
        },
    ) {
        Text(
            "Copy what ${account?.provider?.displayLabel ?: "the tool"}'s usage page says.",
            style = MaterialTheme.typography.bodyLarge,
        )

        if (windowId == null) WhichLimit()

        SectionTitle("How much?")
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                number,
                {
                    number = it.filter(Char::isDigit).take(3)
                    if (amount == Amount.USED_UP || amount == Amount.NOT_SHOWN) amount = null
                },
                // Sized from its own text: Android scales a length this big less than it scales text.
                Modifier.width(with(LocalDensity.current) { 16.sp.toDp() * 7 }),
                label = { Text("Number") },
                suffix = { Text("%") },
                isError = number.isNotEmpty() && typed == null,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            Chips(listOf(Amount.USED, Amount.LEFT), { it.label }, { it == amount }) { amount = it }
        }
        Chips(listOf(Amount.USED_UP, Amount.NOT_SHOWN), { it.label }, { it == amount }) {
            amount = it
            number = ""
        }
        when {
            number.isNotEmpty() && typed == null -> "A percentage goes from 0 to 100."
            typed != null && amount == null -> "Is that used or left?"
            left != null && amount == Amount.USED -> "So $left% is left."
            else -> null
        }?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }

        SectionTitle("When does it reset?")
        OutlinedTextField(
            resetText,
            {
                resetText = it
                noReset = false
            },
            Modifier.fillMaxWidth(),
            label = { Text("Date or time") },
            placeholder = { Text("Dec 31, 1:30 PM") },
            supportingText = {
                Text(
                    when {
                        noReset || resetText.isBlank() -> "Like \"3 hr 5 min\", \"Thu 1:30 PM\" or \"Dec 31\"."
                        reset == null -> "Demeter can't read that yet. Try \"3 hr 5 min\" or \"Dec 31, 1:30 PM\"."
                        else -> "Resets ${TimeFormat.untilReset(reset.first, reset.second, now)}"
                    },
                )
            },
            singleLine = true,
        )
        Chips(listOf("It doesn't say"), { it }, { noReset }) {
            noReset = !noReset
            resetText = ""
        }

        if (windowId != null) WhichLimit() // seldom changed, so last
        TextButton(onClick = ::paste, FlushLeft.padding(top = 16.dp)) { Text("Paste text copied from the page") }
        // Always here, so TalkBack announces the text when it changes.
        Text(pasteNote, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium)
        if (windowId != null) {
            TextButton(onClick = { removing = true }, FlushLeft) { Text("Remove this limit", color = MaterialTheme.colorScheme.error) }
        }
    }
    if (pasted.size > 1) {
        AlertDialog(
            onDismissRequest = { pasted = emptyList() },
            title = { Text("Is this right?") },
            text = { Text(pasted.joinToString("\n\n") { "${it.label}\n${it.inWords(now)}" }, Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = {
                TextButton(onClick = {
                    // Closed first: a second tap would save them twice.
                    val limits = pasted
                    pasted = emptyList()
                    viewModel.savePasted(accountId, limits, onSaved)
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { pasted = emptyList() }) { Text("Don't save") } },
        )
    }
    if (removing && windowId != null) {
        AlertDialog(
            onDismissRequest = { removing = false },
            title = { Text("Remove ${known?.label.orEmpty()}?") },
            text = { Text("Its reminders stop too. A new screenshot that shows this limit adds it again.") },
            confirmButton = {
                TextButton(onClick = {
                    removing = false
                    viewModel.deleteWindow(accountId, windowId)
                    onBack()
                }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { removing = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun <T> Chips(options: List<T>, label: (T) -> String, selected: (T) -> Boolean, onPick: (T) -> Unit) =
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { Choice(selected(it), label(it), onClick = { onPick(it) }) }
    }
