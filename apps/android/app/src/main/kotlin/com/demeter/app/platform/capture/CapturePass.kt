package com.demeter.app.platform.capture

import com.demeter.app.DemeterApp
import com.demeter.app.platform.widget.UsageWidget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant

/**
 * One pass of automatic capture: scan the inboxes the user enabled, then repair the reminder
 * schedule (which also rolls projected cycles forward) and refresh the home-screen widget.
 * Serialised, because the app opening and a background job can arrive together.
 */
object CapturePass {

    private val mutex = Mutex()

    suspend fun <T> exclusive(block: suspend () -> T): T = mutex.withLock { block() }

    data class Summary(val screenshots: ScreenshotInbox.Result, val bridge: BridgeInbox.Result) {
        val changedEvidence: Boolean get() = screenshots.imported > 0 || bridge.windowsUpdated > 0

        fun describe(): String? = listOfNotNull(
            screenshots.describe(),
            bridge.describe(),
        ).joinToString(" · ").ifBlank { null }
    }

    /**
     * Runs [block] while no pass is in flight. A pass works from rows it read at its start, so
     * anything that removes or replaces what a pass writes (Delete all data, unpairing) goes
     * through here — otherwise the pass would write it straight back. Not reentrant: [block]
     * must never call [run].
     */
    suspend fun <T> exclusive(block: suspend () -> T): T = mutex.withLock { block() }

    // Off the main thread whoever calls it: a pass lists the Screenshots folder, decodes
    // images and verifies signatures, none of which may freeze the UI.
    suspend fun run(app: DemeterApp, reason: String): Summary = withContext(Dispatchers.IO) {
        exclusive {
            val settings = CaptureSettings(app)
            val screenshots = ScreenshotInbox.scan(app, settings)
            val bridge = BridgeInbox.scan(app, settings)
            val summary = Summary(screenshots, bridge)
            app.container.reconciler.reconcile(if (summary.changedEvidence) "inbox" else reason)
            settings.lastPassAtEpochSec = Instant.now().epochSecond
            summary.describe()?.let { settings.lastPassSummary = it }
            UsageWidget.refresh(app)
            summary
        }
    }
}
