import Foundation
import Testing
@testable import DemeterCore

private let zone = timeZone("America/New_York")
private let now = at("2026-07-12T12:00:00Z")
private let week = days(7)
private let claudeWeekly = ResetCadence(kind: .fixedAnchor, period: week, basis: .vendorDocumented)
private let la = timeZone("America/Los_Angeles") // daylight saving ends Sun Nov 1, 2026
private let oct31 = at("2026-10-31T07:00:00Z") // 00:00 PDT, the earliest it can mean
private let endOfOct31 = at("2026-11-01T07:00:00Z")
private let defaultLeads = [24 * 60, ReminderRule.atReset]

struct ReminderPolicyTests {
    private func rule(
        leads: [Int] = [240, 60],
        policy: EvidencePolicy = .lastKnown,
        remindWhenUnknown: Bool = false,
        threshold: Int = 10,
        quietStart: Int? = nil,
        quietEnd: Int? = nil,
        enabled: Bool = true
    ) -> ReminderRule {
        ReminderRule(
            id: "rule1", accountId: "acct1", windowId: "win1",
            leadMinutes: leads, evidencePolicy: policy,
            remindWhenUnknown: remindWhenUnknown, minRemainingPercent: threshold,
            quietStartMinuteOfDay: quietStart, quietEndMinuteOfDay: quietEnd,
            enabled: enabled
        )
    }

    private func window(
        capacity: CapacityState = .known(remainingPercent: 60),
        resetAt: Date? = now + hours(8),
        observedAt: Date = now - minutes(10),
        duration: TimeInterval? = hours(5)
    ) -> UsageWindow {
        UsageWindow(
            id: "win1", accountId: "acct1", label: "Session",
            kind: .session, capacity: capacity, resetAt: resetAt,
            windowDuration: duration, observedAt: observedAt,
            source: .manual, confirmation: .userEdited
        )
    }

    @Test("desired triggers created for each future lead time with deterministic ids")
    func desiredTriggersCreatedForEachFutureLeadTimeWithDeterministicIds() {
        let triggers = ReminderPolicy.desiredTriggers(rule(), window(), ResetCadence.unknown, now: now, zone: zone)
        #expect(triggers.count == 2)
        let resetEpoch = window().resetAt!.epochSecond
        #expect(triggers[0].logicalId == "demeter:acct1:win1:\(resetEpoch):240")
        #expect(triggers[0].triggerAt == window().resetAt! - minutes(240))
    }

    @Test("past lead times are skipped")
    func pastLeadTimesAreSkipped() {
        // reset in 2h: the 4h lead is already in the past, only the 1h lead remains
        let w = window(resetAt: now + hours(2))
        let triggers = ReminderPolicy.desiredTriggers(rule(), w, ResetCadence.unknown, now: now, zone: zone)
        #expect(triggers.map { $0.leadMinutes } == [60])
    }

    @Test("no triggers when reset unknown or rule disabled")
    func noTriggersWhenResetUnknownOrRuleDisabled() {
        #expect(ReminderPolicy.desiredTriggers(rule(), window(resetAt: nil), ResetCadence.unknown, now: now, zone: zone).isEmpty)
        #expect(ReminderPolicy.desiredTriggers(rule(enabled: false), window(), ResetCadence.unknown, now: now, zone: zone).isEmpty)
    }

    @Test("moved reset time changes logical ids")
    func movedResetTimeChangesLogicalIds() {
        let w1 = window()
        let w2 = window(resetAt: now + hours(9))
        let ids1 = ReminderPolicy.desiredTriggers(rule(), w1, ResetCadence.unknown, now: now, zone: zone).map { $0.logicalId }
        let ids2 = ReminderPolicy.desiredTriggers(rule(), w2, ResetCadence.unknown, now: now, zone: zone).map { $0.logicalId }
        #expect(Set(ids1).isDisjoint(with: ids2))
    }

    @Test("quiet hours shift trigger to quiet end but never past the floor")
    func quietHoursShiftTriggerToQuietEndButNeverPastTheFloor() {
        // Trigger would land 03:00 local; quiet hours 22:00-07:00; reset 07:30 local.
        // Quiet end (07:00) is within floor (reset-15m = 07:15), so shift to 07:00.
        let resetLocal = at("2026-07-13T11:30:00Z") // 07:30 EDT
        let w = window(resetAt: resetLocal)
        let r = rule(leads: [270], quietStart: 22 * 60, quietEnd: 7 * 60) // 4.5h lead → 03:00 EDT
        let triggers = ReminderPolicy.desiredTriggers(r, w, ResetCadence.unknown, now: now, zone: zone)
        #expect(triggers.count == 1)
        #expect(triggers[0].triggerAt == at("2026-07-13T11:00:00Z")) // 07:00 EDT
        #expect(triggers[0].shiftedFrom == at("2026-07-13T07:00:00Z")) // 03:00 EDT
    }

    @Test("delivery with current evidence is an allowance reminder")
    func deliveryWithCurrentEvidenceIsAnAllowanceReminder() throws {
        let d = ReminderPolicy.evaluate(rule(), window(), ResetCadence.unknown, expectedResetAt: window().resetAt!, leadMinutes: 60, now: now, zone: .gmt)
        let deliver = try #require(delivery(d))
        #expect(deliver.intent == .allowance(left: 60))
    }

    @Test("delivery with stale evidence downgrades to check-usage under last-known policy")
    func deliveryWithStaleEvidenceDowngradesToCheckUsageUnderLastKnownPolicy() throws {
        let stale = window(observedAt: now - hours(20))
        let d = ReminderPolicy.evaluate(rule(), stale, ResetCadence.unknown, expectedResetAt: stale.resetAt!, leadMinutes: 60, now: now, zone: .gmt)
        let deliver = try #require(delivery(d))
        #expect(deliver.intent == .checkUsage(left: 60))
    }

    @Test("delivery with stale evidence suppresses under current-only policy")
    func deliveryWithStaleEvidenceSuppressesUnderCurrentOnlyPolicy() {
        let stale = window(observedAt: now - hours(20))
        let d = ReminderPolicy.evaluate(rule(policy: .currentOnly), stale, ResetCadence.unknown, expectedResetAt: stale.resetAt!, leadMinutes: 60, now: now, zone: .gmt)
        #expect(suppressReason(d) == "evidence_too_old")
    }

    @Test("exhausted and below-threshold suppress")
    func exhaustedAndBelowThresholdSuppress() {
        let exhausted = window(capacity: .exhausted)
        #expect(suppressReason(ReminderPolicy.evaluate(rule(), exhausted, ResetCadence.unknown, expectedResetAt: exhausted.resetAt!, leadMinutes: 60, now: now, zone: .gmt)) == "exhausted")
        let low = window(capacity: .known(remainingPercent: 5))
        #expect(suppressReason(ReminderPolicy.evaluate(rule(), low, ResetCadence.unknown, expectedResetAt: low.resetAt!, leadMinutes: 60, now: now, zone: .gmt)) == "below_threshold")
    }

    @Test("unknown remaining respects the explicit opt-in")
    func unknownRemainingRespectsTheExplicitOptIn() throws {
        let unknown = window(capacity: .unknown)
        let suppressed = ReminderPolicy.evaluate(rule(), unknown, ResetCadence.unknown, expectedResetAt: unknown.resetAt!, leadMinutes: 60, now: now, zone: .gmt)
        #expect(suppressReason(suppressed) == "remaining_unknown")

        let opted = ReminderPolicy.evaluate(rule(remindWhenUnknown: true), unknown, ResetCadence.unknown, expectedResetAt: unknown.resetAt!, leadMinutes: 60, now: now, zone: .gmt)
        let deliver = try #require(delivery(opted))
        #expect(deliver.intent == .checkUsage(left: nil))
    }

    @Test("changed or passed reset suppresses at delivery")
    func changedOrPassedResetSuppressesAtDelivery() {
        let w = window()
        let changed = ReminderPolicy.evaluate(rule(), w, ResetCadence.unknown, expectedResetAt: w.resetAt! + 600, leadMinutes: 60, now: now, zone: .gmt)
        #expect(suppressReason(changed) == "reset_changed")

        let passed = window(resetAt: now - 60)
        let d = ReminderPolicy.evaluate(rule(), passed, ResetCadence.unknown, expectedResetAt: passed.resetAt!, leadMinutes: 60, now: now, zone: .gmt)
        #expect(suppressReason(d) == "reset_passed")
    }

    // MARK: reset schedule engine: projected cycles and at-reset notices

    private func weekly(
        capacity: CapacityState = .known(remainingPercent: 60),
        resetAt: Date,
        observedAt: Date
    ) -> UsageWindow {
        UsageWindow(
            id: "win1", accountId: "acct1", label: "Weekly",
            kind: .weekly, capacity: capacity, resetAt: resetAt,
            windowDuration: week, observedAt: observedAt,
            source: .screenshot, confirmation: .unreviewed
        )
    }

    private func suppressReason(_ decision: DeliveryDecision) -> String? {
        if case .suppress(let code, _) = decision { code } else { nil }
    }

    private func delivery(_ decision: DeliveryDecision) -> DeliveryDecision.Delivery? {
        if case .deliver(let delivery) = decision { delivery } else { nil }
    }

    @Test("at-reset lead plans a trigger exactly at the reset")
    func atResetLeadPlansATriggerExactlyAtTheReset() {
        let w = window()
        let triggers = ReminderPolicy.desiredTriggers(rule(leads: [60, ReminderRule.atReset]), w, ResetCadence.unknown, now: now, zone: zone)
        #expect(triggers.map { $0.leadMinutes } == [60, ReminderRule.atReset])
        let atReset = triggers[1]
        #expect(atReset.triggerAt == w.resetAt)
        #expect(atReset.shiftedFrom == nil)
        #expect(atReset.logicalId == "demeter:acct1:win1:\(w.resetAt!.epochSecond):0")
    }

    @Test("at-reset notice in quiet hours waits for the quiet end while warnings keep the floor")
    func atResetNoticeInQuietHoursWaitsForTheQuietEndWhileWarningsKeepTheFloor() {
        // Reset 05:00 EDT; quiet hours 22:00-07:00.
        let reset = at("2026-07-13T09:00:00Z")
        let r = rule(leads: [60, ReminderRule.atReset], quietStart: 22 * 60, quietEnd: 7 * 60)
        let triggers = ReminderPolicy.desiredTriggers(r, window(resetAt: reset), ResetCadence.unknown, now: now, zone: zone)
        #expect(triggers.count == 2)
        // The 1h warning (04:00) cannot wait for 07:00 — it fires at the 15-minute floor, 04:45.
        #expect(triggers[0].triggerAt == at("2026-07-13T08:45:00Z"))
        #expect(triggers[0].shiftedFrom == at("2026-07-13T08:00:00Z"))
        // The at-reset notice is informational: it simply waits for 07:00, after the reset.
        #expect(triggers[1].triggerAt == at("2026-07-13T11:00:00Z"))
        #expect(triggers[1].shiftedFrom == reset)
        #expect(triggers[1].resetAt == reset)
    }

    @Test("an at-reset notice held by quiet hours stays desired after its reset passes")
    func anAtResetNoticeHeldByQuietHoursStaysDesiredAfterItsResetPasses() {
        // Reset 05:00 EDT; quiet hours 22:00-07:00; reconciling at 06:00 EDT must not cancel the 07:00 notice.
        let reset = at("2026-07-13T09:00:00Z")
        let sixAm = at("2026-07-13T10:00:00Z")
        let r = rule(leads: [60, ReminderRule.atReset], quietStart: 22 * 60, quietEnd: 7 * 60)
        let held = "demeter:acct1:win1:\(reset.epochSecond):0"

        let recorded = ReminderPolicy.desiredTriggers(r, window(resetAt: reset), ResetCadence.unknown, now: sixAm, zone: zone)
        #expect(recorded.map { $0.logicalId } == [held])
        #expect(recorded[0].triggerAt == at("2026-07-13T11:00:00Z"))
        #expect(recorded[0].shiftedFrom == reset)
        #expect(recorded[0].resetAt == reset)

        // A projectable cadence keeps the held notice alongside next week's schedule.
        let w = weekly(resetAt: reset, observedAt: reset - days(2))
        let next = reset + week
        let projected = ReminderPolicy.desiredTriggers(r, w, claudeWeekly, now: sixAm, zone: zone)
        #expect(projected.map { $0.logicalId } == [held, "demeter:acct1:win1:\(next.epochSecond):60", "demeter:acct1:win1:\(next.epochSecond):0"])
        #expect(projected[0].triggerAt == at("2026-07-13T11:00:00Z"))

        // The same reset projected from last week's reading is held the same way.
        let lastWeek = weekly(resetAt: reset - week, observedAt: reset - days(9))
        #expect(ReminderPolicy.desiredTriggers(r, lastWeek, claudeWeekly, now: sixAm, zone: zone)[0].logicalId == held)
    }

    @Test("a passed reset plans nothing unless quiet hours still hold its at-reset notice")
    func aPassedResetPlansNothingUnlessQuietHoursStillHoldItsAtResetNotice() {
        let reset = at("2026-07-13T09:00:00Z") // 05:00 EDT
        let sixAm = at("2026-07-13T10:00:00Z")
        // No quiet hours: the notice was due at the reset, so a later reconcile must not fire it late.
        #expect(ReminderPolicy.desiredTriggers(rule(leads: [ReminderRule.atReset]), window(resetAt: reset), ResetCadence.unknown, now: sixAm, zone: zone)
                .isEmpty)
        // Warnings for a passed reset are never planned, even in quiet hours.
        #expect(ReminderPolicy.desiredTriggers(rule(leads: [60], quietStart: 22 * 60, quietEnd: 7 * 60), window(resetAt: reset), ResetCadence.unknown, now: sixAm, zone: zone)
                .isEmpty)
        // Once the quiet end passes, the held notice is no longer desired.
        let r = rule(leads: [ReminderRule.atReset], quietStart: 22 * 60, quietEnd: 7 * 60)
        #expect(ReminderPolicy.desiredTriggers(r, window(resetAt: reset), ResetCadence.unknown, now: at("2026-07-13T11:00:01Z"), zone: zone).isEmpty)
        // Quiet hours that would hold it past twelve hours drop it after the reset, too.
        let long = rule(leads: [ReminderRule.atReset], quietStart: 19 * 60, quietEnd: 8 * 60)
        let evening = at("2026-07-12T23:00:00Z") // 19:00 EDT; quiet ends 13 hours later
        #expect(ReminderPolicy.desiredTriggers(long, window(resetAt: evening), ResetCadence.unknown, now: evening + hours(1), zone: zone).isEmpty)
    }

    @Test("an at-reset notice that quiet hours would hold past twelve hours is not planned")
    func anAtResetNoticeThatQuietHoursWouldHoldPastTwelveHoursIsNotPlanned() {
        let r = rule(leads: [ReminderRule.atReset], quietStart: 19 * 60, quietEnd: 8 * 60)
        // Reset 19:00 EDT; quiet ends 08:00 the next day, 13 hours later — delivery would call it too late.
        let early = window(resetAt: at("2026-07-12T23:00:00Z"))
        #expect(ReminderPolicy.desiredTriggers(r, early, ResetCadence.unknown, now: now, zone: zone).isEmpty)
        // Reset 20:00 EDT; 08:00 is exactly 12 hours later, still on time.
        let onTime = window(resetAt: at("2026-07-13T00:00:00Z"))
        let triggers = ReminderPolicy.desiredTriggers(r, onTime, ResetCadence.unknown, now: now, zone: zone)
        #expect(triggers.map { $0.triggerAt } == [at("2026-07-13T12:00:00Z")])
    }

    @Test("triggers renew on the projected cycle once a fixed weekly reset passes")
    func triggersRenewOnTheProjectedCycleOnceAFixedWeeklyResetPasses() {
        let last = now - hours(1)
        let w = weekly(resetAt: last, observedAt: now - days(3))
        let next = last + week
        let triggers = ReminderPolicy.desiredTriggers(rule(leads: [24 * 60, ReminderRule.atReset]), w, claudeWeekly, now: now, zone: zone)
        #expect(triggers.map { $0.triggerAt } == [next - days(1), next])
        #expect(triggers.allSatisfy { $0.resetAt == next })
        #expect(triggers[1].logicalId == "demeter:acct1:win1:\(next.epochSecond):0")
        // Without a projectable cadence a passed reset plans nothing.
        #expect(ReminderPolicy.desiredTriggers(rule(), w, ResetCadence.unknown, now: now, zone: zone).isEmpty)
    }

    @Test("no triggers once projection has run out")
    func noTriggersOnceProjectionHasRunOut() {
        let w = weekly(resetAt: now - week * 8, observedAt: now - days(60))
        #expect(ReminderPolicy.desiredTriggers(rule(leads: [60, ReminderRule.atReset]), w, claudeWeekly, now: now, zone: zone).isEmpty)
    }

    @Test("at-reset notice delivers when the reset arrives as recorded")
    func atResetNoticeDeliversWhenTheResetArrivesAsRecorded() throws {
        let w = window()
        let d = ReminderPolicy.evaluate(rule(), w, ResetCadence.unknown, expectedResetAt: w.resetAt!, leadMinutes: ReminderRule.atReset, now: w.resetAt! + 30, zone: .gmt)
        let deliver = try #require(delivery(d))
        #expect(deliver.intent == .resetHappened)
        #expect(deliver.asOf == w.observedAt)
    }

    @Test("at-reset notice ignores the finished cycle's capacity")
    func atResetNoticeIgnoresTheFinishedCyclesCapacity() {
        let finished = [
            window(capacity: .exhausted),
            window(capacity: .known(remainingPercent: 5)),
            window(capacity: .unknown)
        ]
        for w in finished {
            let d = ReminderPolicy.evaluate(rule(), w, ResetCadence.unknown, expectedResetAt: w.resetAt!, leadMinutes: ReminderRule.atReset, now: w.resetAt!, zone: .gmt)
            #expect(delivery(d)?.intent == .resetHappened, "\(w.capacity)")
        }
    }

    @Test("disabled at-reset rule is suppressed")
    func disabledAtResetRuleIsSuppressed() {
        let w = window()
        let d = ReminderPolicy.evaluate(rule(enabled: false), w, ResetCadence.unknown, expectedResetAt: w.resetAt!, leadMinutes: ReminderRule.atReset, now: w.resetAt!, zone: .gmt)
        #expect(suppressReason(d) == "rule_disabled")
    }

    @Test("at-reset notice delivers on a projected cycle")
    func atResetNoticeDeliversOnAProjectedCycle() throws {
        let last = now - days(2)
        let w = weekly(resetAt: last, observedAt: last - days(1))
        let next = last + week
        let d = ReminderPolicy.evaluate(rule(), w, claudeWeekly, expectedResetAt: next, leadMinutes: ReminderRule.atReset, now: next + 60, zone: .gmt)
        let deliver = try #require(delivery(d))
        #expect(deliver.intent == .resetHappened)
        #expect(deliver.asOf == w.observedAt)
    }

    @Test("at-reset notice more than twelve hours late is suppressed")
    func atResetNoticeMoreThanTwelveHoursLateIsSuppressed() {
        let w = window()
        let reset = w.resetAt!
        let limit = reset + hours(12)
        let atLimit = ReminderPolicy.evaluate(rule(), w, ResetCadence.unknown, expectedResetAt: reset, leadMinutes: ReminderRule.atReset, now: limit, zone: .gmt)
        #expect(delivery(atLimit)?.intent == .resetHappened)

        let late = ReminderPolicy.evaluate(rule(), w, ResetCadence.unknown, expectedResetAt: reset, leadMinutes: ReminderRule.atReset, now: limit + 1, zone: .gmt)
        let suppress = late
        #expect(suppress == .suppress(code: "too_late", reason: "It reset more than 12 hours ago."))
    }

    @Test("at-reset notice is suppressed when evidence taken before the reset moved it")
    func atResetNoticeIsSuppressedWhenEvidenceTakenBeforeTheResetMovedIt() {
        let expected = now + hours(8)
        let moved = window(resetAt: expected + hours(1)) // observed 10 min before `now`
        let d = ReminderPolicy.evaluate(rule(), moved, ResetCadence.unknown, expectedResetAt: expected, leadMinutes: ReminderRule.atReset, now: expected + 60, zone: .gmt)
        #expect(suppressReason(d) == "reset_changed")
    }

    @Test("at-reset notice delivers when evidence after the reset already shows the next period")
    func atResetNoticeDeliversWhenEvidenceAfterTheResetAlreadyShowsTheNextPeriod() throws {
        let expected = now - minutes(30)
        let fresh = window(
            capacity: .known(remainingPercent: 100),
            resetAt: expected + hours(5),
            observedAt: expected + minutes(20)
        )
        let d = ReminderPolicy.evaluate(rule(), fresh, ResetCadence.unknown, expectedResetAt: expected, leadMinutes: ReminderRule.atReset, now: now, zone: .gmt)
        let deliver = try #require(delivery(d))
        #expect(deliver.intent == .resetHappened)
        #expect(deliver.asOf == fresh.observedAt)

        // A reading within ten minutes of the expected reset is the same reset re-read, not a new period.
        let reread = window(resetAt: expected + minutes(5), observedAt: expected + minutes(1))
        #expect(suppressReason(ReminderPolicy.evaluate(rule(), reread, ResetCadence.unknown, expectedResetAt: expected, leadMinutes: ReminderRule.atReset, now: now, zone: .gmt)) == "reset_changed")
    }

    @Test("projected cycle delivers a check-usage reminder regardless of opt-in and threshold")
    func projectedCycleDeliversACheckUsageReminderRegardlessOfOptInAndThreshold() throws {
        let last = now - days(2)
        // 5% left last cycle — below threshold — must not leak into the new cycle.
        let w = weekly(capacity: .known(remainingPercent: 5), resetAt: last, observedAt: last - days(1))
        let next = last + week
        let rules = [
            rule(),
            rule(policy: .currentOnly, threshold: 50)
        ]
        for r in rules {
            let d = ReminderPolicy.evaluate(r, w, claudeWeekly, expectedResetAt: next, leadMinutes: 60, now: next - hours(1), zone: .gmt)
            let deliver = try #require(delivery(d))
            #expect(deliver.intent == .checkUsage(left: nil))
            #expect(deliver.asOf == w.observedAt)
        }
    }

    @Test("a warning delivered after its reset passed says so, even when the cycle rolled on")
    func aWarningDeliveredAfterItsResetPassedSaysSoEvenWhenTheCycleRolledOn() {
        let last = now - days(2)
        let w = weekly(resetAt: last, observedAt: last - days(1))
        // Scheduled for the observed reset, delivered after it.
        #expect(suppressReason(ReminderPolicy.evaluate(rule(), w, claudeWeekly, expectedResetAt: last, leadMinutes: 60, now: now, zone: .gmt)) == "reset_passed")
        // Scheduled for a projected reset, delivered after it.
        let next = last + week
        #expect(suppressReason(ReminderPolicy.evaluate(rule(), w, claudeWeekly, expectedResetAt: next, leadMinutes: 60, now: next + 300, zone: .gmt)) == "reset_passed")
        // Scheduled for a time the evidence no longer projects.
        #expect(suppressReason(ReminderPolicy.evaluate(rule(), w, claudeWeekly, expectedResetAt: next + hours(2), leadMinutes: 60, now: now, zone: .gmt)) == "reset_changed")
    }

    // MARK: date-only resets: "Weekly limit resets on October 31"

    private func museWeekly() -> UsageWindow {
        weekly(capacity: .known(remainingPercent: 63), resetAt: oct31, observedAt: at("2026-10-27T19:00:00Z"))
            .with { $0.resetTimeShown = false }
    }

    @Test("a date-only reset is announced in the morning, once its day is over")
    func aDateOnlyResetIsAnnouncedInTheMorningOnceItsDayIsOver() {
        let triggers = ReminderPolicy.desiredTriggers(rule(leads: defaultLeads), museWeekly(), ResetCadence.unknown, now: at("2026-10-28T19:00:00Z"), zone: la)
        // Nine o'clock on Oct 30 (PDT), and on Nov 1 after the clocks went back (PST).
        let afterReset = at("2026-11-01T17:00:00Z")
        #expect(triggers.map { $0.triggerAt } == [at("2026-10-30T16:00:00Z"), afterReset])
        #expect(triggers.allSatisfy { $0.resetAt == oct31 })
        // Reconciling during Oct 31, or in the night after it, keeps the notice for the morning.
        let during = ReminderPolicy.desiredTriggers(rule(leads: defaultLeads), museWeekly(), ResetCadence.unknown, now: at("2026-10-31T20:00:00Z"), zone: la)
        #expect(during.map { $0.logicalId } == ["demeter:acct1:win1:\(oct31.epochSecond):0"])
        #expect(during.single.triggerAt == afterReset)
        let night = ReminderPolicy.desiredTriggers(rule(leads: defaultLeads), museWeekly(), ResetCadence.unknown, now: at("2026-11-01T09:00:00Z"), zone: la)
        #expect(night.single.triggerAt == afterReset)
        // Longer quiet hours hold it further, still within twelve hours of the day's end.
        let quiet = rule(leads: defaultLeads, quietStart: 22 * 60, quietEnd: 10 * 60)
        let held = ReminderPolicy.desiredTriggers(quiet, museWeekly(), ResetCadence.unknown, now: at("2026-11-01T09:00:00Z"), zone: la)
        #expect(held.map { $0.triggerAt } == [at("2026-11-01T18:00:00Z")]) // 10:00 PST
        // Warnings of a few hours have no better time than the one they count to.
        let few = ReminderPolicy.desiredTriggers(rule(leads: [120]), museWeekly(), ResetCadence.unknown, now: at("2026-10-28T19:00:00Z"), zone: la)
        #expect(few.single.triggerAt == oct31 - hours(2))
    }

    @Test("a date-only warning comes at nine even when the clocks change before the reset")
    func dateOnlyWarningAcrossAClockChange() {
        let nov2 = museWeekly().with { $0.resetAt = at("2026-11-02T08:00:00Z") } // 00:00 PST, the day after they go back
        let triggers = ReminderPolicy.desiredTriggers(rule(leads: [2 * 24 * 60]), nov2, .unknown, now: at("2026-10-29T12:00:00Z"), zone: la)
        #expect(triggers.map(\.triggerAt) == [at("2026-10-31T16:00:00Z")]) // 9 AM PDT
    }

    @Test("a date-only at-reset notice never says it has reset before that day is over")
    func aDateOnlyAtResetNoticeNeverSaysItHasResetBeforeThatDayIsOver() {
        let w = museWeekly()
        let early = ReminderPolicy.evaluate(rule(), w, ResetCadence.unknown, expectedResetAt: oct31, leadMinutes: ReminderRule.atReset, now: oct31 + 5, zone: la)
        #expect(suppressReason(early) == "not_yet")
        let atDayEnd = ReminderPolicy.evaluate(rule(), w, ResetCadence.unknown, expectedResetAt: oct31, leadMinutes: ReminderRule.atReset, now: endOfOct31, zone: la)
        #expect(delivery(atDayEnd)?.intent == .resetHappened)
        // Twelve hours after the day ended it is noise, as for a timed reset.
        let late = endOfOct31 + hours(12) + 1
        #expect(suppressReason(ReminderPolicy.evaluate(rule(), w, ResetCadence.unknown, expectedResetAt: oct31, leadMinutes: ReminderRule.atReset, now: late, zone: la)) == "too_late")
        // A screen read that day already showing next week's reset proves it happened.
        let nextWeek = w.with { $0.resetAt = oct31 + week; $0.observedAt = at("2026-10-31T18:00:00Z") }
        let proven = ReminderPolicy.evaluate(rule(), nextWeek, ResetCadence.unknown, expectedResetAt: oct31, leadMinutes: ReminderRule.atReset, now: at("2026-10-31T19:00:00Z"), zone: la)
        #expect(delivery(proven)?.intent == .resetHappened)
    }

    @Test("a late warning on a date-only reset day does not claim the reset happened")
    func aLateWarningOnADateOnlyResetDayDoesNotClaimTheResetHappened() {
        let d = ReminderPolicy.evaluate(rule(), museWeekly(), ResetCadence.unknown, expectedResetAt: oct31, leadMinutes: 24 * 60, now: oct31 + hours(2), zone: la)
        let suppress = d
        #expect(suppress == .suppress(code: "reset_passed", reason: "The reset day has already begun."))
    }

    @Test("projected date-only cycles keep their calendar day across daylight saving")
    func projectedDateOnlyCyclesKeepTheirCalendarDayAcrossDaylightSaving() {
        let learned = ResetCadence(kind: .fixedAnchor, period: week, basis: .learned)
        let nov7 = at("2026-11-07T08:00:00Z") // 00:00 PST
        let nov2 = at("2026-11-02T12:00:00Z")
        let triggers = ReminderPolicy.desiredTriggers(rule(leads: defaultLeads), museWeekly(), learned, now: nov2, zone: la)
        #expect(triggers.map { $0.triggerAt } == [at("2026-11-06T17:00:00Z"), at("2026-11-08T17:00:00Z")]) // 9 AM PST
        #expect(triggers.allSatisfy { $0.resetAt == nov7 })
        // Both deliver as planned: the warning for the projected cycle, the notice once Nov 7 is over.
        let warning = ReminderPolicy.evaluate(rule(), museWeekly(), learned, expectedResetAt: nov7, leadMinutes: 24 * 60, now: triggers[0].triggerAt, zone: la)
        #expect(delivery(warning)?.intent == .checkUsage(left: nil))
        let notice = ReminderPolicy.evaluate(rule(), museWeekly(), learned, expectedResetAt: nov7, leadMinutes: ReminderRule.atReset, now: triggers[1].triggerAt, zone: la)
        #expect(delivery(notice)?.intent == .resetHappened)
    }

    @Test("a projectable cadence keeps the allowance logic while the observed reset is ahead")
    func aProjectableCadenceKeepsTheAllowanceLogicWhileTheObservedResetIsAhead() throws {
        let w = weekly(resetAt: now + hours(8), observedAt: now - minutes(10))
        let d = ReminderPolicy.evaluate(rule(), w, claudeWeekly, expectedResetAt: w.resetAt!, leadMinutes: 60, now: now, zone: .gmt)
        let deliver = try #require(delivery(d))
        #expect(deliver.intent == .allowance(left: 60))
    }
}
