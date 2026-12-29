import Foundation
import Testing
@testable import DemeterCore

struct PasteParserTests {
    private let zone = timeZone("America/Los_Angeles")
    private let now = at("2026-10-27T22:00:00Z") // Tue Oct 27, 3:00 PM

    private func parse(_ text: String) -> PasteParser.Result { PasteParser.parse(text, now: now, zone: zone) }

    @Test("pasted whole days name a day, the same way a screenshot does")
    func wholeDaysNameADay() {
        let r = parse("Weekly limit 40% used, resets in 2 days")
        #expect(r.reset == ParsedReset(at: at("2026-10-29T07:00:00Z"), timeShown: false))
        #expect(r.percent == 40)
        #expect(r.isLeft == false)
        #expect(r.kind == .weekly)
    }

    @Test("hours, minutes or a date with a time make it an exact moment")
    func exactMoments() {
        #expect(parse("62% used · resets in 2 days 4 hours").reset == ParsedReset(at: now + hours(52), timeShown: true))
        #expect(parse("resets in 58 min").reset == ParsedReset(at: now + minutes(58), timeShown: true))
        #expect(parse("88% remaining\nResets Oct 31, 2026 9:00 AM").reset == ParsedReset(at: at("2026-10-31T16:00:00Z"), timeShown: true))
    }

    @Test("a decimal is rounded, not cut to its last digits")
    func decimals() {
        #expect(parse("99.5% used") == .init(percent: 99, isLeft: false, reset: nil, kind: nil))
        #expect(parse("12,3% left") == .init(percent: 12, isLeft: true, reset: nil, kind: nil))
    }

    @Test("nothing is assumed that the text does not say")
    func nothingIsAssumed() {
        let bare = parse("38%")
        #expect(bare == .init(percent: 38, isLeft: nil, reset: nil, kind: nil))
        let both = parse("62% used, 38% left")
        #expect(both.percent == 38)
        #expect(both.isLeft == true)
    }
}
