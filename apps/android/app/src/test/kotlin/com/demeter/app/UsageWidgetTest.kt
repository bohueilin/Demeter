package com.demeter.app

import com.demeter.app.platform.TimeFormat
import com.demeter.app.platform.widget.UsageWidget
import com.demeter.domain.model.CadenceBasis
import com.demeter.domain.model.CapacityState
import com.demeter.domain.model.ConfirmationState
import com.demeter.domain.model.MonitoredAccount
import com.demeter.domain.model.Projection
import com.demeter.domain.model.Provider
import com.demeter.domain.model.SourceType
import com.demeter.domain.model.UsageWindow
import com.demeter.domain.model.WindowKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

class UsageWidgetTest {

    private val la = ZoneId.of("America/Los_Angeles")
    private val now = Instant.parse("2026-10-27T19:00:00Z") // Tue Oct 27, 12:00 PDT

    private fun account(id: String) = MonitoredAccount(id, Provider.ANTHROPIC, "Acct $id", Instant.EPOCH)

    private fun window(
        accountId: String,
        capacity: CapacityState = CapacityState.Known(42),
        resetAt: Instant? = now.plus(Duration.ofDays(3)),
        observedAt: Instant = now.minus(Duration.ofHours(1)),
        projection: Projection? = null,
    ) = UsageWindow(
        id = "w-$accountId",
        accountId = accountId,
        label = "All models",
        kind = WindowKind.WEEKLY,
        capacity = capacity,
        resetAt = resetAt,
        windowDuration = null,
        observedAt = observedAt,
        source = SourceType.SCREENSHOT,
        confirmation = ConfirmationState.UNREVIEWED,
        projection = projection,
    )

    // --- What a row says ---

    @Test
    fun aDateOnlyResetShowsTheDayWithoutAClockTime() {
        // Muse gave only "October 31", stored as local midnight: the widget must not say 12:00 AM.
        val museReset = Instant.parse("2026-10-31T07:00:00Z")
        assertEquals("Resets Sat", UsageWidget.describe(account("a"), window("a", resetAt = museReset), now, la).reset)

        val farOff = Instant.parse("2026-11-12T08:00:00Z") // Nov 12 midnight PST
        assertEquals("Resets Nov 12", UsageWidget.describe(account("a"), window("a", resetAt = farOff), now, la).reset)
    }

    @Test
    fun aDateOnlyResetFollowsTheAppsRule() {
        // TimeFormat.resetLabel treats any reset within midnight's minute as date-only; the
        // widget must not show "12:00 AM" for the same reset the app shows as a bare date.
        val justAfterMidnight = Instant.parse("2026-10-31T07:00:30Z") // Sat Oct 31, 00:00:30 PDT
        assertFalse(TimeFormat.resetLabel(justAfterMidnight, la).contains(":"))
        assertEquals("Resets Sat", UsageWidget.describe(account("a"), window("a", resetAt = justAfterMidnight), now, la).reset)
    }

    @Test
    fun aResetWithATimeKeepsIt() {
        val thu = Instant.parse("2026-10-29T18:00:00Z") // Thu Oct 29, 11:00 AM PDT
        assertEquals("Resets Thu 11:00 AM", UsageWidget.describe(account("a"), window("a", resetAt = thu), now, la).reset)
    }

    @Test
    fun theEvidenceAgeIsItsOwnLineUnderTheValue() {
        val observed = Instant.parse("2026-10-27T16:14:00Z") // 9:14 AM PDT
        val row = UsageWidget.describe(account("a"), window("a", observedAt = observed), now, la)
        assertEquals("42% left", row.value)
        assertEquals("as of 9:14 AM", row.age)
        assertFalse(row.reset, "as of" in row.reset)

        val lastWeek = UsageWidget.describe(account("a"), window("a", observedAt = now.minus(Duration.ofDays(7))), now, la)
        assertEquals("as of Oct 20", lastWeek.age)
    }

    @Test
    fun aPassedResetNeverShowsLastCyclesFigure() {
        val row = UsageWidget.describe(account("a"), window("a", resetAt = now.minus(Duration.ofHours(2))), now, la)
        assertEquals(UsageWidget.RowText("—", "Needs a new reading", ""), row)
    }

    @Test
    fun anExpiredLimitNeverHidesOneThatIsStillAhead() {
        // The owner's Gemini card: the app's weekly limit expired in August, Antigravity's is live.
        val expired = window("g", resetAt = now.minus(Duration.ofDays(70))).copy(id = "app", label = "Weekly limit")
        val live = window("g", resetAt = null).copy(id = "anti", label = "Antigravity weekly")
        assertEquals("anti", com.demeter.app.ui.screens.leadWindow(listOf(expired, live), now, la)?.id)
        assertEquals("app", com.demeter.app.ui.screens.leadWindow(listOf(expired), now, la)?.id)
        assertEquals("Reset is set when you first use it", UsageWidget.describe(account("g"), live, now, la).reset)
    }

    @Test
    fun onlyLimitsThatComeRoundAgainWaitForAReading() {
        val weekly = window("a", resetAt = now.minus(Duration.ofDays(1)))
        val oneTime = weekly.copy(id = "once", label = "Full reset · Nov 6", kind = WindowKind.CUSTOM)
        val ahead = window("a").copy(id = "ahead")
        val all = listOf(weekly, oneTime, ahead)
        assertEquals(listOf("ahead"), com.demeter.app.ui.screens.upcoming(all, now, la).map { it.id })
        assertEquals(listOf(weekly.id), com.demeter.app.ui.screens.awaitingReading(all, now, la).map { it.id })
    }

    @Test
    fun perplexityAlwaysComesLast() {
        val pplx = MonitoredAccount("pplx", Provider.PERPLEXITY, "Perplexity", Instant.EPOCH)
        val windows = mapOf(
            "pplx" to listOf(window("pplx", CapacityState.Known(99), resetAt = now.plus(Duration.ofHours(2)))),
            "used" to listOf(window("used", CapacityState.Exhausted)),
        )
        val order = com.demeter.app.ui.screens.byUrgency(listOf(pplx, account("used"), account("empty")), windows, now, la)
        assertEquals(listOf("used", "empty", "pplx"), order.map { it.id })
    }

    @Test
    fun cardsAreOrderedByWhatToUseNext() {
        val windows = mapOf(
            "expired" to listOf(window("expired", resetAt = now.minus(Duration.ofDays(1)))),
            "later" to listOf(window("later", resetAt = now.plus(Duration.ofDays(6)))),
            "soon" to listOf(window("soon", resetAt = now.plus(Duration.ofDays(3)))),
            // Same reset as "soon" with more left: more to lose.
            "most" to listOf(window("most", CapacityState.Known(90), resetAt = now.plus(Duration.ofDays(3)))),
            "usedUp" to listOf(window("usedUp", CapacityState.Exhausted, resetAt = now.plus(Duration.ofDays(1)))),
        )
        val order = com.demeter.app.ui.screens.byUrgency(listOf("empty", "expired", "usedUp", "later", "soon", "most").map(::account), windows, now, la)
        assertEquals(listOf("most", "soon", "later", "usedUp", "expired", "empty"), order.map { it.id })
    }

    @Test
    fun aProjectedCycleShowsNoPercentage() {
        val projected = window(
            "a",
            capacity = CapacityState.UnknownLimit("not observed this cycle"),
            projection = Projection(now.minus(Duration.ofDays(1)), 1, CadenceBasis.VENDOR_DOCUMENTED),
        )
        val row = UsageWidget.describe(account("a"), projected, now, la)
        assertEquals("New cycle", row.value)
        assertEquals("projected", row.age)
    }

    // --- Which accounts get a row ---

    @Test
    fun liveFiguresComeBeforeAccountsThatNeedACheck() {
        val windows = mapOf(
            "healthy" to listOf(window("healthy", CapacityState.Known(80), resetAt = now.plus(Duration.ofDays(5)))),
            "usedUp" to listOf(window("usedUp", CapacityState.Exhausted)),
            "urgent" to listOf(window("urgent", CapacityState.Known(50), resetAt = now.plus(Duration.ofHours(3)))),
            "passed" to listOf(window("passed", resetAt = now.minus(Duration.ofHours(1)))),
            "soon" to listOf(window("soon", CapacityState.Known(30), resetAt = now.plus(Duration.ofHours(20)))),
        )
        val accounts = listOf("healthy", "usedUp", "nothing", "urgent", "passed", "soon").map(::account)
        assertEquals(
            // At risk first, then live figures, then accounts Demeter can't vouch for right now.
            listOf("urgent", "soon", "healthy", "usedUp", "passed", "nothing"),
            com.demeter.app.ui.screens.byUrgency(accounts, windows, now, la).map { it.id },
        )
    }

    @Test
    fun rowsFitTheWidgetsHeight() {
        // Two cells (the default, and the smallest allowed): one full row.
        assertEquals(UsageWidget.Fit(1, compact = false), UsageWidget.fit(heightDp = 110, fontScale = 1f, accounts = 5))
        assertEquals(UsageWidget.Fit(1, compact = false), UsageWidget.fit(heightDp = 110, fontScale = 1f, accounts = 1))
        // Taller: as many as fit, fewer when the text is larger.
        assertEquals(4, UsageWidget.fit(heightDp = 250, fontScale = 1f, accounts = 15).rows)
        assertEquals(3, UsageWidget.fit(heightDp = 250, fontScale = 1.3f, accounts = 15).rows)
        assertEquals(3, UsageWidget.fit(heightDp = 250, fontScale = 1f, accounts = 3).rows)
        assertEquals(0, UsageWidget.fit(heightDp = 250, fontScale = 1f, accounts = 0).rows)
    }

    @Test
    fun aShortWidgetAtLargeTextNeverCutsAFiguresAge() {
        // At 1.3x a full row still fits 110dp once "+N more" no longer needs a line of its own.
        assertEquals(UsageWidget.Fit(1, compact = false), UsageWidget.fit(heightDp = 110, fontScale = 1.3f, accounts = 3))
        // At 1.8x and 2x a two-line row (figure over its age) would be cut at the age: the top
        // account gets a one-line row instead.
        assertEquals(UsageWidget.Fit(1, compact = true), UsageWidget.fit(heightDp = 110, fontScale = 1.8f, accounts = 3))
        assertEquals(UsageWidget.Fit(1, compact = true), UsageWidget.fit(heightDp = 117, fontScale = 2f, accounts = 1))
        assertEquals(UsageWidget.Fit(0, compact = false), UsageWidget.fit(heightDp = 110, fontScale = 2f, accounts = 0))
    }

    @Test
    fun aOneLineRowPutsTheAgeBeforeTheFigure() {
        // A line too narrow for both drops the figure (kept in one piece), never its age.
        val row = UsageWidget.RowText("42% left", "Resets Thu 11:00 AM", "as of 9:14 AM")
        assertEquals("as of 9:14 AM · 42%\u00A0left", UsageWidget.compactText(row))
        assertEquals("—", UsageWidget.compactText(UsageWidget.RowText("—", "No reset time", "")))
    }

    @Test
    fun eachOrientationGetsTheRowsItsOwnHeightHolds() {
        // A 4x2 widget on a typical phone: 117dp tall in landscape (the reported minimum),
        // 220dp in portrait (the reported maximum). Portrait must not be held to landscape's rows.
        val sizes = UsageWidget.heights(minHeightDp = 117, maxHeightDp = 220)
        assertEquals(117, sizes.landscapeDp)
        assertEquals(220, sizes.portraitDp)
        assertEquals(1, UsageWidget.fit(sizes.landscapeDp, fontScale = 1f, accounts = 2).rows)
        assertEquals(2, UsageWidget.fit(sizes.portraitDp, fontScale = 1f, accounts = 2).rows)

        // No size reported yet: the declared minimum for both.
        assertEquals(UsageWidget.Heights(110, 110), UsageWidget.heights(0, 0))
        assertEquals(UsageWidget.Heights(117, 117), UsageWidget.heights(117, 0))
    }

    @Test
    fun hiddenAccountsAreCountedOnTheTitleLine() {
        assertEquals("+2 more", UsageWidget.moreLabel(2))
    }

    // --- When the widget redraws on its own ---

    @Test
    fun theWidgetRedrawsWhenTheNextFigureStopsBeingCurrent() {
        // Read yesterday, so each age is already a date and only the resets matter here.
        val yesterday = now.minus(Duration.ofDays(1))
        val exact = window("a", resetAt = Instant.parse("2026-10-29T18:00:00Z"), observedAt = yesterday) // Thu 11:00 AM PDT
        // A date-only Wed Oct 28 reset is only surely over when that day ends.
        val dateOnly = window("b", resetAt = Instant.parse("2026-10-28T07:00:00Z"), observedAt = yesterday)
            .copy(resetTimeShown = false)
        val passed = window("c", resetAt = now.minus(Duration.ofHours(1)), observedAt = yesterday)
        val noReset = window("d", resetAt = null, observedAt = yesterday)
        assertEquals(
            Instant.parse("2026-10-29T07:00:00Z"), // Thu Oct 29, 00:00 PDT
            UsageWidget.nextRedraw(listOf(exact, dateOnly, passed, noReset, null), now, la),
        )
        assertEquals(exact.resetAt, UsageWidget.nextRedraw(listOf(exact, passed), now, la))
        // Nothing ahead to wait for: no alarm.
        assertEquals(null, UsageWidget.nextRedraw(listOf(passed, noReset), now, la))
    }

    @Test
    fun anAgeGivenAsATimeOfDayBecomesADateAtMidnight() {
        // "as of 11:00 AM" is true only today: after midnight it would date yesterday's figure
        // as today's, so the widget redraws then even with no reset due.
        val readToday = window("a") // read at 11:00 AM today, resets in 3 days
        assertEquals("as of 11:00 AM", UsageWidget.describe(account("a"), readToday, now, la).age)
        assertEquals(
            Instant.parse("2026-10-28T07:00:00Z"), // Wed Oct 28, 00:00 PDT
            UsageWidget.nextRedraw(listOf(readToday), now, la),
        )
        // A projected cycle's age is "projected", which midnight doesn't change.
        val projected = readToday.copy(projection = Projection(now.minus(Duration.ofDays(1)), 1, CadenceBasis.VENDOR_DOCUMENTED))
        assertEquals(readToday.resetAt, UsageWidget.nextRedraw(listOf(projected), now, la))
    }
}
