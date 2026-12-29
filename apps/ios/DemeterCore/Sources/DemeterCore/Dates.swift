import Foundation

extension TimeInterval {
    static let minute: TimeInterval = 60
    static let hour: TimeInterval = 3_600
    static let day: TimeInterval = 86_400
}

extension Date {
    var epochSecond: Int { Int(timeIntervalSince1970.rounded(.down)) }

    /// Saved times keep whole seconds, so the same reading always compares equal.
    var wholeSeconds: Date { Date(timeIntervalSince1970: TimeInterval(epochSecond)) }
}

/// Calendar days in a time zone. Always Gregorian: the pages Demeter reads are, whatever calendar
/// the phone is set to.
extension TimeZone {
    var calendar: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = self
        return calendar
    }

    func startOfDay(_ date: Date, plusDays days: Int = 0) -> Date {
        calendar.startOfDay(for: adding(days: days, to: date))
    }

    /// The same clock time, `days` later on the calendar.
    func adding(days: Int, to date: Date) -> Date {
        calendar.date(byAdding: .day, value: days, to: date)!
    }

    /// Midnights between two moments: 0 on the same day, negative when `end` is on an earlier one.
    func days(from start: Date, to end: Date) -> Int {
        dayNumber(end) - dayNumber(start)
    }

    private func dayNumber(_ date: Date) -> Int {
        Int(((date.timeIntervalSince1970 + TimeInterval(secondsFromGMT(for: date))) / .day).rounded(.down))
    }

    func minuteOfDay(_ date: Date) -> Int {
        let parts = calendar.dateComponents([.hour, .minute], from: date)
        return parts.hour! * 60 + parts.minute!
    }

    /// `minute` minutes past midnight by the clock, on the day of `date`.
    func moment(onDayOf date: Date, minute: Int) -> Date {
        var parts = calendar.dateComponents([.year, .month, .day], from: date)
        parts.hour = minute / 60
        parts.minute = minute % 60
        return calendar.date(from: parts)!
    }

    /// Nil when there is no such day, like February 30.
    func startOfDay(year: Int, month: Int, day: Int) -> Date? {
        guard let date = calendar.date(from: DateComponents(year: year, month: month, day: day)) else { return nil }
        // Calendar rolls an impossible day over into the next month.
        let parts = calendar.dateComponents([.month, .day], from: date)
        return parts.month == month && parts.day == day ? date : nil
    }

    /// Midnight here, on the calendar day that began at `midnight` where the clock was `offset` seconds
    /// ahead of GMT.
    func sameDay(as midnight: Date, offset: Int) -> Date {
        let day = TimeZone.gmt.calendar.dateComponents([.year, .month, .day], from: midnight + TimeInterval(offset))
        return calendar.date(from: day)!
    }

    /// Fixed English wording ("Jul 21, 2026 3:50 PM"), whatever the phone's language or 24-hour setting.
    func format(_ date: Date, _ pattern: String) -> String {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.calendar = calendar
        formatter.timeZone = self
        formatter.dateFormat = pattern
        return formatter.string(from: date)
    }
}
