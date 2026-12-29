import Foundation
import Testing
@testable import DemeterCore

private let week = days(7)
private let anchor = at("2026-11-24T16:00:00Z") // Tue 11:00 AM EST
private let documentedWeekly = ResetCadence(kind: .fixedAnchor, period: week, basis: .vendorDocumented)
private let learnedWeekly = ResetCadence(kind: .fixedAnchor, period: week, basis: .learned)

struct CadencePolicyTests {
    private func window(
        _ kind: WindowKind = .weekly,
        label: String? = nil,
        duration: TimeInterval? = nil
    ) -> UsageWindow {
        UsageWindow(
            id: "win1", accountId: "acct1", label: label ?? kind.displayLabel, kind: kind,
            capacity: .known(remainingPercent: 50), resetAt: anchor, windowDuration: duration,
            observedAt: anchor - days(1),
            source: .manual, confirmation: .userEdited
        )
    }

    private func cadence(_ provider: Provider, _ w: UsageWindow? = nil, _ history: [Date] = []) -> ResetCadence {
        CadencePolicy.cadence(for: provider, w ?? window(), observedResets: history, zone: .gmt)
    }

    /// Resets at the given offsets from `anchor`, oldest first.
    private func resets(_ offsets: TimeInterval...) -> [Date] { offsets.map { anchor + $0 } }

    // MARK: registry

    @Test("claude weekly rows are a documented fixed weekly anchor from the first reading")
    func claudeWeeklyRowsAreADocumentedFixedWeeklyAnchorFromTheFirstReading() {
        let all = cadence(.anthropic)
        #expect(all == documentedWeekly)
        #expect(all.projectablePeriod != nil)
        // Model-scoped weekly rows follow the same per-account anchor.
        #expect(cadence(.anthropic, window(label: "Weekly · Fable"), [anchor]) == documentedWeekly)
    }

    @Test("claude session starts on the first message and is never projected")
    func claudeSessionStartsOnTheFirstMessageAndIsNeverProjected() {
        let session = cadence(.anthropic, window(.session))
        #expect(session == ResetCadence(kind: .startsOnUse, period: hours(5), basis: .vendorDocumented))
        #expect(session.projectablePeriod == nil)
    }

    @Test("claude monthly credits and custom windows have no documented cadence")
    func claudeMonthlyCreditsAndCustomWindowsHaveNoDocumentedCadence() {
        for kind in [WindowKind.monthly, .credits, .custom] {
            #expect(cadence(.anthropic, window(kind)) == ResetCadence.unknown, "\(kind)")
        }
    }

    @Test("chatgpt windows start on use with their own duration")
    func chatgptWindowsStartOnUseWithTheirOwnDuration() {
        #expect(cadence(.openai, window(.session, duration: minutes(300))) == ResetCadence(kind: .startsOnUse, period: minutes(300), basis: .vendorDocumented))
        #expect(cadence(.openai, window(.weekly)) == ResetCadence(kind: .startsOnUse, period: week, basis: .vendorDocumented))
        #expect(cadence(.openai, window(.monthly)) == ResetCadence(kind: .startsOnUse, period: days(30), basis: .vendorDocumented))
    }

    @Test("chatgpt is never learned or projected even from perfectly regular history")
    func chatgptIsNeverLearnedOrProjectedEvenFromPerfectlyRegularHistory() {
        let regular = cadence(.openai, window(.weekly), resets(days(0), days(7), days(14), days(21)))
        #expect(regular.kind == .startsOnUse)
        #expect(regular.basis == .vendorDocumented)
        #expect(regular.projectablePeriod == nil)
    }

    @Test("chatgpt credits and custom windows are unknown")
    func chatgptCreditsAndCustomWindowsAreUnknown() {
        #expect(cadence(.openai, window(.credits)) == ResetCadence.unknown)
        #expect(cadence(.openai, window(.custom)) == ResetCadence.unknown)
    }

    @Test("perplexity weekly starts on use and research has no reset at all")
    func perplexityWeeklyStartsOnUseAndResearchHasNoResetAtAll() {
        #expect(cadence(.perplexity, window(.weekly, label: "Computer")) == ResetCadence(kind: .startsOnUse, period: week, basis: .vendorDocumented))
        let rolling = ResetCadence(kind: .rollingNoReset, period: nil, basis: .vendorDocumented)
        #expect(cadence(.perplexity, window(.custom, label: "Deep Research")) == rolling)
        #expect(cadence(.perplexity, window(.session, label: "RESEARCH queries")) == rolling)
        // A research quota is rolling even if it was filed as weekly: no reset time exists to count down to.
        #expect(cadence(.perplexity, window(.weekly, label: "Deep research")) == rolling)
        #expect(rolling.projectablePeriod == nil)
    }

    @Test("other perplexity windows are unknown")
    func otherPerplexityWindowsAreUnknown() {
        #expect(cadence(.perplexity, window(.session, label: "Pro searches")) == ResetCadence.unknown)
        #expect(cadence(.perplexity, window(.monthly, label: "Labs")) == ResetCadence.unknown)
    }

    // MARK: learning (Gemini and Muse weekly)

    @Test("gemini and muse weekly stay unknown until history agrees")
    func geminiAndMuseWeeklyStayUnknownUntilHistoryAgrees() {
        for provider in [Provider.google, .muse] {
            #expect(cadence(provider) == ResetCadence.unknown)
            #expect(cadence(provider, window(), resets(days(0))) == ResetCadence.unknown)
            // Two agreeing values are one delta: not enough to call it a schedule.
            #expect(cadence(provider, window(), resets(days(0), days(7))) == ResetCadence.unknown)
        }
    }

    @Test("gemini and muse weekly learn a fixed anchor from three agreeing resets")
    func geminiAndMuseWeeklyLearnAFixedAnchorFromThreeAgreeingResets() {
        for provider in [Provider.google, .muse] {
            let learned = cadence(provider, window(), resets(days(0), days(7), days(14)))
            #expect(learned == learnedWeekly)
            #expect(learned.projectablePeriod != nil)
        }
    }

    @Test("learning tolerates skipped weeks")
    func learningToleratesSkippedWeeks() {
        #expect(cadence(.google, window(), resets(days(0), days(7), days(21))) == learnedWeekly)
        #expect(cadence(.muse, window(), resets(days(0), days(14), days(28))) == learnedWeekly)
    }

    @Test("learning tolerates ten minutes of drift and no more")
    func learningToleratesTenMinutesOfDriftAndNoMore() {
        #expect(cadence(.google, window(), resets(days(0), days(7) + minutes(10), days(14))) == learnedWeekly)
        #expect(cadence(.google, window(), resets(days(0), days(7) + minutes(11), days(14) + minutes(11))) == ResetCadence.unknown)
    }

    @Test("learning rejects deltas that are not whole weeks")
    func learningRejectsDeltasThatAreNotWholeWeeks() {
        #expect(cadence(.google, window(), resets(days(0), days(6), days(12))) == ResetCadence.unknown)
        #expect(cadence(.google, window(), resets(days(0), days(7), days(7) + hours(84))) == ResetCadence.unknown)
        // A reset that moved backwards a week is not a positive multiple.
        #expect(cadence(.muse, window(), resets(days(14), days(7), days(0))) == ResetCadence.unknown)
    }

    @Test("learning judges only the two most recent deltas")
    func learningJudgesOnlyTheTwoMostRecentDeltas() {
        #expect(cadence(.google, window(), resets(days(0), days(3), days(10), days(17))) == learnedWeekly)
        #expect(cadence(.google, window(), resets(days(0), days(7), days(14), days(16))) == ResetCadence.unknown)
    }

    @Test("only weekly windows learn")
    func onlyWeeklyWindowsLearn() {
        let regular = resets(days(0), days(7), days(14), days(21))
        #expect(cadence(.google, window(.session), regular) == ResetCadence.unknown)
        #expect(cadence(.muse, window(.monthly), regular) == ResetCadence.unknown)
    }

    @Test("repeated readings of one reset count once")
    func repeatedReadingsOfOneResetCountOnce() {
        // Five readings, two distinct resets: still one delta.
        #expect(cadence(.google, window(), resets(days(0), days(0), days(0), days(7), days(7))) == ResetCadence.unknown)
        #expect(cadence(.google, window(), resets(days(0), days(0), days(7), days(7), days(14))) == learnedWeekly)
        // Readings a few minutes apart (minute-rounded screens, clock skew) are the same reset.
        #expect(cadence(.muse, window(), resets(days(0), minutes(4), days(7), days(7) + minutes(6), days(14))) == learnedWeekly)
    }

    // MARK: downgrade of a documented anchor

    @Test("a documented anchor keeps projecting after one miss")
    func aDocumentedAnchorKeepsProjectingAfterOneMiss() {
        #expect(cadence(.anthropic, window(), resets(days(0), days(7), days(7) + hours(3))) == documentedWeekly)
        // Re-reading the moved reset many times is still a single miss.
        #expect(cadence(.anthropic, window(), resets(days(0), hours(3), hours(3), hours(3))) == documentedWeekly)
    }

    @Test("two consecutive misses stop projecting a documented anchor")
    func twoConsecutiveMissesStopProjectingADocumentedAnchor() {
        let missedTwice = cadence(
            .anthropic, window(),
            resets(days(0), days(7), days(7) + hours(3), days(13))
        )
        #expect(missedTwice == ResetCadence.unknown)
        #expect(missedTwice.projectablePeriod == nil)
    }

    @Test("one bad reading between two on-schedule readings is a single miss")
    func oneBadReadingBetweenTwoOnScheduleReadingsIsASingleMiss() {
        // A misread later corrected (or an undone import) leaves the outlier mid-history.
        #expect(cadence(.anthropic, window(), resets(days(0), days(7), days(7) + hours(2), days(7))) == documentedWeekly)
        // The next real reading lands on schedule after the outlier.
        #expect(cadence(.anthropic, window(), resets(days(0), days(7), days(7) + hours(2), days(14))) == documentedWeekly)
        // Two bad readings in a row are still two misses.
        #expect(cadence(.anthropic, window(), resets(days(0), days(7), days(7) + hours(2), days(7) + hours(5), days(14))) == ResetCadence.unknown)
    }

    @Test("projection resumes once the new anchor repeats")
    func projectionResumesOnceTheNewAnchorRepeats() {
        #expect(cadence(.anthropic, window(), resets(days(0), hours(3), hours(3) + days(6), hours(3) + days(13))) == documentedWeekly)
    }

    @Test("a skipped week is not a miss for a documented anchor")
    func aSkippedWeekIsNotAMissForADocumentedAnchor() {
        #expect(cadence(.anthropic, window(), resets(days(0), days(14), days(35))) == documentedWeekly)
    }

    // MARK: date-only readings

    @Test("date-only weekly resets stay learned across a daylight saving change")
    func dateOnlyWeeklyResetsStayLearnedAcrossADaylightSavingChange() {
        // "Resets on October 17 / 24 / 31 / November 7 / 14", each stored as local midnight. US
        // daylight saving ends Nov 1, so midnight moves from 07:00 to 08:00 UTC between them.
        let la = timeZone("America/Los_Angeles")
        let readings = ["2026-10-17T07:00:00Z", "2026-10-24T07:00:00Z", "2026-10-31T07:00:00Z", "2026-11-07T08:00:00Z", "2026-11-14T08:00:00Z"]
            .map(at)
        let muse = window().with { $0.resetAt = readings.last!; $0.resetTimeShown = false }
        #expect(CadencePolicy.cadence(for: .muse, muse, observedResets: Array(readings.prefix(4)), zone: la) == learnedWeekly)
        #expect(CadencePolicy.cadence(for: .muse, muse, observedResets: readings, zone: la) == learnedWeekly)
        // A day off is still a miss.
        let dayLate = Array(readings.prefix(3)) + [at("2026-11-08T08:00:00Z")]
        #expect(CadencePolicy.cadence(for: .muse, muse, observedResets: dayLate, zone: la) == ResetCadence.unknown)
        // Readings that showed a time keep exact arithmetic, where an hour is a real move.
        let timed = window().with { $0.resetAt = readings.last! }
        #expect(CadencePolicy.cadence(for: .muse, timed, observedResets: Array(readings.prefix(4)), zone: la) == ResetCadence.unknown)
    }
}
