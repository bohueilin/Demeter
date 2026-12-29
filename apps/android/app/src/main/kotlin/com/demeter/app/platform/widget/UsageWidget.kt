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
import com.demeter.app.ui.screens.blockedBy
import com.demeter.app.ui.screens.byUrgency
import com.demeter.app.ui.screens.isUsedUp
import com.demeter.app.ui.screens.leadWindow
import com.demeter.app.ui.screens.nextTitle
import com.demeter.app.ui.screens.nextToUse
import com.demeter.app.ui.screens.percentLeft
import com.demeter.app.ui.screens.providerLogoRes
import com.demeter.app.ui.screens.resetLine
import com.demeter.domain.model.UsageWindow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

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
 * The home-screen widget: which tool to use next, then one row per tool with what is left and
 * when it resets, in the same order as Today, as many as its height holds. Every time on it is
 * absolute ("Resets Tue 11:00 AM", "checked 9:14 AM"), so it stays true between refreshes.
 */
object UsageWidget {

    /** One tool's row. [age] sits under [value] so the figure never shows without it. */
    internal data class RowText(val value: String, val reset: String, val age: String)

    private val TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)
    private val DAY = DateTimeFormatter.ofPattern("EEE", Locale.ENGLISH)
    private val DAY_TIME = DateTimeFormatter.ofPattern("EEE h:mm a", Locale.ENGLISH)
    private val DATE = DateTimeFormatter.ofPattern("MMM d", Locale.ENGLISH)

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
        val limits = repo.windowStatesOnce().map { it.at(now) }.groupBy { it.accountId }
        val accounts = byUrgency(repo.accounts().first(), limits, now)
        val next = nextToUse(accounts, limits, now)
        val headline = accounts.associate { it.id to leadWindow(limits[it.id].orEmpty(), now) }
        val waiting = accounts.associate { it.id to blockedBy(limits[it.id].orEmpty(), now) }
        val open = PendingIntent.getActivity(
            app,
            0,
            Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        fun views(widthDp: Int, heightDp: Int): RemoteViews {
            val fit = fit(widthDp, heightDp, app.resources.configuration.fontScale, accounts.size)
            val views = RemoteViews(app.packageName, R.layout.widget_usage)
            views.setViewVisibility(R.id.w_empty, if (accounts.isEmpty()) View.VISIBLE else View.GONE)
            views.setViewVisibility(R.id.w_title, if (next == null) View.VISIBLE else View.GONE)
            views.setViewVisibility(R.id.w_next, if (next == null) View.GONE else View.VISIBLE)
            next?.let { views.setTextViewText(R.id.w_next, nextTitle(it.nickname, headline.getValue(it.id)!!, now)) }
            // The host may re-apply onto the existing views, so clear the previous rows first.
            views.removeAllViews(R.id.w_rows)
            accounts.take(fit.rows).forEach { account ->
                val text = describe(headline[account.id], waiting[account.id], now, zone)
                val row = if (fit.compact) {
                    RemoteViews(app.packageName, R.layout.widget_usage_row_compact).apply {
                        setTextViewText(R.id.w_value, compactText(text))
                    }
                } else {
                    RemoteViews(app.packageName, R.layout.widget_usage_row).apply {
                        setImageViewResource(R.id.w_logo, providerLogoRes(account.provider))
                        setTextViewText(R.id.w_value, text.value)
                        setTextViewText(R.id.w_reset, text.reset)
                        setTextViewText(R.id.w_age, text.age)
                        if (!fit.logo) {
                            setViewVisibility(R.id.w_logo, View.GONE)
                            setInt(R.id.w_reset, "setMaxLines", 2)
                        }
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
            manager.updateAppWidget(
                id,
                RemoteViews(
                    views(options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH), sizes.landscapeDp),
                    views(options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH), sizes.portraitDp),
                ),
            )
        }
        scheduleRedraw(app, ids, nextRedraw(headline.values + waiting.values, now, zone))
    }

    /**
     * When something on the widget next stops being true: the earliest reset still ahead (for
     * a date-only reset, the end of its day), or midnight when an age is a time of day, since
     * "checked 9:14 AM" would then date yesterday's figure as today's. Every tool counts, since a
     * reset also changes which one comes first.
     */
    internal fun nextRedraw(headlines: Collection<UsageWindow?>, now: Instant, zone: ZoneId): Instant? {
        val midnight = now.atZone(zone).toLocalDate().plusDays(1).atStartOfDay(zone).toInstant()
            .takeIf { headlines.any { it != null && agedByTimeOfDay(it, now, zone) } }
        return (headlines.mapNotNull { it?.resetCertainBy(zone) } + listOfNotNull(midnight))
            .filter { it.isAfter(now) }
            .minOrNull()
    }

    /** Evidence read today is dated by its time alone ("checked 9:14 AM"), which holds only until midnight. */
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

    /** Sits on the title line, so it is never the line a short widget cuts off. */
    internal fun moreLabel(hidden: Int) = "+$hidden more"

    /** How many rows to show, whether they are the one-line [compact] form, and if a [logo] fits in the full ones. */
    internal data class Fit(val rows: Int, val compact: Boolean, val logo: Boolean)

    /**
     * How many full rows fit in [heightDp] without clipping; "+N more" shares the
     * title line, so it needs no room of its own. When not even one full row fits (a short
     * widget at a large font scale), the age under the figure would be the part cut off, so
     * the top tool gets a one-line row instead (see [compactText]). Two one-line rows are
     * taller than one full row, so there is only ever one. Heights follow widget_usage*.xml:
     * a text line takes about 1.33 × its sp size.
     *
     * "Resets Sat 10:59 AM" beside "checked 10:59 AM" is about 210dp of text. In a narrow widget,
     * or in large text, the logo makes way for it, and narrower still the reset takes two lines.
     */
    internal fun fit(widthDp: Int, heightDp: Int, fontScale: Float, accounts: Int): Fit {
        val line = 1.33f * fontScale
        val logo = widthDp >= 82 + 210 * fontScale
        val space = heightDp - (24 + 4 + 14 * line) // 12dp padding top and bottom, then the red tag
        // The logo, or what is taller: value over age, or the name over a two-line reset.
        val oneLineReset = widthDp >= 40 + 210 * fontScale
        val row = 6 + maxOf(32f, (if (oneLineReset) 16 + 12 else 14 + 2 * 12) * line)
        val rows = (space / row).toInt().coerceIn(0, accounts)
        return if (rows == 0 && accounts > 0) Fit(1, compact = true, logo = false) else Fit(rows, compact = false, logo)
    }

    /**
     * A one-line row's figure and age, in one text so neither can be clipped apart: the age
     * first and the figure kept in one piece (no-break spaces), so a line too narrow for
     * both drops the whole figure and never shows it without its age. The nickname beside it
     * is sized first (widget_usage_row_compact.xml), so the figure never shows without its account.
     */
    internal fun compactText(row: RowText): String =
        if (row.age.isEmpty()) row.value else "${row.age} · ${row.value.replace(' ', '\u00A0')}"

    /** @param waiting the used-up 5-hour limit that keeps the tool from being used now, if any. */
    internal fun describe(w: UsageWindow?, waiting: UsageWindow?, now: Instant, zone: ZoneId): RowText {
        if (w == null) return RowText("—", "No numbers yet", "")
        // Reset since, so nothing on record is true any more: no old figure, date or age.
        if (w.projection != null || w.resetHasPassed(now, zone)) return RowText("—", "Needs a new number", "")
        val percent = percentLeft(w)
        val observed = w.observedAt.atZone(zone)
        return RowText(
            value = when (percent) {
                null -> "—"
                0 -> "Used up"
                else -> "$percent% left"
            },
            reset = when {
                waiting != null && !isUsedUp(w) ->
                    "Paused until " + if (waiting.resetTimeShown) TIME.format(waiting.resetAt!!.atZone(zone)) else day(waiting, now, zone)
                w.resetAt == null -> resetLine(w, now, zone)
                else -> (if (isUsedUp(w)) "Back " else "Resets ") + day(w, now, zone)
            },
            age = "checked " + (if (agedByTimeOfDay(w, now, zone)) TIME else DATE).format(observed),
        )
    }

    /** "Tue 11:00 AM", "Tue" when the screen gave only a day, or "Nov 24" for a week or more ahead. */
    private fun day(w: UsageWindow, now: Instant, zone: ZoneId): String {
        val local = w.resetAt!!.atZone(zone)
        return when {
            Duration.between(now, w.resetAt) >= Duration.ofDays(6) -> DATE.format(local)
            w.resetTimeShown -> DAY_TIME.format(local)
            else -> DAY.format(local)
        }
    }
}
