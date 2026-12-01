package com.demeter.app.platform.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import com.demeter.app.DemeterApp
import com.demeter.app.MainActivity
import com.demeter.app.R
import com.demeter.app.ui.screens.headlineWindow
import com.demeter.domain.model.CapacityState
import com.demeter.domain.model.MonitoredAccount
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
}

/**
 * Home-screen summary: one row per account with what remains and when it resets. Every time
 * on it is absolute ("Resets Tue 11:00 AM", "as of 9:14 AM"), so the widget stays true
 * between refreshes instead of showing a countdown that silently goes stale.
 */
object UsageWidget {

    private val ROWS = listOf(
        Row(R.id.w_row1, R.id.w_name1, R.id.w_value1, R.id.w_detail1),
        Row(R.id.w_row2, R.id.w_name2, R.id.w_value2, R.id.w_detail2),
        Row(R.id.w_row3, R.id.w_name3, R.id.w_value3, R.id.w_detail3),
        Row(R.id.w_row4, R.id.w_name4, R.id.w_value4, R.id.w_detail4),
    )

    private data class Row(val row: Int, val name: Int, val value: Int, val detail: Int)

    private val TIME = DateTimeFormatter.ofPattern("h:mm a")
    private val DAY_TIME = DateTimeFormatter.ofPattern("EEE h:mm a")
    private val DATE = DateTimeFormatter.ofPattern("MMM d")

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
        val accounts = repo.accounts().first()
        val windows = repo.windowStatesOnce().map { it.at(now) }.groupBy { it.accountId }

        val views = RemoteViews(app.packageName, R.layout.widget_usage)
        views.setViewVisibility(R.id.w_empty, if (accounts.isEmpty()) View.VISIBLE else View.GONE)
        ROWS.forEachIndexed { i, row ->
            val account = accounts.getOrNull(i)
            if (account == null) {
                views.setViewVisibility(row.row, View.GONE)
                return@forEachIndexed
            }
            val (value, detail) = describe(account, headlineWindow(windows[account.id].orEmpty()), now, zone)
            views.setViewVisibility(row.row, View.VISIBLE)
            views.setTextViewText(row.name, account.nickname)
            views.setTextViewText(row.value, value)
            views.setTextViewText(row.detail, detail)
        }
        val open = PendingIntent.getActivity(
            app,
            0,
            Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        views.setOnClickPendingIntent(R.id.w_root, open)
        manager.updateAppWidget(ids, views)
    }

    private fun describe(account: MonitoredAccount, w: UsageWindow?, now: Instant, zone: ZoneId): Pair<String, String> {
        if (w == null) return "—" to "${account.provider.displayLabel} · no usage recorded yet"
        val reset = w.resetAt
        val resetPassed = reset != null && !reset.isAfter(now)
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
            Duration.between(now, reset) < Duration.ofDays(6) -> "Resets ${DAY_TIME.format(reset.atZone(zone))}"
            else -> "Resets ${DATE.format(reset.atZone(zone))}"
        }
        val agePart = if (w.projection != null) {
            "projected"
        } else {
            val observed = w.observedAt.atZone(zone)
            val sameDay = observed.toLocalDate() == now.atZone(zone).toLocalDate()
            "as of " + if (sameDay) TIME.format(observed) else DATE.format(observed)
        }
        return value to "$resetPart · $agePart"
    }
}
