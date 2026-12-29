import Foundation
import Testing
@testable import DemeterCore

private let utc = timeZone("UTC")

struct ScreenImporterTests {
    private func analyze(_ lines: [OcrLine], capturedAt: String, zone: TimeZone = utc) -> ScreenImporter.Candidate? {
        ScreenImporter.analyze(lines, capturedAt: at(capturedAt), zone: zone)
    }

    private func expectAutomatic(_ provider: Provider, _ candidate: ScreenImporter.Candidate) {
        #expect(candidate.needsReviewBecause == nil)
        #expect(candidate.provider == provider)
    }

    private func reasonFor(_ lines: [OcrLine], capturedAt: String, zone: TimeZone = utc) -> String? {
        analyze(lines, capturedAt: capturedAt, zone: zone)?.needsReviewBecause
    }

    // MARK: Applied without a person

    @Test
    func claudeScreenAppliesOnItsOwn() throws {
        let c = try #require(analyze(Screens.claude, capturedAt: "2026-07-13T18:00:00Z"))
        expectAutomatic(.anthropic, c)
        #expect(c.windows.map { $0.label } == ["Current session", "All models", "Fable only"])
    }

    @Test
    func relativeResetCountsFromCaptureNotFromScanning() {
        let capturedAt = at("2026-07-10T08:00:00Z")
        let session = ScreenImporter.analyze(Screens.claude, capturedAt: capturedAt, zone: utc)!.windows[0]
        #expect(session.resetAt == capturedAt + minutes(58))
    }

    @Test
    func geminiScreensApplyOnTheirOwn() throws {
        let us = try #require(analyze(Screens.gemini, capturedAt: "2026-07-20T10:03:00Z"))
        expectAutomatic(.google, us)

        let london = timeZone("Europe/London")
        let uk = try #require(analyze(Screens.geminiUk, capturedAt: "2026-08-20T18:02:00Z", zone: london))
        expectAutomatic(.google, uk)
        #expect(uk.windows[0].resetAt == at("2026-08-20T22:30:00Z")) // 23:30 BST
        #expect(uk.windows[1].resetAt == at("2026-08-27T09:18:00Z"))   // 27 Aug 10:18 BST
    }

    @Test
    func perplexityScreenAppliesOnItsOwn() throws {
        let c = try #require(analyze(Screens.perplexity, capturedAt: "2026-11-30T17:00:00Z", zone: timeZone("America/New_York")))
        expectAutomatic(.perplexity, c)
        #expect(c.windows.single.remainingPercent == 63)
        #expect(c.windows.single.resetAt == at("2026-12-03T20:00:00Z")) // Thu 3:00 PM EST
    }

    @Test
    func museScreenAppliesOnItsOwnWithADateOnlyReset() throws {
        let c = try #require(analyze(Screens.muse, capturedAt: "2026-10-27T19:00:00Z", zone: timeZone("America/Los_Angeles")))
        expectAutomatic(.muse, c)
        #expect(!(c.windows.single.resetTimeShown))
    }

    @Test
    func dottedAmPmAppliesAtTheRightHalfOfTheDay() throws {
        let dotted = Screens.gemini
            .replacing("Resets at 11:24 PM", with: line("Resets at 11:24 p.m.", 190, 700))
            .replacing("Resets July 26 at 5:24 PM", with: line("Resets Dec 2 at 5:24 p.m.", 215, 875))
        let c = try #require(analyze(dotted, capturedAt: "2026-11-30T10:03:00Z"))
        expectAutomatic(.google, c)
        #expect(c.windows[0].resetAt == at("2026-11-30T23:24:00Z"))
        #expect(c.windows[1].resetAt == at("2026-12-02T17:24:00Z"))
    }

    @Test
    func theScreensOwnAgeDatesTheEvidence() throws {
        let capturedAt = at("2026-08-20T18:02:00Z")
        let c = try #require(ScreenImporter.analyze(Screens.geminiUk, capturedAt: capturedAt, zone: timeZone("Europe/London")))
        expectAutomatic(.google, c)
        #expect(c.observedAt == capturedAt - minutes(3)) // "Updated 3 min ago"

        let capturedClaude = at("2026-07-13T18:00:00Z")
        #expect(ScreenImporter.analyze(Screens.claude, capturedAt: capturedClaude, zone: utc)!.observedAt == capturedClaude)
    }

    // MARK: Not usage screens: nothing at all

    @Test
    func lookAlikesGiveNothing() {
        [Screens.battery, Screens.storage, Screens.chatBubble, Screens.shopping, Screens.statusBarOnly]
            .forEach { #expect(analyze($0, capturedAt: "2026-07-13T18:00:00Z") == nil) }
    }

    @Test
    func screenshotsOfDemeterItselfGiveNothing() {
        for screen in Screens.demeterOwn {
            #expect(analyze(screen, capturedAt: "2026-11-30T17:00:00Z") == nil, "\(screen[0].text)")
        }
    }

    @Test
    func codexScreenAppliesWithItsFiveHourWindowAsASession() throws {
        let c = try #require(analyze(Screens.codex, capturedAt: "2026-11-30T14:00:00Z"))
        expectAutomatic(.openai, c)
        #expect(c.windows.map { $0.kind } == [.session, .weekly])
    }

    @Test
    func aFiveHourResetDaysAwayGoesToReview() {
        // Two days out is fine for a weekly window but impossible for a 5-hour one: a misread.
        let misread = Screens.codex.replacing("Resets 3:50 PM", with: line("Resets Dec 2, 2026 3:50 PM", 190, 470))
        #expect(reasonFor(misread, capturedAt: "2026-11-30T14:00:00Z") == "The reset date for 5 hour usage limit looks too far away to be right.")
    }

    @Test
    func aFiveHourResetTimeThePageHadAlreadyPassedGoesToReview() {
        // A Codex tab left open: at 4:00 PM it still says "Resets 3:50 PM". A time alone rolls to
        // tomorrow, almost a day off for a 5-hour window, so its 62% is last cycle's figure.
        #expect(reasonFor(Screens.codex, capturedAt: "2026-11-30T16:00:00Z") == "The reset date for 5 hour usage limit looks too far away to be right.")
        // The same page while its reset is still ahead applies on its own.
        #expect(reasonFor(Screens.codex, capturedAt: "2026-11-30T15:45:00Z") == nil)
    }

    // MARK: Usage screens a person should look at first

    @Test
    func unknownAppGoesToReview() throws {
        let c = try #require(analyze(Screens.unbrandedWeekly, capturedAt: "2026-07-13T18:00:00Z"))
        #expect(c.provider == nil)
        #expect(c.windows.single.usedPercent == 40)
        #expect(c.needsReviewBecause == "Couldn't tell which tool this is from.")
    }

    @Test
    func weakEvidenceGoesToReviewWithTheBestGuess() throws {
        let c = try #require(analyze(Screens.unbrandedWeekly + [line("Claude", 200, 150)], capturedAt: "2026-07-13T18:00:00Z"))
        #expect(c.provider == .anthropic)
        #expect("This looks like Claude, but Demeter isn't sure." == c.needsReviewBecause)
    }

    @Test
    func noReadableRowsGoesToReview() {
        let farFromAnyLabel = [
            line("Claude", 200, 100),
            line("Plan usage limits", 220, 200),
            line("84% used", 780, 1000),
            line("Resets in 58 min", 160, 1080)
        ]
        #expect(reasonFor(farFromAnyLabel, capturedAt: "2026-07-13T18:00:00Z") == "Couldn't read any limits in this picture.")
    }

    @Test
    func duplicateLabelsGoToReview() {
        let twoWeeklyRows = Screens.perplexity + [
            line("Weekly limit", 190, 800),
            line("20% left", 800, 800),
            line("Resets Friday at 3:00 PM", 260, 880)
        ]
        #expect(reasonFor(twoWeeklyRows, capturedAt: "2026-11-30T17:00:00Z", zone: timeZone("America/New_York")) == "Two limits are both called Weekly limit.")
    }

    @Test
    func resetOnlyRowsGoToReview() {
        // ChatGPT's "Full reset · Expires" entries are dates with nothing to measure.
        #expect(reasonFor(Screens.chatgptWithWeeklyReset, capturedAt: "2026-07-15T11:01:00Z") == "No percentage shown for Full reset · Aug 11.")
    }

    @Test
    func percentageWithoutUsedOrLeftGoesToReview() {
        let bare = Screens.claude.replacing("84% used", with: line("84%", 780, 345))
        #expect(reasonFor(bare, capturedAt: "2026-07-13T18:00:00Z") == "Couldn't tell whether the 84% for Current session is used or left.")
    }

    @Test
    func unreadableResetGoesToReview() {
        let misread = Screens.perplexity.replacing("Resets", with: line("Resets Thursday at 3:0O PM", 260, 600))
        #expect(reasonFor(misread, capturedAt: "2026-11-30T17:00:00Z", zone: timeZone("America/New_York")) == "Couldn't read the reset time for Weekly limit.")
    }

    @Test
    func resetAlreadyPastAtCaptureGoesToReview() {
        // Captured the day after Gemini's weekly reset: the screen was stale.
        #expect(reasonFor(Screens.gemini, capturedAt: "2026-07-27T10:00:00Z") == "The reset time for Weekly limit had already passed when this screenshot was taken.")
    }

    @Test
    func dateOnlyResetOnTheCaptureDayGoesToReview() {
        #expect(reasonFor(Screens.muse, capturedAt: "2026-10-31T16:00:00Z", zone: timeZone("America/Los_Angeles")) == "Weekly limit resets today, but the screen didn't show the time.")
    }

    @Test
    func resetTooFarForTheWindowGoesToReview() {
        // A weekly limit cannot reset 26 days out: the date was misread.
        #expect(reasonFor(Screens.gemini, capturedAt: "2026-06-30T10:00:00Z") == "The reset date for Weekly limit looks too far away to be right.")
    }

    @Test
    func anotherAppListingClaudeModelsGoesToReview() {
        #expect(reasonFor(Screens.resellerUsage, capturedAt: "2026-11-30T17:00:00Z") == "This looks like Claude, but Demeter isn't sure.")
    }

    @Test
    func aSentenceInAChatGoesToReview() {
        // The reason is stored while the screenshot waits, so it never quotes the sentence.
        #expect(reasonFor(Screens.claudeChat, capturedAt: "2026-11-30T17:00:00Z") == "Some of the text didn't read like a limit.")
    }

    @Test
    func numbersTheScreenSaysAreOldAreDatedFromThenAndAResetSinceGoesToReview() throws {
        // Gemini fetched these 40 minutes before the screenshot, before its 11:24 PM reset.
        let stale = Screens.gemini.replacing("Updated just now", with: line("Updated 40 min ago", 180, 520))
        let c = try #require(analyze(stale, capturedAt: "2026-07-20T23:30:00Z"))
        #expect(c.observedAt == at("2026-07-20T22:50:00Z"))
        #expect(c.windows[0].resetAt == at("2026-07-20T23:24:00Z"))
        #expect(c.needsReviewBecause == "The reset time for Current usage had already passed when this screenshot was taken.")
    }

    @Test
    func claudesWebPageDatesItselfInItsOwnWords() throws {
        let capturedAt = at("2026-07-13T18:00:00Z")
        func observed(_ age: String) throws -> Date {
            let c = try #require(ScreenImporter.analyze(Screens.claude + [line(age, 200, 1100)], capturedAt: capturedAt, zone: utc))
            expectAutomatic(.anthropic, c)
            return c.observedAt
        }
        #expect(try observed("Last updated: just now") == capturedAt)
        #expect(try observed("Last updated: less than a minute ago") == capturedAt)
        #expect(try observed("Last updated: 4 minutes ago") == capturedAt - minutes(4))
        #expect(try observed("Last updated just now") == capturedAt) // OCR lost the colon
        // An hour later its "Resets in 58 min" has passed, so a person should look.
        let hourOld = ScreenImporter.analyze(Screens.claude + [line("Last updated: about 1 hour ago", 200, 1100)], capturedAt: capturedAt, zone: utc)!
        #expect(hourOld.observedAt == capturedAt - hours(1))
        #expect(hourOld.needsReviewBecause == "The reset time for Current session had already passed when this screenshot was taken.")
    }

    @Test
    func anUnreadableScreenAgeGoesToReview() {
        let vague = Screens.gemini.replacing("Updated just now", with: line("Updated yesterday", 180, 520))
        #expect(reasonFor(vague, capturedAt: "2026-07-20T10:03:00Z") == "Couldn't tell how old these numbers are.")
    }

    @Test
    func aResetGivenOnlyInDaysGoesToReview() throws {
        let roughly = Screens.perplexity.replacing("Resets", with: line("Resets in 2 days", 260, 600))
        let c = try #require(analyze(roughly, capturedAt: "2026-11-30T17:00:00Z", zone: timeZone("America/New_York")))
        #expect(c.needsReviewBecause == "The screen only said roughly when Weekly limit resets.")
        // What Review offers is the day alone, at its local midnight: no clock time is made up.
        let w = c.windows.single
        #expect(w.resetAt == at("2026-12-02T05:00:00Z")) // Wed Dec 2, 00:00 EST
        #expect(!(w.resetTimeShown))
    }

    @Test
    func reviewCandidatesKeepWhatWasRead() throws {
        let c = try #require(analyze(Screens.chatgptWithWeeklyReset, capturedAt: "2026-07-15T11:01:00Z"))
        #expect(c.provider == .openai)
        #expect(c.windows.count == 3)
        #expect(false == c.needsReviewBecause!.isEmpty)
    }
}
