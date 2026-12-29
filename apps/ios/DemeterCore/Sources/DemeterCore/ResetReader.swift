import Foundation

/// Reads when a limit resets from the page's words. Nil whenever that would take a guess.
enum ResetReader {

    // At most four digits each: a real reset is never 10,000 days away, and a bigger number could
    // overflow the date arithmetic. A longer one is simply not read as a reset.
    private static let relative = Pattern(
        #"in\s+(?:(\d{1,4})\s*(?:days?|d)\b)?\s*(?:(\d{1,4})\s*(?:hours?|hrs?|h)\b)?\s*(?:(\d{1,4})\s*(?:minutes?|mins?|min|m)\b)?"#
    )
    /// "3:50 PM", "11:24 p.m.", "19:18", "3pm". Bare numbers match too; `minuteOfDay` skips those.
    private static let time = Pattern(#"(\d{1,2})(?::(\d{2}))?\s*(?:([ap])\.?\s?m\b\.?)?"#)
    /// "at …", "5:2…", "3pm", "noon" mean the page showed a time, even when it can't be read.
    private static let claimsTime = Pattern(#"\bat\b|\d:\d|\d\s*[ap]\.?\s?m\b|\bnoon\b|\bmidnight\b"#)
    private static let month =
        #"(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)\.?"#
    /// "Jul 21, 2026 3:50 PM", "October 31".
    private static let monthDay = Pattern(#"\b"# + month + #"\s+(\d{1,2})\b(?:,?\s*(\d{4}))?"#)
    /// "27 Aug at 10:18", as Gemini writes it where the day comes first. Never the minutes of a time:
    /// "19:30 Dec 31" is not 30 Dec.
    private static let dayMonth = Pattern(#"(?<![:\d])(\d{1,2})\s+"# + month + #"\b(?:,?\s*(\d{4}))?"#)
    /// Whole words only, so "monthly" is not Monday.
    private static let weekday = Pattern(#"\b(mon|tue|wed|thu|fri|sat|sun)(?:day|sday|nesday|rsday|urday|s|rs?)?\b"#)

    private static let months = ["jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec"]
    private static let weekdays = ["sun", "mon", "tue", "wed", "thu", "fri", "sat"]

    static func read(_ text: String, now: Date, zone: TimeZone) -> ParsedReset? {
        if text.has("in "), let reset = readRelative(text, now: now, zone: zone) { return reset }

        let minute = minuteOfDay(text)
        // "at 5:2A PM": a time was shown but can't be read; no reset beats a guessed midnight.
        if minute == nil && claimsTime.matches(text) { return nil }

        let day: Date
        if dayMonth.matches(text) || monthDay.matches(text) {
            guard let date = calendarDay(text, minute: minute ?? 0, now: now, zone: zone) else { return nil }
            day = date
        } else if text.has("tomorrow") {
            day = zone.startOfDay(now, plusDays: 1)
        } else if text.has("today") {
            day = zone.startOfDay(now)
        } else {
            return minute.map { ParsedReset(at: next(minute: $0, weekday: weekdayNumber(text), now: now, zone: zone), timeShown: true) }
        }
        guard let minute else { return ParsedReset(at: day, timeShown: false) }
        return ParsedReset(at: zone.moment(onDayOf: day, minute: minute), timeShown: true)
    }

    /// "in 58 min", "in 3 hours 40 minutes". Whole days alone ("in 2 days") name a day, not a time:
    /// never now + 48 hours, with a clock time nobody gave.
    private static func readRelative(_ text: String, now: Date, zone: TimeZone) -> ParsedReset? {
        guard let found = relative.first(text) else { return nil }
        let (days, hours, minutes) = (found.groups[1].flatMap { Int($0) } ?? 0, found.groups[2].flatMap { Int($0) }, found.groups[3].flatMap { Int($0) })
        if days > 0 && hours == nil && minutes == nil {
            return ParsedReset(at: zone.startOfDay(now, plusDays: days), timeShown: false)
        }
        let wait = TimeInterval(days) * .day + TimeInterval(hours ?? 0) * .hour + TimeInterval(minutes ?? 0) * .minute
        return wait == 0 ? nil : ParsedReset(at: now + wait, timeShown: true)
    }

    /// The next time a clock shows `minute`, on `weekday` (Sunday is 1) if the page named one.
    private static func next(minute: Int, weekday: Int?, now: Date, zone: TimeZone) -> Date {
        let today = zone.calendar.component(.weekday, from: now)
        let daysAhead = weekday.map { ($0 - today + 7) % 7 } ?? 0
        let target = zone.moment(onDayOf: zone.startOfDay(now, plusDays: daysAhead), minute: minute)
        return target > now ? target : zone.adding(days: weekday == nil ? 1 : 7, to: target)
    }

    private static func calendarDay(_ text: String, minute: Int, now: Date, zone: TimeZone) -> Date? {
        let dayFirst = dayMonth.first(text)
        guard let found = dayFirst ?? monthDay.first(text),
              let day = found.groups[dayFirst == nil ? 2 : 1].flatMap({ Int($0) }),
              let name = found.groups[dayFirst == nil ? 1 : 2],
              let month = months.firstIndex(of: String(name.lowercased().prefix(3))) else { return nil }
        return nearestDay(month: month + 1, day: day, year: found.groups[3].flatMap { Int($0) }, minute: minute, now: now, zone: zone)
    }

    /// The start of that day. Without a year, the one of last, this or next year that puts it closest
    /// to `now`, so an old page reads as a reset that has passed, not one a year away.
    static func nearestDay(month: Int, day: Int, year: Int?, minute: Int, now: Date, zone: TimeZone) -> Date? {
        let thisYear = zone.calendar.component(.year, from: now)
        func distance(_ date: Date) -> TimeInterval { abs(zone.moment(onDayOf: date, minute: minute).timeIntervalSince(now)) }
        return (year.map { [$0] } ?? [thisYear - 1, thisYear, thisYear + 1])
            .compactMap { zone.startOfDay(year: $0, month: month, day: day) }
            .min { distance($0) < distance($1) }
    }

    private static func weekdayNumber(_ text: String) -> Int? {
        weekday.first(text)?.groups[1].flatMap { weekdays.firstIndex(of: $0.lowercased()) }.map { $0 + 1 }
    }

    /// Minutes past midnight of the first clock time; nil when there is none or it can't exist.
    private static func minuteOfDay(_ text: String) -> Int? {
        guard let found = time.all(text).first(where: { $0.groups[2] != nil || $0.groups[3] != nil }),
              var hour = found.groups[1].flatMap({ Int($0) }) else { return nil }
        let minute = found.groups[2].flatMap { Int($0) } ?? 0
        if let half = found.groups[3]?.lowercased() {
            guard (1...12).contains(hour) else { return nil }
            hour = hour % 12 + (half == "p" ? 12 : 0)
        }
        return (0...23).contains(hour) && (0...59).contains(minute) ? hour * 60 + minute : nil
    }
}
