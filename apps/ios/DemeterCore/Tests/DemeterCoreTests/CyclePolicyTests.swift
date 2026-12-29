import Foundation
import Testing
@testable import DemeterCore

private let week = days(7)
private let reset = at("2026-11-24T16:00:00Z")
private let observed = reset - days(2)
private let documented = ResetCadence(kind: .fixedAnchor, period: week, basis: .vendorDocumented)
private let learned = ResetCadence(kind: .fixedAnchor, period: week, basis: .learned)
private let startsOnUse = ResetCadence(kind: .startsOnUse, period: hours(5), basis: .vendorDocumented)
private let notObserved = CapacityState.unknown
private let la = timeZone("America/Los_Angeles") // daylight saving ends Sun Nov 1, 2026
private let oct31 = at("2026-10-31T07:00:00Z") // 00:00 PDT
private let nov7 = at("2026-11-07T08:00:00Z") // 00:00 PST

struct CyclePolicyTests {
    private func window(
        _ capacity: CapacityState = .known(remainingPercent: 40),
        resetAt: Date? = reset
    ) -> UsageWindow {
        UsageWindow(
            id: "win1", accountId: "acct1", label: "Weekly", kind: .weekly,
            capacity: capacity, resetAt: resetAt, windowDuration: week, observedAt: observed,
            source: .screenshot, confirmation: .unreviewed
        )
    }

    // MARK: current

    @Test("a reset still ahead is left as observed")
    func aResetStillAheadIsLeftAsObserved() {
        #expect(CyclePolicy.current(window(), documented, now: reset - 1, zone: .gmt) == window())
    }

    @Test("an unknown reset or a cadence that cannot project is left as observed")
    func anUnknownResetOrACadenceThatCannotProjectIsLeftAsObserved() {
        let after = reset + hours(1)
        #expect(CyclePolicy.current(window(resetAt: nil), documented, now: after, zone: .gmt) == window(resetAt: nil))
        let unprojectable = [
            ResetCadence.unknown,
            startsOnUse,
            ResetCadence(kind: .rollingNoReset, period: nil, basis: .vendorDocumented),
            ResetCadence(kind: .fixedAnchor, period: week, basis: .none)
        ]
        for cadence in unprojectable {
            #expect(CyclePolicy.current(window(), cadence, now: after, zone: .gmt) == window(), "\(cadence)")
        }
    }

    @Test("a passed fixed reset rolls to the next cycle without carrying a percentage")
    func aPassedFixedResetRollsToTheNextCycleWithoutCarryingAPercentage() {
        let projected = CyclePolicy.current(window(), documented, now: reset + hours(1), zone: .gmt)
        #expect(projected.resetAt == reset + week)
        #expect(projected.capacity == notObserved)
        #expect(projected.projection == Projection(lastObservedReset: reset, cyclesAhead: 1, basis: .vendorDocumented))
        // Evidence age stays honest: the observation time is the screenshot's, not the projection's.
        #expect(projected.observedAt == observed)
        // Nothing else about the window changes.
        #expect(window().with { $0.resetAt = reset + week; $0.capacity = notObserved; $0.projection = projected.projection } == projected)
    }

    @Test("exhausted capacity is not carried across a reset either")
    func exhaustedCapacityIsNotCarriedAcrossAResetEither() {
        let projected = CyclePolicy.current(window(.exhausted), documented, now: reset + 1, zone: .gmt)
        #expect(projected.capacity == notObserved)
    }

    @Test("the reset instant itself already belongs to the next cycle")
    func theResetInstantItselfAlreadyBelongsToTheNextCycle() {
        let atReset = CyclePolicy.current(window(), documented, now: reset, zone: .gmt)
        #expect(atReset.resetAt == reset + week)
        #expect(atReset.projection!.cyclesAhead == 1)

        #expect(CyclePolicy.current(window(), documented, now: reset + week - 1, zone: .gmt).resetAt == reset + week)

        let atSecond = CyclePolicy.current(window(), documented, now: reset + week, zone: .gmt)
        #expect(atSecond.resetAt == reset + week * 2)
        #expect(atSecond.projection!.cyclesAhead == 2)
    }

    @Test("unobserved cycles roll forward whole periods from the last observed reset")
    func unobservedCyclesRollForwardWholePeriodsFromTheLastObservedReset() {
        let projected = CyclePolicy.current(window(), learned, now: reset + days(20), zone: .gmt)
        #expect(projected.resetAt == reset + days(21))
        #expect(projected.projection == Projection(lastObservedReset: reset, cyclesAhead: 3, basis: .learned))
    }

    @Test("projection stops after eight unobserved cycles")
    func projectionStopsAfterEightUnobservedCycles() {
        let eighth = CyclePolicy.current(window(), documented, now: reset + week * 8 - 1, zone: .gmt)
        #expect(eighth.projection!.cyclesAhead == 8)
        #expect(eighth.resetAt == reset + week * 8)
        // A ninth cycle would be a guess: the stored, passed reset is shown as it was.
        #expect(CyclePolicy.current(window(), documented, now: reset + week * 8, zone: .gmt) == window())
    }

    @Test("window state at a moment is the current cycle")
    func windowStateAtAMomentIsTheCurrentCycle() {
        let state = WindowState(window: window(), cadence: documented)
        let now = reset + days(1)
        #expect(state.at(now, zone: .gmt) == CyclePolicy.current(window(), documented, now: now, zone: .gmt))
        #expect(state.at(now, zone: .gmt).resetAt == reset + week)
        #expect(state.at(reset - 60, zone: .gmt) == window())
        #expect(WindowState(window: window(), cadence: ResetCadence.unknown).at(now, zone: .gmt) == window())
    }

    // MARK: anchorShift

    @Test("a reset that lands on the projected cycle is not a shift")
    func aResetThatLandsOnTheProjectedCycleIsNotAShift() {
        #expect(CyclePolicy.anchorShift(from: reset, documented, to: reset, dateOnly: false, zone: .gmt) == nil)
        #expect(CyclePolicy.anchorShift(from: reset, documented, to: reset + week, dateOnly: false, zone: .gmt) == nil)
        #expect(CyclePolicy.anchorShift(from: reset, documented, to: reset + week * 3, dateOnly: false, zone: .gmt) == nil)
        #expect(CyclePolicy.anchorShift(from: reset, learned, to: reset + week + minutes(10), dateOnly: false, zone: .gmt) == nil)
        #expect(CyclePolicy.anchorShift(from: reset, documented, to: reset + week - minutes(10), dateOnly: false, zone: .gmt) == nil)
    }

    @Test("a reset beyond ten minutes off the projection is a signed shift")
    func aResetBeyondTenMinutesOffTheProjectionIsASignedShift() {
        #expect(CyclePolicy.anchorShift(from: reset, documented, to: reset + week + minutes(11), dateOnly: false, zone: .gmt) == minutes(11))
        #expect(CyclePolicy.anchorShift(from: reset, documented, to: reset + week + hours(2), dateOnly: false, zone: .gmt) == hours(2))
        #expect(CyclePolicy.anchorShift(from: reset, documented, to: reset + days(6), dateOnly: false, zone: .gmt) == days(-1))
        #expect(CyclePolicy.anchorShift(from: reset, documented, to: reset - minutes(11), dateOnly: false, zone: .gmt) == minutes(-11))
    }

    @Test("no shift is reported for a cadence that does not project")
    func noShiftIsReportedForACadenceThatDoesNotProject() {
        #expect(CyclePolicy.anchorShift(from: reset, ResetCadence.unknown, to: reset + hours(3), dateOnly: false, zone: .gmt) == nil)
        #expect(CyclePolicy.anchorShift(from: reset, startsOnUse, to: reset + hours(3), dateOnly: false, zone: .gmt) == nil)
    }

    // MARK: date-only resets: "resets on October 31", stored as that day's local midnight

    private func dateOnly(_ resetAt: Date = oct31) -> UsageWindow { window(resetAt: resetAt).with { $0.resetTimeShown = false } }

    @Test("a date-only reset has passed only once its local day is over")
    func aDateOnlyResetHasPassedOnlyOnceItsLocalDayIsOver() {
        let w = dateOnly()
        let afternoon = at("2026-10-31T20:00:00Z") // 1 PM on the reset day
        #expect(!(w.resetHasPassed(now: afternoon, zone: la)))
        #expect(CyclePolicy.current(w, learned, now: afternoon, zone: la) == w)
        let endOfDay = at("2026-11-01T07:00:00Z")
        #expect(w.resetCertainBy(zone: la) == endOfDay)
        #expect(!(w.resetHasPassed(now: endOfDay - 1, zone: la)))
        #expect(w.resetHasPassed(now: endOfDay, zone: la))
        // A reading with a time is passed at that time, as before.
        #expect(window(resetAt: oct31).resetHasPassed(now: oct31, zone: la))
    }

    @Test("a date-only reset projects by calendar weeks so daylight saving never moves it off midnight")
    func aDateOnlyResetProjectsByCalendarWeeksSoDaylightSavingNeverMovesItOffMidnight() {
        let projected = CyclePolicy.current(dateOnly(), learned, now: at("2026-11-02T12:00:00Z"), zone: la)
        #expect(projected.resetAt == nov7)
        #expect(projected.projection == Projection(lastObservedReset: oct31, cyclesAhead: 1, basis: .learned))
        #expect(!(projected.resetTimeShown))
        // The projected reset day is still the current cycle; the next day rolls on.
        #expect(CyclePolicy.current(dateOnly(), learned, now: at("2026-11-08T07:59:59Z"), zone: la).resetAt == nov7)
        #expect(CyclePolicy.current(dateOnly(), learned, now: at("2026-11-08T08:00:00Z"), zone: la).resetAt == nov7 + week)
        // Eight unobserved cycles at most, as for a timed reset.
        let lastDay = at("2026-12-26T20:00:00Z") // Dec 26 is eight weeks after Oct 31
        #expect(CyclePolicy.current(dateOnly(), learned, now: lastDay, zone: la).projection!.cyclesAhead == 8)
        #expect(CyclePolicy.current(dateOnly(), learned, now: lastDay + days(1), zone: la) == dateOnly())
    }

    @Test("date-only readings a calendar week apart are not a shift across daylight saving")
    func dateOnlyReadingsACalendarWeekApartAreNotAShiftAcrossDaylightSaving() {
        #expect(CyclePolicy.anchorShift(from: oct31, learned, to: nov7, dateOnly: true, zone: la) == nil)
        #expect(CyclePolicy.anchorShift(from: oct31, learned, to: nov7 + days(1), dateOnly: true, zone: la) == days(1))
        // Readings that showed a time keep exact arithmetic: there the hour is real.
        #expect(CyclePolicy.anchorShift(from: oct31, learned, to: nov7, dateOnly: false, zone: la) == hours(1))
    }
}
