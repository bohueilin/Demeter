package com.demeter.app.platform.widget

import android.app.AlarmManager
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
import com.demeter.app.ui.screens.noResetNote
import com.demeter.app.ui.screens.upcoming
import com.demeter.domain.model.CapacityState
import com.demeter.domain.model.DashboardPolicy
import com.demeter.domain.model.MonitoredAccount
import com.demeter.domain.model.UsageAxis
import com.demeter.domain.model.UsageWindow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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

    /** How late a redraw at a reset may land: the shortest window Android allows without an exact-alarm grant. */
    private val REDRAW_WINDOW: Duration = Duration.ofMinutes(10)

    /**
     * One render at a time. Unserialized, a render that read the database before a change
     * (an account deleted, a newer figure saved) could land after the one that read it after,
     * and the widget would keep showing the older state.
     */
    private val renderLock = Mutex()

    fun refresh(context: Context) {
        val app = context.applicationContext as DemeterApp
        app.appScope.launch { renderLock.withLock { runCatching { render(app) } } }
    }

    private suspend fun render(app: DemeterApp) {
        val manager = AppWidgetManager.getInstance(app)
        val ids = manager.getAppWidgetIds(ComponentName(app, UsageWidgetProvider::class.java))
        if (ids.isEmpty()) {
            scheduleRedraw(app, ids, null)
            return
        }
        val repo = app.container.repository
        val now = Instant.now()
        val zone = ZoneId.systemDefault()
        val windows = repo.windowStatesOnce().map { it.at(now) }.groupBy { it.accountId }
        val accounts = byNeed(repo.accounts().first(), windows, now)
        val headline = accounts.associate { it.id to leadWindow(windows[it.id].orEmpty(), now, ZoneId.systemDefault()) }
        val open = PendingIntent.getActivity(
            app,
            0,
            Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        fun views(heightDp: Int): RemoteViews {
            val fit = fit(heightDp, app.resources.configuration.fontScale, accounts.size)
            val views = RemoteViews(app.packageName, R.layout.widget_usage)
            views.setViewVisibility(R.id.w_empty, if (accounts.isEmpty()) View.VISIBLE else View.GONE)
            // The host may re-apply onto the existing views, so clear the previous rows first.
            views.removeAllViews(R.id.w_rows)
            accounts.take(fit.rows).forEach { account ->
                val text = describe(account, headline[account.id], now, zone)
                val row = if (fit.compact) {
                    RemoteViews(app.packageName, R.layout.widget_usage_row_compact).apply {
                        setTextViewText(R.id.w_value, compactText(text))
                    }
                } else {
                    RemoteViews(app.packageName, R.layout.widget_usage_row).apply {
                        setTextViewText(R.id.w_value, text.value)
                        setTextViewText(R.id.w_reset, text.reset)
                        setTextViewText(R.id.w_age, text.age)
                    }
                }
                row.setTextViewText(R.id.w_name, account.nickname)
                views.addView(R.id.w_rows, row)
            }
            val hidden = accounts.size - fit.rows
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
        scheduleRedraw(app, ids, nextRedraw(headline.values, now, zone))
    }

    /**
     * When something on the widget next stops being true: the earliest reset still ahead (for
     * a date-only reset, the end of its day), or midnight when an age is a time of day, since
     * "as of 9:14 AM" would then date yesterday's figure as today's. Every account counts, since
     * a reset also changes which accounts come first.
     */
    internal fun nextRedraw(headlines: Collection<UsageWindow?>, now: Instant, zone: ZoneId): Instant? {
        val midnight = now.atZone(zone).toLocalDate().plusDays(1).atStartOfDay(zone).toInstant()
            .takeIf { headlines.any { it != null && agedByTimeOfDay(it, now, zone) } }
        return (headlines.mapNotNull { it?.resetCertainBy(zone) } + listOfNotNull(midnight))
            .filter { it.isAfter(now) }
            .minOrNull()
    }

    /** Evidence read today is dated by its time alone ("as of 9:14 AM"), which holds only until midnight. */
    private fun agedByTimeOfDay(w: UsageWindow, now: Instant, zone: ZoneId): Boolean =
        w.projection == null && w.observedAt.atZone(zone).toLocalDate() == now.atZone(zone).toLocalDate()

    /**
     * Redraws the widget at [at] whether or not a reminder fires then: a window with no rule,
     * or no "at reset" lead, would otherwise show last cycle's figure until the next periodic
     * update. Inexact and non-waking, so no exact-alarm permission is needed and a sleeping
     * phone is not woken: the redraw lands when the screen next comes on.
     */
    private fun scheduleRedraw(context: Context, ids: IntArray, at: Instant?) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        val redraw = PendingIntent.getBroadcast(
            context,
            0,
            Intent(context, UsageWidgetProvider::class.java)
                .setAction(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        if (at == null) {
            alarms.cancel(redraw)
        } else {
            alarms.setWindow(AlarmManager.RTC, at.toEpochMilli(), REDRAW_WINDOW.toMillis(), redraw)
        }
    }

    /** The upcoming window an account leads with; an expired one only when it has nothing else. */
    internal fun leadWindow(windows: List<UsageWindow>, now: Instant, zone: ZoneId): UsageWindow? =
        headlineWindow(upcoming(windows, now, zone)) ?: headlineWindow(windows)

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

    /** Sits on the title line beside "Demeter", so it is never the line a short widget cuts off. */
    internal fun moreLabel(hidden: Int) = "+$hidden more"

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
        val headline = accounts.associate { it.id to leadWindow(windows[it.id].orEmpty(), now, ZoneId.systemDefault()) }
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

    /** How many account rows to show, and whether they are the one-line [compact] form. */
    internal data class Fit(val rows: Int, val compact: Boolean)

    /**
     * How many full account rows fit in [heightDp] without clipping; "+N more" shares the
     * title line, so it needs no room of its own. When not even one full row fits (a short
     * widget at a large font scale), the age under the figure would be the part cut off, so
     * the top account gets a one-line row instead (see [compactText]). Two one-line rows are
     * taller than one full row, so there is only ever one. Heights follow widget_usage*.xml:
     * a text line takes about 1.33 × its sp size.
     */
    internal fun fit(heightDp: Int, fontScale: Float, accounts: Int): Fit {
        val line = 1.33f * fontScale
        val space = heightDp - (24 + 12 * line) // 12dp padding top and bottom, then the title line
        val row = 6 + (16 + 12) * line // value over age: the taller side of a row
        val rows = (space / row).toInt().coerceIn(0, accounts)
        return if (rows == 0 && accounts > 0) Fit(1, compact = true) else Fit(rows, compact = false)
    }

    /**
     * A one-line row's figure and age, in one text so neither can be clipped apart: the age
     * first and the figure kept in one piece (no-break spaces), so a line too narrow for
     * both drops the whole figure and never shows it without its age. The nickname beside it
     * is sized first (widget_usage_row_compact.xml), so the figure never shows without its account.
     */
    internal fun compactText(row: RowText): String =
        if (row.age.isEmpty()) row.value else "${row.age} · ${row.value.replace(' ', '\u00A0')}"

    internal fun describe(account: MonitoredAccount, w: UsageWindow?, now: Instant, zone: ZoneId): RowText {
        if (w == null) return RowText("—", "${account.provider.displayLabel} · no usage recorded yet", "")
        val reset = w.resetAt
        // Expired, with nothing current to show instead: no old figure, date or age. Same rule as
        // the app: a reset the screen gave only as a day has passed once that day ends.
        if (w.resetHasPassed(now, zone)) return RowText("—", "Needs a new reading", "")
        val cap = w.capacity
        val value = when {
            cap is CapacityState.Known -> "${cap.remainingPercent}% left"
            cap is CapacityState.Exhausted -> "Used up"
            w.projection != null -> "New cycle"
            else -> "—"
        }
        val resetPart = when {
            reset == null -> noResetNote(w)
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
        val observed = w.observedAt.atZone(zone)
        val age = when {
            w.projection != null -> "projected"
            agedByTimeOfDay(w, now, zone) -> "as of " + TIME.format(observed)
            else -> "as of " + DATE.format(observed)
        }
        return RowText(value, resetPart, age)
    }
}
