import Foundation
import Testing
@testable import DemeterCore

private let now = at("2026-07-12T12:00:00Z")

struct DashboardPolicyTests {
    private func window(
        id: String = "w",
        capacity: CapacityState,
        resetIn: TimeInterval? = hours(12),
        observedAgo: TimeInterval = minutes(5),
        duration: TimeInterval? = hours(5)
    ) -> UsageWindow {
        UsageWindow(
            id: id, accountId: "a", label: "L", kind: .session,
            capacity: capacity, resetAt: resetIn.map { now + $0 },
            windowDuration: duration, observedAt: now - observedAgo,
            source: .manual, confirmation: .userEdited
        )
    }

    @Test("a reset the screen gave only by date has not passed until that day is over")
    func aResetTheScreenGaveOnlyByDateHasNotPassedUntilThatDayIsOver() {
        let newYork = timeZone("America/New_York")
        let midnight = at("2026-07-12T04:00:00Z") // the screen said "resets on July 12"
        let muse = window(capacity: .known(remainingPercent: 37), resetIn: nil).with { $0.resetAt = midnight; $0.resetTimeShown = false }
        #expect(!(muse.resetHasPassed(now: now, zone: newYork))) // 8 AM on July 12: it may reset any moment
        #expect(muse.resetHasPassed(now: at("2026-07-13T04:00:01Z"), zone: newYork))
    }

    @Test("freshness ttl follows min-max-quarter rule")
    func freshnessTtlFollowsMinMaxQuarterRule() {
        #expect(FreshnessPolicy.ttl(hours(5)) == minutes(75))
        #expect(FreshnessPolicy.ttl(days(7)) == hours(6))
        #expect(FreshnessPolicy.ttl(hours(1)) == minutes(30))
        #expect(FreshnessPolicy.ttl(nil) == hours(2))
    }

    @Test("evidence axis buckets by ttl multiples")
    func evidenceAxisBucketsByTtlMultiples() {
        func w5h(_ ago: TimeInterval) -> UsageWindow { window(capacity: .known(remainingPercent: 50), observedAgo: ago) }
        #expect(FreshnessPolicy.axis(observedAt: w5h(minutes(60)).observedAt, duration: hours(5), now: now) == .current)
        #expect(FreshnessPolicy.axis(observedAt: w5h(minutes(120)).observedAt, duration: hours(5), now: now) == .aging)
        #expect(FreshnessPolicy.axis(observedAt: w5h(hours(8)).observedAt, duration: hours(5), now: now) == .stale)
    }

    @Test("suggested next picks highest capacity at risk and ignores unknown or exhausted")
    func suggestedNextPicksHighestCapacityAtRiskAndIgnoresUnknownOrExhausted() {
        let urgent = window(id: "urgent", capacity: .known(remainingPercent: 70), resetIn: hours(2))
        let healthy = window(id: "healthy", capacity: .known(remainingPercent: 80), resetIn: days(5))
        let unknown = window(id: "unknown", capacity: .unknown)
        let exhausted = window(id: "gone", capacity: .exhausted)
        #expect(DashboardPolicy.suggestedNext([healthy, urgent, unknown, exhausted], now: now, zone: .gmt)?.id == "urgent")
    }

    @Test("urgency weighs what is left against how soon it resets")
    func urgencyWeighsWhatIsLeftAgainstHowSoonItResets() {
        func score(_ left: Int, _ resetIn: TimeInterval) -> Double {
            DashboardPolicy.capacityAtRisk(window(capacity: .known(remainingPercent: left), resetIn: resetIn, duration: days(7)), now: now, zone: .gmt)
        }
        // More left wins at the same reset; a sooner reset wins at the same amount.
        #expect(score(68, days(3)) > score(34, days(3)))
        #expect(score(50, days(1)) > score(50, days(3)))
        // Smooth: no jump at a day or an hour boundary, and the trade-off goes both ways.
        #expect(abs(score(60, hours(73)) - score(60, hours(71))) <= 0.5)
        #expect(score(90, days(4)) > score(15, hours(12)))
        #expect(score(40, hours(12)) > score(90, days(4)))
    }

    @Test("the daily pace finishes the window by its reset")
    func theDailyPaceFinishesTheWindowByItsReset() {
        func pace(_ left: Int, _ resetIn: TimeInterval) -> Int? { DashboardPolicy.percentPerDay(window(capacity: .known(remainingPercent: left), resetIn: resetIn), now: now, zone: .gmt) }
        #expect(pace(60, days(3)) == 20)
        #expect(pace(2, days(6)) == 1)
        #expect(pace(60, hours(20)) == nil)
        #expect(pace(0, days(3)) == nil)
    }

    @Test("suggested next is nil when nothing stands out")
    func suggestedNextIsNullWhenNothingStandsOut() {
        let quiet = window(capacity: .known(remainingPercent: 10), resetIn: days(6))
        #expect(DashboardPolicy.suggestedNext([quiet], now: now, zone: .gmt) == nil)
    }

    @Test("a date-only reset that is due today is capacity at risk, as its card says")
    func aDateOnlyResetThatIsDueTodayIsCapacityAtRiskAsItsCardSays() {
        let newYork = timeZone("America/New_York")
        // "resets on July 12", read at 8 AM on July 12: the card says "Use it — resets today".
        let muse = window(id: "muse", capacity: .known(remainingPercent: 60), resetIn: nil)
            .with { $0.resetAt = at("2026-07-12T04:00:00Z"); $0.resetTimeShown = false }
        #expect(DashboardPolicy.capacityAtRisk(muse, now: now, zone: newYork) > 0.0)
        #expect(DashboardPolicy.suggestedNext([muse], now: now, zone: newYork)?.id == "muse")
        // Once that day is over, the figure belongs to an ended cycle: nothing is at risk.
        let nextDay = at("2026-07-13T04:00:01Z")
        #expect(DashboardPolicy.capacityAtRisk(muse, now: nextDay, zone: newYork) == 0)
        #expect(DashboardPolicy.suggestedNext([muse], now: nextDay, zone: newYork) == nil)
    }

    @Test("an old reading counts for half")
    func anOldReadingCountsForHalf() {
        let stale = window(id: "stale", capacity: .known(remainingPercent: 90), resetIn: hours(3), observedAgo: hours(10))
        let current = window(id: "current", capacity: .known(remainingPercent: 60), resetIn: hours(3))
        #expect(DashboardPolicy.suggestedNext([stale, current], now: now, zone: .gmt)?.id == "current")
        // Alone, it may still be worth a look; the card shows how old it is.
        #expect(DashboardPolicy.suggestedNext([stale], now: now, zone: .gmt)?.id == "stale")
    }

    @Test("windows whose figure is not this cycle's are never at risk or suggested")
    func windowsWhoseFigureIsNotThisCyclesAreNeverAtRiskOrSuggested() {
        let newYork = timeZone("America/New_York")
        let passedTimed = window(id: "timed", capacity: .known(remainingPercent: 80), resetIn: minutes(-1))
        let passedDateOnly = window(id: "date", capacity: .known(remainingPercent: 80), resetIn: nil)
            .with { $0.resetAt = at("2026-07-11T04:00:00Z"); $0.resetTimeShown = false }
        // A STARTS_ON_USE session after its reset is left as recorded (never projected).
        let startsOnUse = window(id: "session", capacity: .known(remainingPercent: 95), resetIn: hours(-2))
        let projected = window(id: "projected", capacity: .unknown, resetIn: hours(2))
            .with { $0.projection = Projection(lastObservedReset: now - days(7), cyclesAhead: 1, basis: .vendorDocumented) }
        let noReset = window(id: "rolling", capacity: .known(remainingPercent: 90), resetIn: nil)
        let exhausted = window(id: "gone", capacity: .exhausted, resetIn: hours(1))
        let all = [passedTimed, passedDateOnly, startsOnUse, projected, noReset, exhausted]
        for one in all { #expect(DashboardPolicy.capacityAtRisk(one, now: now, zone: newYork) == 0, "\(one.id)") }
        #expect(DashboardPolicy.suggestedNext(all, now: now, zone: newYork) == nil)
    }
}
