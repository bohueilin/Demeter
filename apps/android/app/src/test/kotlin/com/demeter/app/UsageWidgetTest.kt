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
        assertEquals("Reset", row.value)
        assertEquals("Reset passed · check usage", row.reset)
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
            UsageWidget.byNeed(accounts, windows, now).map { it.id },
        )
    }

    @Test
    fun rowsFitTheWidgetsHeight() {
        // Two cells (the default, and the smallest allowed): one row, with room for "+N more".
        assertEquals(1, UsageWidget.rowsThatFit(heightDp = 110, fontScale = 1f, accounts = 5))
        assertEquals(1, UsageWidget.rowsThatFit(heightDp = 110, fontScale = 1f, accounts = 1))
        // Taller: as many as fit, fewer when the text is larger.
        assertEquals(4, UsageWidget.rowsThatFit(heightDp = 250, fontScale = 1f, accounts = 15))
        assertEquals(3, UsageWidget.rowsThatFit(heightDp = 250, fontScale = 1.3f, accounts = 15))
        // Everything fits: no "+N more" line to leave room for.
        assertEquals(3, UsageWidget.rowsThatFit(heightDp = 250, fontScale = 1f, accounts = 3))
        assertEquals(0, UsageWidget.rowsThatFit(heightDp = 250, fontScale = 1f, accounts = 0))
    }

    @Test
    fun eachOrientationGetsTheRowsItsOwnHeightHolds() {
        // A 4x2 widget on a typical phone: 117dp tall in landscape (the reported minimum),
        // 220dp in portrait (the reported maximum). Portrait must not be held to landscape's rows.
        val sizes = UsageWidget.heights(minHeightDp = 117, maxHeightDp = 220)
        assertEquals(117, sizes.landscapeDp)
        assertEquals(220, sizes.portraitDp)
        assertEquals(1, UsageWidget.rowsThatFit(sizes.landscapeDp, fontScale = 1f, accounts = 2))
        assertEquals(2, UsageWidget.rowsThatFit(sizes.portraitDp, fontScale = 1f, accounts = 2))

        // No size reported yet: the declared minimum for both.
        assertEquals(UsageWidget.Heights(110, 110), UsageWidget.heights(0, 0))
        assertEquals(UsageWidget.Heights(117, 117), UsageWidget.heights(117, 0))
    }

    @Test
    fun hiddenAccountsAreCounted() {
        assertEquals("+2 more in Demeter", UsageWidget.moreLabel(2))
    }
}
