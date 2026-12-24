package com.demeter.app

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

    private fun describe(w: UsageWindow?, waiting: UsageWindow? = null) = UsageWidget.describe(w, waiting, now, la)

    @Test
    fun aDateOnlyResetShowsTheDayWithoutAClockTime() {
        // Muse gave only "October 31", stored as local midnight: the widget must not say 12:00 AM.
        val museReset = Instant.parse("2026-10-31T07:00:00Z")
        assertEquals("Resets Sat", describe(window("a", resetAt = museReset).copy(resetTimeShown = false)).reset)

        val farOff = Instant.parse("2026-11-12T08:00:00Z") // Nov 12 midnight PST
        assertEquals("Resets Nov 12", describe(window("a", resetAt = farOff).copy(resetTimeShown = false)).reset)
    }

    @Test
    fun aResetWithATimeKeepsIt() {
        val thu = Instant.parse("2026-10-29T18:00:00Z") // Thu Oct 29, 11:00 AM PDT
        assertEquals("Resets Thu 11:00 AM", describe(window("a", resetAt = thu)).reset)
    }

    @Test
    fun theEvidenceAgeIsItsOwnLineUnderTheValue() {
        val observed = Instant.parse("2026-10-27T16:14:00Z") // 9:14 AM PDT
        val row = describe(window("a", observedAt = observed))
        assertEquals("42% left", row.value)
        assertEquals("checked 9:14 AM", row.age)
        assertFalse(row.reset, "checked" in row.reset)

        val lastWeek = describe(window("a", observedAt = now.minus(Duration.ofDays(7))))
        assertEquals("checked Oct 20", lastWeek.age)
    }

    @Test
    fun aPassedResetNeverShowsLastCyclesFigure() {
        val row = describe(window("a", resetAt = now.minus(Duration.ofHours(2))))
        assertEquals(UsageWidget.RowText("—", "Needs a new number", ""), row)
    }

    @Test
    fun anExpiredLimitNeverHidesOneThatIsStillAhead() {
        // The owner's Gemini card: the app's weekly limit expired in August, Antigravity's is live.
        val expired = window("g", resetAt = now.minus(Duration.ofDays(70))).copy(id = "app", label = "Weekly limit")
        val live = window("g", resetAt = null).copy(id = "anti", label = "Antigravity weekly")
        assertEquals("anti", com.demeter.app.ui.screens.leadWindow(listOf(expired, live), now, la)?.id)
        assertEquals("app", com.demeter.app.ui.screens.leadWindow(listOf(expired), now, la)?.id)
        assertEquals("Starts when you first use it", describe(live).reset)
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
        val row = describe(projected)
        assertEquals(UsageWidget.RowText("—", "Needs a new number", ""), row)
        assertEquals(UsageWidget.RowText("—", "No numbers yet", ""), describe(null))
    }

    @Test
    fun aUsedUpLimitSaysWhenItIsBack() {
        val thu = Instant.parse("2026-10-29T18:00:00Z") // Thu Oct 29, 11:00 AM PDT
        val usedUp = describe(window("a", CapacityState.Exhausted, resetAt = thu))
        assertEquals("Used up" to "Back Thu 11:00 AM", usedUp.value to usedUp.reset)

        // Plenty left this week, but nothing can be used until the 5-hour limit is back.
        val fiveHour = window("a", CapacityState.Exhausted, resetAt = now.plus(Duration.ofMinutes(91)))
            .copy(id = "s", kind = WindowKind.SESSION)
        val paused = describe(window("a"), waiting = fiveHour)
        assertEquals("42% left" to "Paused until 1:31 PM", paused.value to paused.reset)
        // Typed in as "tomorrow": the day, never a made-up midnight.
        val byDate = fiveHour.copy(resetAt = Instant.parse("2026-10-28T07:00:00Z"), resetTimeShown = false)
        assertEquals("Paused until Wed", describe(window("a"), waiting = byDate).reset)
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

    private fun fit(heightDp: Int, fontScale: Float = 1f, accounts: Int = 15, widthDp: Int = 380) =
        UsageWidget.fit(widthDp, heightDp, fontScale, accounts)

    @Test
    fun rowsFitTheWidgetsHeight() {
        // Two cells (the default, and the smallest allowed): one full row.
        assertEquals(UsageWidget.Fit(1, compact = false, logo = true), fit(110, accounts = 5))
        assertEquals(UsageWidget.Fit(1, compact = false, logo = true), fit(110, accounts = 1))
        // Taller: as many as fit, fewer when the text is larger.
        assertEquals(4, fit(250).rows)
        assertEquals(3, fit(250, fontScale = 1.3f).rows)
        assertEquals(3, fit(250, accounts = 3).rows)
        assertEquals(0, fit(250, accounts = 0).rows)
    }

    @Test
    fun aNarrowWidgetGivesUpTheLogoBeforeTheResetTime() {
        assertEquals(UsageWidget.Fit(4, compact = false, logo = true), fit(250, widthDp = 300))
        assertEquals(UsageWidget.Fit(4, compact = false, logo = false), fit(250, widthDp = 260))
        // Narrower, or in larger text, the reset takes two lines, so fewer rows fit.
        assertEquals(UsageWidget.Fit(3, compact = false, logo = false), fit(250, widthDp = 220))
        assertEquals(UsageWidget.Fit(2, compact = false, logo = false), fit(250, fontScale = 1.3f, widthDp = 300))
    }

    @Test
    fun aShortWidgetAtLargeTextNeverCutsAFiguresAge() {
        // At 1.3x a full row still fits 110dp once "+N more" no longer needs a line of its own.
        assertEquals(UsageWidget.Fit(1, compact = false, logo = true), fit(110, fontScale = 1.3f, accounts = 3))
        // Above that the reset may take two lines, so rows are taller: one in the usual 220dp.
        assertEquals(UsageWidget.Fit(1, compact = false, logo = false), fit(220, fontScale = 2f, accounts = 3))
        // At 1.8x and 2x a two-line row (figure over its age) would be cut at the age: the top
        // account gets a one-line row instead.
        assertEquals(UsageWidget.Fit(1, compact = true, logo = false), fit(110, fontScale = 1.8f, accounts = 3))
        assertEquals(UsageWidget.Fit(1, compact = true, logo = false), fit(117, fontScale = 2f, accounts = 1))
        assertEquals(0, fit(110, fontScale = 2f, accounts = 0).rows)
    }

    @Test
    fun aOneLineRowPutsTheAgeBeforeTheFigure() {
        // A line too narrow for both drops the figure (kept in one piece), never its age.
        val row = UsageWidget.RowText("42% left", "Resets Thu 11:00 AM", "checked 9:14 AM")
        assertEquals("checked 9:14 AM · 42%\u00A0left", UsageWidget.compactText(row))
        assertEquals("—", UsageWidget.compactText(UsageWidget.RowText("—", "No reset time yet", "")))
    }

    @Test
    fun eachOrientationGetsTheRowsItsOwnHeightHolds() {
        // A 4x2 widget on a typical phone: 117dp tall in landscape (the reported minimum),
        // 220dp in portrait (the reported maximum). Portrait must not be held to landscape's rows.
        val sizes = UsageWidget.heights(minHeightDp = 117, maxHeightDp = 220)
        assertEquals(117, sizes.landscapeDp)
        assertEquals(220, sizes.portraitDp)
        assertEquals(1, fit(sizes.landscapeDp, accounts = 2).rows)
        assertEquals(2, fit(sizes.portraitDp, accounts = 2).rows)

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
        // "checked 11:00 AM" is true only today: after midnight it would date yesterday's figure
        // as today's, so the widget redraws then even with no reset due.
        val readToday = window("a") // read at 11:00 AM today, resets in 3 days
        assertEquals("checked 11:00 AM", describe(readToday).age)
        assertEquals(
            Instant.parse("2026-10-28T07:00:00Z"), // Wed Oct 28, 00:00 PDT
            UsageWidget.nextRedraw(listOf(readToday), now, la),
        )
        // A limit rolled forward to its new cycle shows no age, so midnight changes nothing.
        val projected = readToday.copy(projection = Projection(now.minus(Duration.ofDays(1)), 1, CadenceBasis.VENDOR_DOCUMENTED))
        assertEquals(readToday.resetAt, UsageWidget.nextRedraw(listOf(projected), now, la))
    }
}
