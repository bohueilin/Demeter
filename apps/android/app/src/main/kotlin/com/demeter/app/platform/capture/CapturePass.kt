package com.demeter.app.platform.capture

import com.demeter.app.DemeterApp
import com.demeter.app.platform.NotificationHelper
import com.demeter.app.platform.widget.UsageWidget
import kotlinx.coroutines.CancellationException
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

    /**
     * A background pass must never take the app down: an unexpected failure in one inbox (a
     * Keystore error, a provider file in a shape nobody foresaw) skips it this time and says so
     * in the history, and the next pass tries again.
     */
    private suspend fun <T> guarded(app: DemeterApp, what: String, block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        runCatching {
            app.container.repository.logEvent(
                null, null, "capture_error",
                "Demeter couldn't read $what this time and will try again (${e.javaClass.simpleName}).",
            )
        }
        null
    }

    // Off the main thread whoever calls it: a pass lists the Screenshots folder, decodes
    // images and verifies signatures, none of which may freeze the UI.
    suspend fun run(app: DemeterApp, reason: String): Summary = withContext(Dispatchers.IO) {
        exclusive {
            val settings = CaptureSettings(app)
            guarded(app, "the pictures waiting for a look") {
                if (app.container.repository.dropResetPending() == 0) NotificationHelper.cancelNeedsReview(app)
            }
            val screenshots = guarded(app, "screenshots") { ScreenshotInbox.scan(app, settings) } ?: ScreenshotInbox.Result()
            val bridge = guarded(app, "your Mac") { BridgeInbox.scan(app, settings) } ?: BridgeInbox.Result()
            val summary = Summary(screenshots, bridge)
            app.container.reconciler.reconcile(if (summary.changedEvidence) "inbox" else reason)
            settings.lastPassAtEpochSec = Instant.now().epochSecond
            UsageWidget.refresh(app)
            summary
        }
    }
}
