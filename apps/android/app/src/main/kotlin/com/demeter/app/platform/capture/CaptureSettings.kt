package com.demeter.app.platform.capture

import android.content.Context
import android.net.Uri

/** Local, per-device switches for automatic capture. Nothing here ever leaves the phone. */
class CaptureSettings(context: Context) {

    private val prefs = context.getSharedPreferences("demeter", Context.MODE_PRIVATE)

    /** The Screenshots folder the user granted, or null when the Screenshot Inbox is off. */
    var screenshotTree: Uri?
        get() = prefs.getString(KEY_SCREENSHOT_TREE, null)?.let(Uri::parse)
        set(value) = prefs.edit().putString(KEY_SCREENSHOT_TREE, value?.toString()).apply()

    /**
     * Only screenshots modified after this moment are considered — enabling the inbox never
     * sweeps through years of old screenshots.
     */
    var screenshotSinceMs: Long
        get() = prefs.getLong(KEY_SCREENSHOT_SINCE, 0L)
        set(value) = prefs.edit().putLong(KEY_SCREENSHOT_SINCE, value).apply()

    /** Where the Mac's numbers arrive: its one file (in a cloud folder), or the folder it fills over a cable. Null when off. */
    var bridgeUri: Uri?
        get() = prefs.getString(KEY_BRIDGE_TREE, null)?.let(Uri::parse)
        set(value) = prefs.edit().putString(KEY_BRIDGE_TREE, value?.toString()).apply()

    /** When false, every recognised screenshot waits in Review instead of applying itself. */
    var autoApply: Boolean
        get() = prefs.getBoolean(KEY_AUTO_APPLY, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_APPLY, value).apply()

    /** When true, each new weekly or monthly window gets reminders without any setup. */
    var autoReminders: Boolean
        get() = prefs.getBoolean(KEY_AUTO_REMINDERS, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_REMINDERS, value).apply()

    /** The user said "Not now" to the Today-screen invitation to turn automatic capture on. */
    var captureNudgeDismissed: Boolean
        get() = prefs.getBoolean(KEY_NUDGE_DISMISSED, false)
        set(value) = prefs.edit().putBoolean(KEY_NUDGE_DISMISSED, value).apply()

    /** The same for the invitation to allow reminder notifications. */
    var reminderNudgeDismissed: Boolean
        get() = prefs.getBoolean(KEY_REMINDER_NUDGE_DISMISSED, false)
        set(value) = prefs.edit().putBoolean(KEY_REMINDER_NUDGE_DISMISSED, value).apply()

    /** Bridge windows the last snapshot reported but Demeter couldn't link on its own (JSON). */
    var bridgeUnlinkedJson: String?
        get() = prefs.getString(KEY_BRIDGE_UNLINKED, null)
        set(value) = prefs.edit().putString(KEY_BRIDGE_UNLINKED, value).apply()

    /** Bridge window keys the user said not to track: skipped on every snapshot, never asked about. */
    var bridgeIgnoredKeys: Set<String>
        // A copy: the set getStringSet returns must not be held or changed.
        get() = prefs.getStringSet(KEY_BRIDGE_IGNORED, null)?.toSet().orEmpty()
        set(value) = prefs.edit().putStringSet(KEY_BRIDGE_IGNORED, value.toSet()).apply()

    /**
     * The Screenshots ledger has had its one-time tidy (see ScreenshotInbox.tidyPlan). Kept by
     * "Delete all data": every row written after that is under the current key already.
     */
    var screenshotLedgerTidied: Boolean
        get() = prefs.getBoolean(KEY_LEDGER_TIDIED, false)
        set(value) = prefs.edit().putBoolean(KEY_LEDGER_TIDIED, value).apply()

    var lastPassAtEpochSec: Long
        get() = prefs.getLong(KEY_LAST_PASS, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_PASS, value).apply()

    val anyInboxEnabled: Boolean get() = screenshotTree != null || bridgeUri != null

    /**
     * Wipes every capture setting (used by "Delete all data"), and the inbox ledger's key with
     * them, so no ledger row that survives anywhere can be matched to a file. Grants are
     * released separately.
     */
    fun clear() {
        prefs.edit()
            .remove(KEY_SCREENSHOT_TREE).remove(KEY_SCREENSHOT_SINCE).remove(KEY_BRIDGE_TREE)
            .remove(KEY_AUTO_APPLY).remove(KEY_LAST_PASS).remove(KEY_LAST_SUMMARY).remove(KEY_BRIDGE_UNLINKED)
            .remove(KEY_AUTO_REMINDERS).remove(KEY_NUDGE_DISMISSED).remove(KEY_REMINDER_NUDGE_DISMISSED)
            .remove(KEY_BRIDGE_IGNORED)
            .apply()
        ScreenshotInbox.forgetLedgerKey()
    }

    private companion object {
        const val KEY_SCREENSHOT_TREE = "capture_screenshot_tree"
        const val KEY_SCREENSHOT_SINCE = "capture_screenshot_since_ms"
        const val KEY_BRIDGE_TREE = "capture_bridge_tree"
        const val KEY_AUTO_APPLY = "capture_auto_apply"
        const val KEY_LAST_PASS = "capture_last_pass"
        const val KEY_LAST_SUMMARY = "capture_last_summary" // no longer written, still wiped
        const val KEY_BRIDGE_UNLINKED = "capture_bridge_unlinked"
        const val KEY_BRIDGE_IGNORED = "capture_bridge_ignored"
        const val KEY_AUTO_REMINDERS = "auto_reminders"
        const val KEY_NUDGE_DISMISSED = "capture_nudge_dismissed"
        const val KEY_REMINDER_NUDGE_DISMISSED = "reminder_nudge_dismissed"
        const val KEY_LEDGER_TIDIED = "capture_screenshot_ledger_tidied"
    }
}
