package com.demeter.app.platform.tile

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.demeter.app.DemeterApp
import com.demeter.app.MainActivity
import com.demeter.app.platform.ProviderLinks
import com.demeter.app.platform.TimeFormat
import com.demeter.app.ui.screens.headlineWindow
import com.demeter.domain.model.MonitoredAccount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant

/**
 * Quick Settings "Check usage": one tap opens the usage page of whichever account Demeter
 * knows least about right now (oldest evidence, or a reset that has passed). With the
 * Screenshot Inbox on, a screenshot there is the whole update.
 */
class CheckUsageTileService : TileService() {

    /** Precomputed when the panel opens, because onClick must act immediately. */
    @Volatile
    private var target: MonitoredAccount? = null

    /** Whether the panel is showing the tile. Read and written on the main thread only. */
    private var listening = false

    override fun onStartListening() {
        listening = true
        val app = applicationContext as DemeterApp
        app.appScope.launch {
            val now = Instant.now()
            val accounts = app.container.repository.accounts().first()
            val windows = app.container.repository.windowStatesOnce().map { it.at(now) }.groupBy { it.accountId }
            // Stalest first: no evidence at all, then a passed or projected cycle, then the
            // oldest observation.
            fun needRank(acct: MonitoredAccount): Int {
                val w = headlineWindow(windows[acct.id].orEmpty()) ?: return 0
                val cycleUnseen = w.projection != null || w.resetAt?.isAfter(now) == false
                return if (cycleUnseen) 1 else 2
            }
            val pick = accounts.minWithOrNull(
                compareBy<MonitoredAccount>(
                    { needRank(it) },
                    { headlineWindow(windows[it.id].orEmpty())?.observedAt ?: Instant.EPOCH },
                ),
            )
            target = pick
            val detail = pick?.let { acct ->
                val w = headlineWindow(windows[acct.id].orEmpty())
                if (w == null) acct.nickname else "${acct.nickname} · ${TimeFormat.agoPhrase(w.observedAt, now)}"
            } ?: "No accounts yet"
            withContext(Dispatchers.Main) {
                // Quick Settings also opens over the lock screen. Like the notifications, the tile
                // keeps the nickname off it; the panel calls this again when it next opens unlocked.
                // A result that arrives after the panel closed would outlive it, so it shows none.
                val hideDetail = isLocked || !listening
                qsTile?.apply {
                    label = "Check usage"
                    state = if (pick != null) Tile.STATE_INACTIVE else Tile.STATE_UNAVAILABLE
                    if (Build.VERSION.SDK_INT >= 29) subtitle = if (hideDetail) null else detail
                    updateTile()
                }
            }
        }
    }

    override fun onStopListening() {
        listening = false
        // The tile keeps its last look while the panel is closed (Android 12+ even saves it
        // across restarts) and shows it the next time Quick Settings opens, over the lock screen
        // too, before onStartListening can change it. So the nickname goes when the panel closes.
        if (Build.VERSION.SDK_INT >= 29) {
            qsTile?.apply {
                subtitle = null
                updateTile()
            }
        }
    }

    override fun onClick() {
        // The usage page opens behind the lock screen otherwise.
        if (isLocked) unlockAndRun { open() } else open()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun open() {
        val account = target
        val intent = if (account != null) {
            ProviderLinks.viewIntent(ProviderLinks.usageUrl(account.provider))
        } else {
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(
                PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
            )
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }
}
