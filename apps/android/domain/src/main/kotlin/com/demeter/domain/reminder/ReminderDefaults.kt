package com.demeter.domain.reminder

import com.demeter.domain.model.WindowKind

/**
 * The reminders a newly tracked window gets without the user setting anything up.
 *
 * Weekly and monthly allowances are the ones people lose by forgetting: a day's notice is
 * enough to use what is left, and a note at the reset says it is back. Session windows reset
 * every few hours and credits never reset, so reminding about them would only be noise.
 */
object ReminderDefaults {

    const val ONE_DAY_MINUTES = 24 * 60

    fun leadsFor(kind: WindowKind): List<Int> = when (kind) {
        WindowKind.WEEKLY, WindowKind.MONTHLY -> listOf(ONE_DAY_MINUTES, AT_RESET_LEAD_MINUTES)
        WindowKind.SESSION, WindowKind.CREDITS, WindowKind.CUSTOM -> emptyList()
    }

    /** A rule for a new window, or null when that kind of window gets no automatic reminder. */
    fun ruleFor(id: String, accountId: String, windowId: String, kind: WindowKind): ReminderRule? {
        val leads = leadsFor(kind).takeIf { it.isNotEmpty() } ?: return null
        return newRule(id, accountId, windowId, leads)
    }

    /** How every new rule starts, whether Demeter sets it or the person does. */
    fun newRule(id: String, accountId: String, windowId: String, leads: List<Int>) = ReminderRule(
        id = id,
        accountId = accountId,
        windowId = windowId,
        leadMinutes = leads,
        evidencePolicy = EvidencePolicy.LAST_KNOWN,
        // The reset is the point of a reminder, so it still comes when the screen showed no
        // percentage ("Full reset", Perplexity) — it asks the user to check rather than guess.
        remindWhenUnknown = true,
        minRemainingPercent = 10,
        quietStartMinuteOfDay = null,
        quietEndMinuteOfDay = null,
        enabled = true,
    )
}
