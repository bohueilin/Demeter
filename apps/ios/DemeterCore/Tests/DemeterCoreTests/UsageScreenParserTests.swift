import Foundation
import Testing
@testable import DemeterCore

private let now = at("2026-07-13T18:00:00Z") // a Monday
private let zone = timeZone("UTC")

struct UsageScreenParserTests {
    /// One "Weekly limit" row with this reset line, captured at `at`.
    private func weeklyRow(_ reset: String, _ at: Date = now) -> ParsedWindow {
        UsageScreenParser.parse([line("Weekly limit", 190, 320), line("40% used", 800, 320), line(reset, 260, 400)], now: at, zone: zone).single
    }

    @Test
    func detectsThreeWindows() {
        #expect(UsageScreenParser.parse(Screens.claude, now: now, zone: zone).count == 3)
    }

    @Test
    func currentSessionParsedAsUsedWithRelativeReset() {
        let w = UsageScreenParser.parse(Screens.claude, now: now, zone: zone)[0]
        #expect(w.label == "Current session")
        #expect(w.kind == .session)
        #expect(w.usedPercent == 84)
        #expect(w.remainingPercent == 16)      // "% used" → remaining is the complement
        #expect(w.resetAt != nil)                  // "in 58 min" resolves to a time
    }

    @Test
    func allModelsParsedWithWeekdayReset() {
        let w = UsageScreenParser.parse(Screens.claude, now: now, zone: zone)[1]
        #expect(w.label == "All models")
        #expect(w.kind == .weekly)
        #expect(w.usedPercent == 24)
        #expect(w.remainingPercent == 76)
        #expect(w.resetAt != nil)                  // "Tue 10:59 AM" resolves to next Tuesday
    }

    @Test
    func fableOnlyIsZeroUsedWithNoReset() {
        let w = UsageScreenParser.parse(Screens.claude, now: now, zone: zone)[2]
        #expect(w.label == "Fable only")
        #expect(w.usedPercent == 0)
        #expect(w.remainingPercent == 100)     // 0% used → fully available
        #expect(w.resetAt == nil)                     // "You haven't used ... yet" has no time
    }

    @Test
    func parsesGeminiUsageScreen() {
        let windows = UsageScreenParser.parse(Screens.gemini, now: now, zone: zone)
        #expect(windows.count == 2)

        let current = windows.first { $0.label.has("current") }!
        #expect(current.kind == .session)
        #expect(current.usedPercent == 11)
        #expect(current.remainingPercent == 89)
        #expect(current.resetAt != nil) // "at 11:24 PM" today

        let weekly = windows.first { $0.label.has("weekly") }!
        #expect(weekly.kind == .weekly)
        #expect(weekly.usedPercent == 9)
        #expect(weekly.remainingPercent == 91)
        #expect(weekly.resetAt == at("2026-07-26T17:24:00Z")) // "July 26 at 5:24 PM"
        #expect(weekly.resetTimeShown)
    }

    @Test
    func ignoresStrayPercentageWithNoRealLabel() {
        // Browser chrome noise: a ":D" tab icon misread as "D)" and a stray "2%" nearby.
        let noisy = [
            line("D)", 800, 235),
            line("2%", 860, 235)
        ] + Screens.chatgptWithWeeklyReset
        let windows = UsageScreenParser.parse(noisy, now: now, zone: zone)
        // No phantom "D)" window — still just the weekly limit + 2 reset checkpoints.
        #expect(windows.count == 3)
        #expect(!windows.contains { $0.label.contains("D)") })
        #expect(windows[0].label.hasPrefix("Weekly usage limit"))
    }

    @Test
    func chatgptWeeklyLimitGetsItsOwnMonthNameReset() {
        let windows = UsageScreenParser.parse(Screens.chatgptWithWeeklyReset, now: now, zone: zone)
        #expect(windows.count == 3)

        let weekly = windows[0]
        #expect(weekly.label.hasPrefix("Weekly usage limit"))
        #expect(weekly.remainingPercent == 99)
        // "Jul 21, 2026 3:50 PM" resolves precisely.
        #expect(weekly.resetAt == at("2026-07-21T15:50:00Z"))

        // The two "Full reset" checkpoints stay separate, no capacity, after the weekly reset.
        let resets = Array(windows.dropFirst(1))
        #expect(resets.count == 2)
        resets.forEach { #expect($0.remainingPercent == nil); #expect($0.resetAt != nil) }
        #expect(weekly.resetAt! < resets[0].resetAt!)
    }

    // MARK: Pasted text (copied from Claude's settings page)

    private let pasted = """
        Plan usage limits
        Max (20x)
        Current session
        Starts when a message is sent
        0% used
        Weekly limits
        Learn more about usage limits
        All models
        Resets Thu 4:59 PM
        51% used
        Fable
        Resets Thu 4:59 PM
        92% used
        """

    @Test
    func chatgptCombinedLineStillCapturesWeeklyLimit() {
        let windows = UsageScreenParser.parse(Screens.chatgptCombined, now: now, zone: zone)
        // Weekly limit + two reset checkpoints, kept separate.
        #expect(windows.count == 3)
        #expect(windows[0].label.hasPrefix("Weekly usage limit"))
        #expect(windows[0].remainingPercent == 100)
        windows.dropFirst(1).forEach {
            #expect($0.remainingPercent == nil)          // reset checkpoints carry no percentage
            #expect($0.resetAt != nil)
        }
    }

    @Test
    func chatgptSeparatesWeeklyLimitFromResetCheckpoints() {
        let windows = UsageScreenParser.parse(Screens.chatgpt, now: now, zone: zone)
        // 1 weekly limit (capacity) + 2 reset checkpoints (dates) — NOT folded together.
        #expect(windows.count == 3)

        let weekly = windows[0]
        #expect(weekly.label.hasPrefix("Weekly usage limit"))
        #expect(weekly.usedPercent == 0)          // "100% remaining" → 0% used
        #expect(weekly.remainingPercent == 100)

        let resets = Array(windows.dropFirst(1))
        #expect(resets.count == 2)
        resets.forEach {
            #expect($0.remainingPercent == nil)          // a reset is a date, not a capacity
            #expect($0.resetAt != nil)
            #expect($0.label.has("reset"))
        }
        #expect(resets[0].resetAt! < resets[1].resetAt!) // 8/11 before 8/12
    }

    @Test
    func parsesPastedTextIntoThreeWindows() {
        let windows = UsageScreenParser.parseText(pasted, now: now, zone: zone)
        #expect(windows.count == 3)

        #expect(windows[0].label == "Current session")
        #expect(windows[0].kind == .session)
        #expect(windows[0].usedPercent == 0)
        #expect(windows[0].remainingPercent == 100)
        #expect(windows[0].resetAt == nil)               // "Starts when a message is sent" — no time

        #expect(windows[1].label == "All models")
        #expect(windows[1].usedPercent == 51)
        #expect(windows[1].remainingPercent == 49)
        #expect(windows[1].resetAt != nil)            // "Thu 4:59 PM"

        #expect(windows[2].label == "Fable")
        #expect(windows[2].usedPercent == 92)
        #expect(windows[2].remainingPercent == 8)
        #expect(windows[2].resetAt != nil)
    }

    @Test
    func pastedResetBelongsToTheLimitItStandsWith() {
        func read(_ text: String) -> [ParsedWindow] { UsageScreenParser.parseText(text, now: now, zone: zone) }
        // ChatGPT and Gemini write the reset under the amount, and an amount may be cut in two.
        let codex = read("""
            5 hour usage limit
            62%
            remaining
            Resets 7:50 PM
            Weekly usage limit
            88% remaining
            Resets Jul 21, 2026 9:00 AM
            Usage limit resets
            Full reset
            Expires 8/11
            """)
        #expect(codex.map(\.label) == ["5 hour usage limit", "Weekly usage limit"])
        #expect(codex.map(\.remainingPercent) == [62, 88])
        #expect(codex.map(\.resetAt) == [at("2026-07-13T19:50:00Z"), at("2026-07-21T09:00:00Z")])
        // The last limit has no reset of its own: it never borrows another one's.
        let gemini = read("Current usage\n11% used\nResets at 7:50 PM\nWeekly limit\n9% used")
        #expect(gemini.map(\.label) == ["Current usage", "Weekly limit"])
        #expect(gemini.map(\.remainingPercent) == [89, 91])
        #expect(gemini.map(\.resetAt) == [at("2026-07-13T19:50:00Z"), nil])
        // A bare number could be either, so it is left out.
        #expect(read("Weekly limit\n62%\nResets at 7:50 PM").isEmpty)
        // Its reset is left out with it, not given to the limit above.
        let claude = read("Current session\n0% used\nAll models\n24% used\nFable only\n62%\nResets Thu 4:59 PM")
        #expect(claude.map(\.label) == ["Current session", "All models"])
        #expect(claude.map(\.remainingPercent) == [100, 76])
        #expect(claude.allSatisfy { $0.reset == nil && $0.resetText == nil })
        let chatgpt = read("5 hour usage limit\n100% remaining\nCode review\n90% remaining\nWeekly usage limit 88% remaining\nResets Jul 21, 2026 9:00 AM")
        #expect(chatgpt.map(\.label) == ["5 hour usage limit", "Code review"])
        #expect(chatgpt.map(\.remainingPercent) == [100, 90])
        #expect(chatgpt.allSatisfy { $0.reset == nil && $0.resetText == nil })
    }

    @Test("a percentage with a decimal is rounded, not cut to its last digits")
    func decimals() {
        func left(_ amount: String) -> [Int?] {
            [
                UsageScreenParser.parse([line("Weekly limit", 190, 320), line(amount, 800, 320)], now: now, zone: zone),
                UsageScreenParser.parseText("Weekly limit\n\(amount)", now: now, zone: zone),
            ].map { $0.first?.remainingPercent }
        }
        #expect(left("99.5% used") == [1, 1])
        #expect(left("0.4% left") == [1, 1])
        #expect(left("100% used") == [0, 0])
        #expect(left("99.4% used") == [1, 1])
        #expect(left("12.5% left") == [13, 13])
        #expect(left("12,3 % used") == [88, 88])
        #expect(left("24% used") == [76, 76])
        // Digits of another script are not read, and never crash Demeter.
        #expect(left("\u{662}\u{664}% used") == [nil, nil])
    }

    @Test("a curly apostrophe reads the same, in a picture and in pasted text")
    func curlyApostrophe() {
        let curly = Screens.claude.map {
            OcrLine($0.text.replacingOccurrences(of: "'", with: "\u{2019}"), left: $0.left, top: $0.top, right: $0.right, bottom: $0.bottom)
        }
        #expect(UsageScreenParser.parse(curly, now: now, zone: zone)[2].resetText == "You haven't used Fable yet")
        let pasted = UsageScreenParser.parseText("Fable only\nYou haven\u{2019}t used Fable yet\n0% used", now: now, zone: zone)
        #expect(pasted.map(\.label) == ["Fable only"])
    }

    @Test
    func aCurrentWeekIsAWeeklyLimit() {
        let windows = UsageScreenParser.parseText("Current session\n5% used\nCurrent week (all models)\n48% used", now: now, zone: zone)
        #expect(windows.map { $0.kind } == [.session, .weekly])
    }

    // MARK: Formats the Screenshot Inbox meets on Gemini, Perplexity and Muse

    @Test
    func dayFirstDatesWithTime() {
        let expected = at("2026-08-27T10:18:00Z")
        #expect(weeklyRow("Resets on 27 Aug at 10:18").resetAt == expected)
        #expect(weeklyRow("Resets 27 Aug at 10:18").resetAt == expected)
    }

    @Test
    func fullWeekdayNameWithAt() {
        // Monday 18:00 → the coming Thursday.
        #expect(weeklyRow("Resets Thursday at 3:00 PM").resetAt == at("2026-07-16T15:00:00Z"))
    }

    @Test
    func twentyFourHourTimeIsTheNextOneAfterCapture() {
        #expect(weeklyRow("Resets at 19:18").resetAt == at("2026-07-13T19:18:00Z"))
        #expect(weeklyRow("Resets at 17:18").resetAt == at("2026-07-14T17:18:00Z"))
    }

    @Test
    func tomorrowIsTheNextDayEvenWhenTheTimeIsStillAheadToday() {
        #expect(weeklyRow("Resets tomorrow at 9:00 PM").resetAt == at("2026-07-14T21:00:00Z"))
    }

    @Test
    func monthlyIsNotReadAsMonday() {
        // Captured on a Monday evening: reading "monthly" as Monday would give next Monday.
        #expect(weeklyRow("Resets monthly at 10:00 AM").resetAt == at("2026-07-14T10:00:00Z"))
    }

    @Test
    func dateWithoutTimeIsLocalMidnightAndSaysSo() {
        let la = timeZone("America/Los_Angeles")
        let w = UsageScreenParser.parse(Screens.muse, now: at("2026-10-27T19:00:00Z"), zone: la).single
        #expect(w.label == "Weekly limit")
        #expect(w.usedPercent == 37)
        #expect(w.resetAt == at("2026-10-31T07:00:00Z")) // midnight, Pacific daylight time
        #expect(!(w.resetTimeShown))
    }

    @Test
    func percentLeftIsTakenAsRemaining() {
        let w = UsageScreenParser.parse(Screens.perplexity, now: now, zone: zone).single
        #expect(w.label == "Weekly limit")
        #expect(w.remainingPercent == 63)
        #expect(w.usedPercent == 37)
        #expect(w.saysUsedOrLeft)
        #expect(w.resetAt == at("2026-07-16T15:00:00Z"))
    }

    @Test
    func bareNumberIsMarkedAsNotSayingUsedOrLeft() {
        let w = UsageScreenParser.parse([line("Weekly limit", 190, 320), line("40%", 800, 320)], now: now, zone: zone).single
        #expect(w.usedPercent == 40) // still assumed "used", but flagged
        #expect(!(w.saysUsedOrLeft))
        #expect(UsageScreenParser.parse(Screens.claude, now: now, zone: zone).allSatisfy { $0.saysUsedOrLeft })
    }

    @Test
    func updatedLinesAreNeverLabelsOrResets() {
        let orphan = [line("Updated 3 min ago", 190, 280), line("40% used", 800, 320)]
        #expect(UsageScreenParser.parse(orphan, now: now, zone: zone).isEmpty)

        let below = [line("Current usage", 200, 320), line("11% used", 780, 320), line("Updated just now", 190, 400)]
        #expect(UsageScreenParser.parse(below, now: now, zone: zone).single.resetText == nil)

        #expect(UsageScreenParser.parseText("Updated just now\n11% used", now: now, zone: zone).isEmpty)
    }

    @Test
    func relativeResetCountsFromTheNowArgument() {
        let capturedAt = at("2026-07-10T08:00:00Z")
        let session = UsageScreenParser.parse(Screens.claude, now: capturedAt, zone: zone)[0]
        #expect(session.resetAt == capturedAt + minutes(58))
    }

    @Test
    func staleDateStaysInThePastInsteadOfJumpingAYear() {
        let tenMinutesLater = at("2026-07-21T16:00:00Z")
        #expect(weeklyRow("Resets Jul 21 3:50 PM", tenMinutesLater).resetAt == at("2026-07-21T15:50:00Z"))
    }

    @Test
    func dateEarlyNextYearRollsOver() {
        let newYearsEve = at("2026-12-30T12:00:00Z")
        #expect(weeklyRow("Resets Jan 2 at 9:00 AM", newYearsEve).resetAt == at("2027-01-02T09:00:00Z"))
    }

    @Test
    func lateDecemberDateSeenInJanuaryIsLastYear() {
        let newYear = at("2027-01-02T12:00:00Z")
        #expect(weeklyRow("Resets Dec 30 at 9:00 AM", newYear).resetAt == at("2026-12-30T09:00:00Z"))
    }

    @Test
    func unreadableTimeGivesNoResetRatherThanMidnight() {
        let w = weeklyRow("Resets Jul 26 at 5:2A PM")
        #expect(w.resetAt == nil)
        #expect(w.resetText == "Resets Jul 26 at 5:2A PM")
    }

    @Test
    func dottedAmPmKeepsItsHalfOfTheDay() {
        // en-CA and en-IE write "p.m."; dropping it would put the reset 12 hours early.
        #expect(weeklyRow("Resets at 11:24 p.m.").resetAt == at("2026-07-13T23:24:00Z"))
        #expect(weeklyRow("Resets at 12:05 a.m.").resetAt == at("2026-07-14T00:05:00Z"))
    }

    @Test
    func hourOnlyTimesAreReadNotDroppedToMidnight() {
        let nov30 = at("2026-11-30T17:00:00Z")
        let threePm = weeklyRow("Resets Dec 4, 3pm", nov30)
        #expect(threePm.resetAt == at("2026-12-04T15:00:00Z"))
        #expect(threePm.resetTimeShown)
        #expect(weeklyRow("Resets Dec 4 12pm", nov30).resetAt == at("2026-12-04T12:00:00Z"))
        #expect(weeklyRow("Resets Thu 3 p.m.").resetAt == at("2026-07-16T15:00:00Z"))
    }

    @Test
    func timesDemeterCannotPlaceGiveNoReset() {
        let nov30 = at("2026-11-30T17:00:00Z")
        #expect(weeklyRow("Resets Dec 4, noon", nov30).resetAt == nil)
        #expect(weeklyRow("Resets Dec 4, 13pm", nov30).resetAt == nil)
    }

    @Test
    func anHourSpanInTheLabelIsASession() {
        let windows = UsageScreenParser.parse(Screens.codex, now: at("2026-11-30T14:00:00Z"), zone: zone)
        #expect(windows.map { $0.label } == ["5 hour usage limit", "Weekly usage limit"])
        #expect(windows.map { $0.kind } == [.session, .weekly])

        ["5h limit", "5-hour limit", "3 hrs window"].forEach { label in
            let w = UsageScreenParser.parse([line(label, 190, 320), line("40% used", 800, 320)], now: now, zone: zone).single
            #expect(w.kind == .session, "\(label)")
        }
        // Digits inside model names are not hour spans.
        ["o3 high", "GPT-4o", "Claude 3.5 Sonnet"].forEach { label in
            let w = UsageScreenParser.parse([line(label, 190, 320), line("40% used", 800, 320)], now: now, zone: zone).single
            #expect(w.kind == .weekly, "\(label)")
        }
    }

    @Test
    func aResetGivenOnlyInDaysIsThatDaysMidnightWithNoTime() {
        // "in 2 days" names a day, not a moment: stored like a bare date, as that day's local
        // midnight, never as "now + 48h", whose clock time the screen never gave.
        let days = weeklyRow("Resets in 2 days")
        #expect(days.resetAt == at("2026-07-15T00:00:00Z"))
        #expect(!(days.resetTimeShown))

        let la = timeZone("America/Los_Angeles")
        let afternoon = at("2026-10-27T22:00:00Z") // Tue Oct 27, 3:00 PM PDT
        let w = UsageScreenParser.parse([line("Weekly limit", 190, 320), line("40% used", 800, 320), line("Resets in 2 days", 260, 400)], now: afternoon, zone: la).single
        #expect(w.resetAt == at("2026-10-29T07:00:00Z")) // Thu Oct 29, 00:00 PDT
        #expect(!(w.resetTimeShown))
    }

    @Test
    func aResetGivenWithHoursKeepsItsExactTime() {
        let withHours = weeklyRow("Resets in 1 day 3 hours")
        #expect(withHours.resetAt == now + hours(27))
        #expect(withHours.resetTimeShown)
        // "0h" still states the hour: this is an exact 48 hours, not a whole-days reading.
        let zeroHours = weeklyRow("Resets in 2d 0h")
        #expect(zeroHours.resetAt == now + days(2))
        #expect(zeroHours.resetTimeShown)
    }

    @Test
    func aTypedResetIsReadAsThePageShowsIt() {
        let now = at("2026-12-24T16:00:00Z") // a Thursday
        func typed(_ text: String) -> ParsedReset? { UsageScreenParser.typedReset(text, now: now, zone: .gmt) }
        func shown(_ iso: String) -> ParsedReset { ParsedReset(at: at(iso), timeShown: true) }
        #expect(typed("Dec 26, 2026 1:31 PM") == shown("2026-12-26T13:31:00Z"))
        #expect(typed("Dec 31, 1:30 PM") == shown("2026-12-31T13:30:00Z"))
        #expect(typed("3 hr 5 min") == shown("2026-12-24T19:05:00Z"))
        #expect(typed("Resets in 3 hr 5 min") == shown("2026-12-24T19:05:00Z"))
        #expect(typed("Tue 10:59 AM") == shown("2026-12-29T10:59:00Z"))
        // The minutes of a 24-hour time are not the day.
        #expect(typed("19:30 Dec 31") == shown("2026-12-31T19:30:00Z"))
        #expect(typed("31 Dec 19:30") == shown("2026-12-31T19:30:00Z"))
        // Only a day was given, so no time of day is made up.
        #expect(typed("Dec 31") == ParsedReset(at: at("2026-12-31T00:00:00Z"), timeShown: false))
        #expect(typed("") == nil)
        #expect(typed("soon") == nil)
    }
}
