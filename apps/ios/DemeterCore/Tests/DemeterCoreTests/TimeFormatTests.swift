import Foundation
import Testing
@testable import DemeterCore

private let la = timeZone("America/Los_Angeles")

struct TimeFormatTests {
    /// "2026-11-03T12:00" on a clock in Los Angeles.
    private func local(_ time: String) -> Date {
        let clock = DateFormatter()
        clock.locale = Locale(identifier: "en_US_POSIX")
        clock.timeZone = la
        clock.dateFormat = time.count == 16 ? "yyyy-MM-dd'T'HH:mm" : "yyyy-MM-dd'T'HH:mm:ss"
        return clock.date(from: time)!
    }

    private func until(_ reset: String, now: String, timeShown: Bool = true) -> String {
        TimeFormat.untilReset(local(reset), timeShown: timeShown, now: local(now), zone: la)
    }

    @Test("reminder times are written out, the reset itself last")
    func leads() {
        #expect(TimeFormat.leadsDescription([0, 24 * 60, 3 * 24 * 60]) == "3 days, 1 day before · when it resets")
        #expect(TimeFormat.leadsDescription([0]) == "when it resets")
        #expect(TimeFormat.leadsDescription([60]) == "1 hour before")
        #expect(TimeFormat.leadsDescription([]) == "")
        #expect(TimeFormat.leadPhrase(90) == "90 minutes")
    }

    @Test("under a day away a reset is a countdown, further off it is a day")
    func countdownOrDay() {
        #expect(until("2026-11-03T12:45", now: "2026-11-03T12:00") == "in 45 min")
        #expect(until("2026-11-03T21:20", now: "2026-11-03T12:00") == "in 9h 20m")
        #expect(until("2026-11-04T13:31", now: "2026-11-03T12:00") == "tomorrow, 1:31 PM")
        #expect(until("2026-11-10T13:31", now: "2026-11-03T12:00") == "Nov 10, in 7 days")
        #expect(until("2026-11-03T11:00", now: "2026-11-03T12:00") == "already passed")
    }

    @Test("days are counted on the calendar, so the count agrees with the weekday beside it")
    func calendarDays() {
        // 5 days and 3 hours away, but six midnights: Sunday evening to Saturday is "in 6 days".
        #expect(until("2026-11-07T01:00", now: "2026-11-01T22:00") == "Sat, in 6 days")
        // Across the change from daylight saving time.
        #expect(until("2026-11-02T09:00", now: "2026-10-31T21:00") == "Mon, in 2 days")
    }

    @Test("a day-only reset counts in days, never down to midnight")
    func dayOnly() {
        func day(_ now: String) -> String { until("2026-10-31T00:00", now: now, timeShown: false) }
        #expect(day("2026-10-29T15:00") == "Sat, in 2 days")
        #expect(day("2026-10-30T23:30") == "tomorrow")
        // Past midnight but still the reset day: the reset may be hours away, not "passed".
        #expect(day("2026-10-31T09:00") == "today")
        #expect(day("2026-11-01T08:00") == "already passed")
    }

    @Test("an age is given in the largest unit that is still true")
    func age() {
        func ago(_ past: String) -> String { TimeFormat.agoPhrase(local(past), now: local("2026-11-03T12:00"), zone: la) }
        #expect(ago("2026-11-03T11:59:30") == "just now")
        #expect(ago("2026-11-03T11:35") == "25 min ago")
        #expect(ago("2026-11-03T08:55") == "3h 5m ago")
        #expect(ago("2026-11-02T09:00") == "yesterday")
        #expect(ago("2026-11-01T22:00") == "2 days ago")
    }

    @Test("a reset the screen gave only a day for never shows a clock time")
    func noMadeUpTime() {
        let inTwoDays = at("2026-12-02T17:43:00Z")
        #expect(TimeFormat.parsedResetLabel(inTwoDays, timeShown: false, zone: .gmt) == "Dec 2, 2026 · time not shown")
        #expect(TimeFormat.parsedResetLabel(inTwoDays, timeShown: true, zone: .gmt) == "Dec 2, 2026 5:43 PM")
    }
}
