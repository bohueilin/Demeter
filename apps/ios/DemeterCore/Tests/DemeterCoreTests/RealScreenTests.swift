import Foundation
import Testing
@testable import DemeterCore

/// Two pages read from a real phone, with the positions they had there.
struct RealScreenTests {
    private let zone = timeZone("America/Los_Angeles")

    /// Muse's Settings screen, 2026-12-23. The usage row sits at the top and Muse's name appears
    /// nowhere, so its own menu entries are what identify it.
    @Test("Muse's settings screen applies on its own as the weekly limit")
    func museSettings() throws {
        let screen = [
            OcrLine("Settings", left: 458, top: 228, right: 622, bottom: 280),
            OcrLine("Free plan", left: 78, top: 434, right: 254, bottom: 486),
            OcrLine("24% used", left: 859, top: 440, right: 1002, bottom: 480),
            OcrLine("Weekly limit resets on Dec 24", left: 78, top: 491, right: 505, bottom: 531),
            OcrLine("Upgrade", left: 78, top: 659, right: 1002, bottom: 711),
            OcrLine("Connectors", left: 186, top: 845, right: 408, bottom: 897),
            OcrLine("Wallet", left: 186, top: 1004, right: 305, bottom: 1056),
            OcrLine("Secure credentials store", left: 186, top: 1163, right: 648, bottom: 1215),
            OcrLine("Permissions", left: 186, top: 1322, right: 417, bottom: 1374),
            OcrLine("Messaging channels", left: 186, top: 1481, right: 572, bottom: 1533),
            OcrLine("Devices", left: 186, top: 1640, right: 338, bottom: 1692),
            OcrLine("Notifications", left: 186, top: 1836, right: 425, bottom: 1888),
            OcrLine("Appearance", left: 186, top: 1995, right: 417, bottom: 2047),
            OcrLine("Browser", left: 186, top: 2154, right: 342, bottom: 2206),
            OcrLine("Voice and avatar", left: 186, top: 2313, right: 500, bottom: 2365),
        ]
        let read = try #require(ScreenImporter.analyze(screen, capturedAt: at("2026-12-23T18:00:00Z"), zone: zone))
        #expect(read.provider == .muse)
        #expect(read.needsReviewBecause == nil)
        let w = read.windows.single
        #expect(w.label == "Weekly limit")
        #expect(w.kind == .weekly)
        #expect(w.remainingPercent == 76)
        #expect(w.reset == ParsedReset(at: at("2026-12-24T08:00:00Z"), timeShown: false))
    }

    /// The Claude app's Usage screen, 2026-12-01, right after the weekly reset: a weekly "All models"
    /// row plus "Limit resets" and "Credits" sections that are not limits.
    @Test("the Claude app's usage screen applies on its own with only the weekly row")
    func claudeApp() throws {
        func line(_ text: String, _ cx: Double, _ cy: Double) -> OcrLine {
            let half = max(60, Double(text.count) * 22) / 2
            return OcrLine(text, left: max(0, cx - half), top: cy - 22, right: min(1080, cx + half), bottom: cy + 22)
        }
        let screen = [
            line("10:01", 132, 80),
            line("Usage", 540, 238),
            line("Weekly limits", 171, 382),
            line("All models", 426, 487),
            line("0% used", 869, 489),
            line("Resets Tue 9:59 AM", 201, 599),
            line("Limit resets", 159, 727),
            line("Fable reset · 2", 191, 827),
            line("Reset for free", 864, 856),
            line("First expires Mar 8", 214, 902),
            line("Weekly reset · 2", 211, 1002),
            line("Reset for free", 864, 1031),
            line("First expires Dec 10", 222, 1063),
            line("Each button uses the reset that expires first.", 385, 1151),
            line("Credits", 122, 1239),
            line("Usage credits", 190, 1324),
            line("Turn on usage credits to keep using Claude if you hit a plan limit. Learn more.", 470, 1411),
            line("Monthly spend limit", 450, 1557),
            line("20 credits", 927, 1559),
            line("Current balance", 214, 1701),
            line("0 credits", 706, 1703),
        ]
        let read = try #require(ScreenImporter.analyze(screen, capturedAt: at("2026-12-01T18:01:33Z"), zone: zone))
        #expect(read.provider == .anthropic)
        #expect(read.needsReviewBecause == nil)
        let w = read.windows.single
        #expect(w.label == "All models")
        #expect(w.kind == .weekly)
        #expect(w.remainingPercent == 100)
        // "Tue 9:59 AM" seen two minutes after this week's reset means next Tuesday.
        #expect(w.resetAt == at("2026-12-08T17:59:00Z"))
    }

    @Test("a page in Vision's normalized coordinates reads the same, curly apostrophe included")
    func normalizedCoordinates() {
        let now = at("2026-07-13T18:00:00Z")
        let page = Screens.claude.map {
            OcrLine(
                $0.text.replacingOccurrences(of: "'", with: "\u{2019}"),
                left: $0.left / 1080, top: $0.top / 2400, right: $0.right / 1080, bottom: $0.bottom / 2400
            )
        }
        #expect(ScreenImporter.analyze(page, capturedAt: now, zone: .gmt) == ScreenImporter.analyze(Screens.claude, capturedAt: now, zone: .gmt))
    }
}
