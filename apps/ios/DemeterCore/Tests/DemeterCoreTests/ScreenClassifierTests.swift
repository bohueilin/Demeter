import Foundation
import Testing
@testable import DemeterCore

struct ScreenClassifierTests {
    private func expectClearly(_ provider: Provider, _ lines: [OcrLine]) {
        let r = ScreenClassifier.classify(lines)
        #expect(r.isUsageScreen, "usage screen: \(r.signals)")
        #expect(r.provider == provider, "signals: \(r.signals)")
        #expect(r.confidence == .high, "signals: \(r.signals)")
    }

    @Test
    func realClaudeScreenIsClearlyClaude() { expectClearly(.anthropic, Screens.claude) }

    @Test
    func realChatgptScreensAreClearlyChatgpt() {
        expectClearly(.openai, Screens.chatgpt)
        expectClearly(.openai, Screens.chatgptCombined)
        expectClearly(.openai, Screens.chatgptWithWeeklyReset)
    }

    @Test
    func geminiScreensAreClearlyGemini() {
        expectClearly(.google, Screens.gemini)
        expectClearly(.google, Screens.geminiUk)
    }

    @Test
    func perplexityScreenIsClearlyPerplexity() { expectClearly(.perplexity, Screens.perplexity) }

    @Test
    func museScreenIsClearlyMuse() { expectClearly(.muse, Screens.muse) }

    @Test
    func lookAlikesAreNotUsageScreens() {
        [Screens.battery, Screens.storage, Screens.chatBubble, Screens.shopping, Screens.statusBarOnly]
            .forEach { screen in
                let r = ScreenClassifier.classify(screen)
                #expect(!(r.isUsageScreen), "signals: \(r.signals)")
                #expect(r.confidence == .low)
            }
    }

    @Test
    func aPhraseSeveralAppsShareNamesNoApp() {
        [Screens.unbrandedWeekly, Screens.museUnbranded].forEach { screen in
            let r = ScreenClassifier.classify(screen)
            #expect(r.isUsageScreen)
            #expect(r.provider == nil, "signals: \(r.signals)")
            #expect(r.confidence == .low)
        }
    }

    @Test
    func anAppNameAloneIsOnlyABestGuess() {
        let r = ScreenClassifier.classify(Screens.unbrandedWeekly + [line("Claude", 200, 150)])
        #expect(r.provider == .anthropic)
        #expect(r.confidence == .low)
    }

    @Test
    func repeatedWordsAndOneLineCountOnce() {
        let claudeThrice = [line("Claude", 200, 100), line("Claude", 200, 150), line("Claude", 200, 200)]
        #expect(ScreenClassifier.classify(Screens.unbrandedWeekly + claudeThrice).confidence == .low)

        // "Muse tokens" names the app and a Muse phrase, but it is still one line of evidence.
        let oneLine = ScreenClassifier.classify(Screens.unbrandedWeekly + [line("Muse tokens", 200, 150)])
        #expect(oneLine.provider == .muse)
        #expect(oneLine.confidence == .low)

        // ...and the same line again is not a second one.
        let museTwice = [line("Muse tokens", 200, 150), line("Muse tokens", 200, 200)]
        #expect(ScreenClassifier.classify(Screens.unbrandedWeekly + museTwice).confidence == .low)
        let sonnetTwice = [line("Claude Sonnet 4.5", 200, 150), line("Claude Sonnet 4.5", 200, 200)]
        #expect(ScreenClassifier.classify(Screens.unbrandedWeekly + sonnetTwice).confidence == .low)
    }

    @Test
    func brandAndModelNamesWithoutTheAppsOwnUsageWordsAreLow() {
        let r = ScreenClassifier.classify(Screens.resellerUsage)
        #expect(r.isUsageScreen)
        #expect(r.provider == .anthropic)
        #expect(r.confidence == .low, "signals: \(r.signals)")
    }

    @Test
    func demetersOwnScreensAreNotUsageScreens() {
        Screens.demeterOwn.forEach { screen in
            let r = ScreenClassifier.classify(screen)
            #expect(!(r.isUsageScreen), "signals: \(r.signals)")
            #expect(r.provider == nil)
            #expect(r.signals.first?.hasPrefix("Demeter's own screen") == true, "\(r.signals)")
        }
        // The providers' own wording, Codex's terminal included, is not mistaken for Demeter's.
        let codexTerminal = [line("Codex", 200, 200), line("5h limit: 62% left (resets 15:50)", 400, 300)]
        [Screens.claude, Screens.gemini, Screens.geminiUk, Screens.chatgpt, Screens.perplexity, Screens.muse, Screens.codex, codexTerminal]
            .forEach { #expect(ScreenClassifier.classify($0).isUsageScreen, "\(ScreenClassifier.classify($0).signals)") }
    }

    @Test
    func aMacScreenshotsFileNameIsNotDemetersAge() {
        expectClearly(.anthropic, Screens.claude + [line("Screenshot 2026-12-28 at 9.14.22 AM", 900, 1200)])
        for age in ["Screenshot 25 min ago", "From your Mac 3h 5m ago", "Pasted yesterday", "Typed in 6 days ago", "Screenshot just now",
                    "No new numbers from your Mac since Friday.", "Updated from your Mac: Weekly limit 40% left."] {
            #expect(!ScreenClassifier.classify(Screens.claude + [line(age, 900, 1200)]).isUsageScreen, "\(age)")
        }
    }

    @Test
    func codexScreenIsClearlyOpenAi() { expectClearly(.openai, Screens.codex) }

    @Test
    func anotherAppsOwnWordsMakeItLow() {
        let r = ScreenClassifier.classify(Screens.claude + [line("ChatGPT", 200, 1000)])
        #expect(r.provider == .anthropic) // still the best guess
        #expect(r.confidence == .low)
    }

    @Test
    func aTieNamesNoApp() {
        let r = ScreenClassifier.classify(
            [
                line("All models", 180, 628),     // Claude
                line("24% used", 780, 628),
                line("Full reset", 130, 720),     // ChatGPT
            ]
        )
        #expect(r.isUsageScreen)
        #expect(r.provider == nil)
        #expect(r.confidence == .low)
    }

    @Test
    func strongWordsWithoutAUsageFigureAreNotAUsageScreen() {
        let chat = [
            line("Claude", 300, 120),
            line("Opus", 300, 180),
            line("Current session ends when you close the tab", 400, 600),
            line("We cut prices 50% across all models", 400, 700)
        ]
        let r = ScreenClassifier.classify(chat)
        #expect(!(r.isUsageScreen))
        #expect(r.provider == .anthropic)
        #expect(r.confidence == .low)
    }

    @Test
    func matchingIgnoresCaseButNotPartsOfWords() {
        expectClearly(.anthropic, Screens.unbrandedWeekly + [line("CLAUDE", 200, 100), line("ALL MODELS", 200, 150)])

        let museum = ScreenClassifier.classify(Screens.unbrandedWeekly + [line("Museum pass", 200, 100), line("Musement", 200, 150)])
        #expect(museum.provider == nil)
    }

    @Test
    func signalsSayWhatWasFound() {
        let r = ScreenClassifier.classify(Screens.claude)
        #expect(r.signals.contains("usage figure: 84% used"), "\(r.signals)")
        #expect(r.signals.contains("reset or limit wording: Resets in 58 min"), "\(r.signals)")
        #expect(r.signals.contains("Claude +3: fable"), "\(r.signals)")
        #expect(r.signals.contains("Claude +2: current session"), "\(r.signals)")

        let battery = ScreenClassifier.classify(Screens.battery)
        #expect(battery.signals.contains("no percentage saying used, left or remaining"), "\(battery.signals)")
    }
}
