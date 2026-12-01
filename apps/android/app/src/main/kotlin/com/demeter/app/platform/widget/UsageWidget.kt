package com.demeter.app.platform.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import com.demeter.app.DemeterApp
import com.demeter.app.MainActivity
import com.demeter.app.R
import com.demeter.app.ui.screens.headlineWindow
import com.demeter.domain.model.CapacityState
import com.demeter.domain.model.DashboardPolicy
import com.demeter.domain.model.MonitoredAccount
import com.demeter.domain.model.UsageAxis
import com.demeter.domain.model.UsageWindow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class UsageWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        UsageWidget.refresh(context)
    }

    // A resize changes how many rows fit.
    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) {
        UsageWidget.refresh(context)
    }
}

/**
 * Home-screen summary: one row per account with what remains and when it resets, the
 * accounts most in need of a look first, as many as the widget's height holds. Every time
 * on it is absolute ("Resets Tue 11:00 AM", "as of 9:14 AM"), so the widget stays true
 * between refreshes instead of showing a countdown that silently goes stale.
 */
object UsageWidget {

    /** One account's row. [age] sits under [value] so the figure never shows without it. */
    internal data class RowText(val value: String, val reset: String, val age: String)

    private val TIME = DateTimeFormatter.ofPattern("h:mm a")
    private val DAY = DateTimeFormatter.ofPattern("EEE")
    private val DAY_TIME = DateTimeFormatter.ofPattern("EEE h:mm a")
    private val DATE = DateTimeFormatter.ofPattern("MMM d")

    /** The declared minHeight, for launchers that haven't reported a size yet. */
    private const val DEFAULT_HEIGHT_DP = 110

    fun refresh(context: Context) {
        val app = context.applicationContext as DemeterApp
        app.appScope.launch { runCatching { render(app) } }
    }

    private suspend fun render(app: DemeterApp) {
        val manager = AppWidgetManager.getInstance(app)
        val ids = manager.getAppWidgetIds(ComponentName(app, UsageWidgetProvider::class.java))
        if (ids.isEmpty()) return
        val repo = app.container.repository
        val now = Instant.now()
        val zone = ZoneId.systemDefault()
        val windows = repo.windowStatesOnce().map { it.at(now) }.groupBy { it.accountId }
        val accounts = byNeed(repo.accounts().first(), windows, now)
        val open = PendingIntent.getActivity(
            app,
            0,
            Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        fun views(heightDp: Int): RemoteViews {
            val shown = rowsThatFit(heightDp, app.resources.configuration.fontScale, accounts.size)
            val views = RemoteViews(app.packageName, R.layout.widget_usage)
            views.setViewVisibility(R.id.w_empty, if (accounts.isEmpty()) View.VISIBLE else View.GONE)
            // The host may re-apply onto the existing views, so clear the previous rows first.
            views.removeAllViews(R.id.w_rows)
            accounts.take(shown).forEach { account ->
                val text = describe(account, headlineWindow(windows[account.id].orEmpty()), now, zone)
                val row = RemoteViews(app.packageName, R.layout.widget_usage_row)
                row.setTextViewText(R.id.w_name, account.nickname)
                row.setTextViewText(R.id.w_value, text.value)
                row.setTextViewText(R.id.w_reset, text.reset)
                row.setTextViewText(R.id.w_age, text.age)
                views.addView(R.id.w_rows, row)
            }
            val hidden = accounts.size - shown
            views.setViewVisibility(R.id.w_more, if (hidden > 0) View.VISIBLE else View.GONE)
            views.setTextViewText(R.id.w_more, moreLabel(hidden))
            views.setOnClickPendingIntent(R.id.w_root, open)
            return views
        }

        // Each widget may be a different size, and each orientation gets the rows its own
        // height holds; the launcher shows whichever matches the screen.
        for (id in ids) {
            val options = manager.getAppWidgetOptions(id)
            val sizes = heights(
                options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT),
                options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT),
            )
            manager.updateAppWidget(id, RemoteViews(views(sizes.landscapeDp), views(sizes.portraitDp)))
        }
    }

    internal data class Heights(val landscapeDp: Int, val portraitDp: Int)

    /**
     * The widget's height in each orientation. Android reports the landscape height as the
     * minimum and the portrait height as the maximum (a 4x2 widget is often about 117dp and
     * 220dp), so holding portrait to the minimum would hide accounts that fit.
     */
    internal fun heights(minHeightDp: Int, maxHeightDp: Int): Heights {
        val landscape = minHeightDp.takeIf { it > 0 } ?: DEFAULT_HEIGHT_DP
        return Heights(landscape, maxHeightDp.takeIf { it > 0 } ?: landscape)
    }

    internal fun moreLabel(hidden: Int) = "+$hidden more in Demeter"

    /**
     * Capacity about to be lost first, then accounts with a live figure (healthy, then used up),
     * then those Demeter can't vouch for right now (reset passed, new cycle, nothing recorded).
     * The widget answers "what remains?", so live numbers outrank reminders to check — the
     * Quick Settings tile is the shortcut to the account that most needs a look. Ties keep
     * their order.
     */
    internal fun byNeed(
        accounts: List<MonitoredAccount>,
        windows: Map<String, List<UsageWindow>>,
        now: Instant,
    ): List<MonitoredAccount> {
        val headline = accounts.associate { it.id to headlineWindow(windows[it.id].orEmpty()) }
        fun rank(a: MonitoredAccount): Int {
            val w = headline[a.id] ?: return 5
            return when (DashboardPolicy.usageAxis(w, now)) {
                UsageAxis.URGENT -> 0
                UsageAxis.USE_SOON -> 1
                UsageAxis.HEALTHY -> 2
                UsageAxis.EXHAUSTED -> 3
                UsageAxis.RESET_PASSED -> 4
                UsageAxis.UNKNOWN -> 5
            }
        }
        return accounts.sortedWith(
            compareBy<MonitoredAccount> { rank(it) }
                // Among accounts at risk, the one with more to lose first.
                .thenByDescending { a -> headline[a.id]?.let { DashboardPolicy.capacityAtRisk(it, now) } ?: 0.0 },
        )
    }

    /**
     * How many account rows fit in [heightDp] without clipping, leaving room for the
     * "+N more" line when some accounts don't fit. Always at least one when there is one.
     * Heights follow widget_usage*.xml: a text line takes about 1.33 × its sp size.
     */
    internal fun rowsThatFit(heightDp: Int, fontScale: Float, accounts: Int): Int {
        val line = 1.33f * fontScale
        val padding = 24f // 12dp top and bottom
        val title = 12 * line
        val row = 6 + (16 + 12) * line // value over age: the taller side of a row
        val more = 4 + 12 * line
        var n = accounts
        while (n > 1 && padding + title + n * row + (if (n < accounts) more else 0f) > heightDp) n--
        return n
    }

    internal fun describe(account: MonitoredAccount, w: UsageWindow?, now: Instant, zone: ZoneId): RowText {
        if (w == null) return RowText("—", "${account.provider.displayLabel} · no usage recorded yet", "")
        val reset = w.resetAt
        // Same rule as the app: a reset the screen gave only as a day has passed once that day ends.
        val resetPassed = w.resetHasPassed(now, zone)
        val cap = w.capacity
        val value = when {
            // Once the reset has passed, the old figure describes the previous cycle — showing
            // it would overstate what was used, so the value says what is actually known.
            resetPassed -> "Reset"
            cap is CapacityState.Known -> "${cap.remainingPercent}% left"
            cap is CapacityState.Exhausted -> "Used up"
            w.projection != null -> "New cycle"
            else -> "—"
        }
        val resetPart = when {
            reset == null -> "No reset time"
            resetPassed -> "Reset passed · check usage"
            else -> {
                val local = reset.atZone(zone)
                // A screen that gave only a date is stored as local midnight; by the same
                // rule as TimeFormat.resetLabel, show the day alone rather than a made-up 12:00 AM.
                val dateOnly = !w.resetTimeShown || (local.hour == 0 && local.minute == 0)
                val soon = Duration.between(now, reset) < Duration.ofDays(6)
                "Resets " + when {
                    soon && dateOnly -> DAY.format(local)
                    soon -> DAY_TIME.format(local)
                    else -> DATE.format(local)
                }
            }
        }
        val age = if (w.projection != null) {
            "projected"
        } else {
            val observed = w.observedAt.atZone(zone)
            val sameDay = observed.toLocalDate() == now.atZone(zone).toLocalDate()
            "as of " + if (sameDay) TIME.format(observed) else DATE.format(observed)
        }
        return RowText(value, resetPart, age)
    }
}
