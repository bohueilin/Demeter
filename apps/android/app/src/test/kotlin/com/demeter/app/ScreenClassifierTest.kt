package com.demeter.app

import com.demeter.app.Screens.line
import com.demeter.app.data.ScreenClassifier
import com.demeter.app.data.ScreenClassifier.Confidence.HIGH
import com.demeter.app.data.ScreenClassifier.Confidence.LOW
import com.demeter.app.platform.OcrLine
import com.demeter.domain.model.Provider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenClassifierTest {

    private fun assertClearly(provider: Provider, lines: List<OcrLine>) {
        val r = ScreenClassifier.classify(lines)
        assertTrue("usage screen: ${r.signals}", r.isUsageScreen)
        assertEquals("signals: ${r.signals}", provider, r.provider)
        assertEquals("signals: ${r.signals}", HIGH, r.confidence)
    }

    @Test
    fun realClaudeScreenIsClearlyClaude() = assertClearly(Provider.ANTHROPIC, Screens.claude)

    @Test
    fun realChatgptScreensAreClearlyChatgpt() {
        assertClearly(Provider.OPENAI, Screens.chatgpt)
        assertClearly(Provider.OPENAI, Screens.chatgptCombined)
        assertClearly(Provider.OPENAI, Screens.chatgptWithWeeklyReset)
    }

    @Test
    fun geminiScreensAreClearlyGemini() {
        assertClearly(Provider.GOOGLE, Screens.gemini)
        assertClearly(Provider.GOOGLE, Screens.geminiUk)
    }

    @Test
    fun perplexityScreenIsClearlyPerplexity() = assertClearly(Provider.PERPLEXITY, Screens.perplexity)

    @Test
    fun museScreenIsClearlyMuse() = assertClearly(Provider.MUSE, Screens.muse)

    @Test
    fun lookAlikesAreNotUsageScreens() {
        listOf(Screens.battery, Screens.storage, Screens.chatBubble, Screens.shopping, Screens.statusBarOnly)
            .forEach { screen ->
                val r = ScreenClassifier.classify(screen)
                assertFalse("signals: ${r.signals}", r.isUsageScreen)
                assertEquals(LOW, r.confidence)
            }
    }

    @Test
    fun aPhraseSeveralAppsShareNamesNoApp() {
        listOf(Screens.unbrandedWeekly, Screens.museUnbranded).forEach { screen ->
            val r = ScreenClassifier.classify(screen)
            assertTrue(r.isUsageScreen)
            assertNull("signals: ${r.signals}", r.provider)
            assertEquals(LOW, r.confidence)
        }
    }

    @Test
    fun anAppNameAloneIsOnlyABestGuess() {
        val r = ScreenClassifier.classify(Screens.unbrandedWeekly + line("Claude", 200, 150))
        assertEquals(Provider.ANTHROPIC, r.provider)
        assertEquals(LOW, r.confidence)
    }

    @Test
    fun repeatedWordsAndOneLineCountOnce() {
        val claudeThrice = listOf(line("Claude", 200, 100), line("Claude", 200, 150), line("Claude", 200, 200))
        assertEquals(LOW, ScreenClassifier.classify(Screens.unbrandedWeekly + claudeThrice).confidence)

        // "Muse tokens" names the app and a Muse phrase, but it is still one line of evidence.
        val oneLine = ScreenClassifier.classify(Screens.unbrandedWeekly + line("Muse tokens", 200, 150))
        assertEquals(Provider.MUSE, oneLine.provider)
        assertEquals(LOW, oneLine.confidence)

        // ...and the same line again is not a second one.
        val museTwice = listOf(line("Muse tokens", 200, 150), line("Muse tokens", 200, 200))
        assertEquals(LOW, ScreenClassifier.classify(Screens.unbrandedWeekly + museTwice).confidence)
        val sonnetTwice = listOf(line("Claude Sonnet 4.5", 200, 150), line("Claude Sonnet 4.5", 200, 200))
        assertEquals(LOW, ScreenClassifier.classify(Screens.unbrandedWeekly + sonnetTwice).confidence)
    }

    @Test
    fun brandAndModelNamesWithoutTheAppsOwnUsageWordsAreLow() {
        val r = ScreenClassifier.classify(Screens.resellerUsage)
        assertTrue(r.isUsageScreen)
        assertEquals(Provider.ANTHROPIC, r.provider)
        assertEquals("signals: ${r.signals}", LOW, r.confidence)
    }

    @Test
    fun demetersOwnScreensAreNotUsageScreens() {
        Screens.demeterOwn.forEach { screen ->
            val r = ScreenClassifier.classify(screen)
            assertFalse("signals: ${r.signals}", r.isUsageScreen)
            assertNull(r.provider)
            assertTrue(r.signals.toString(), r.signals.single().startsWith("Demeter's own screen"))
        }
        // The providers' own wording, Codex's terminal included, is not mistaken for Demeter's.
        val codexTerminal = listOf(line("Codex", 200, 200), line("5h limit: 62% left (resets 15:50)", 400, 300))
        listOf(
            Screens.claude, Screens.gemini, Screens.geminiUk, Screens.chatgpt, Screens.chatgptWithWeeklyReset, Screens.chatgptCombined,
            Screens.perplexity, Screens.museUnbranded, Screens.muse, Screens.codex, Screens.resellerUsage, codexTerminal,
        )
            .forEach { assertTrue(ScreenClassifier.classify(it).signals.toString(), ScreenClassifier.classify(it).isUsageScreen) }
    }

    @Test
    fun aMacScreenshotsFileNameIsNotDemetersAge() {
        assertClearly(Provider.ANTHROPIC, Screens.claude + line("Screenshot 2026-12-28 at 9.14.22 AM", 900, 1200))
        for (age in listOf("Screenshot 25 min ago", "From your Mac 3h 5m ago", "Pasted yesterday", "Typed in 6 days ago", "Screenshot just now",
            "No new numbers from your Mac since Monday.")) {
            assertFalse(age, ScreenClassifier.classify(Screens.claude + line(age, 900, 1200)).isUsageScreen)
        }
    }

    @Test
    fun codexScreenIsClearlyOpenAi() = assertClearly(Provider.OPENAI, Screens.codex)

    @Test
    fun anotherAppsOwnWordsMakeItLow() {
        val r = ScreenClassifier.classify(Screens.claude + line("ChatGPT", 200, 1000))
        assertEquals(Provider.ANTHROPIC, r.provider) // still the best guess
        assertEquals(LOW, r.confidence)
    }

    @Test
    fun aTieNamesNoApp() {
        val r = ScreenClassifier.classify(
            listOf(
                line("All models", 180, 628),     // Claude
                line("24% used", 780, 628),
                line("Full reset", 130, 720),     // ChatGPT
            ),
        )
        assertTrue(r.isUsageScreen)
        assertNull(r.provider)
        assertEquals(LOW, r.confidence)
    }

    @Test
    fun strongWordsWithoutAUsageFigureAreNotAUsageScreen() {
        val chat = listOf(
            line("Claude", 300, 120),
            line("Opus", 300, 180),
            line("Current session ends when you close the tab", 400, 600),
            line("We cut prices 50% across all models", 400, 700),
        )
        val r = ScreenClassifier.classify(chat)
        assertFalse(r.isUsageScreen)
        assertEquals(Provider.ANTHROPIC, r.provider)
        assertEquals(LOW, r.confidence)
    }

    @Test
    fun matchingIgnoresCaseButNotPartsOfWords() {
        assertClearly(Provider.ANTHROPIC, Screens.unbrandedWeekly + line("CLAUDE", 200, 100) + line("ALL MODELS", 200, 150))

        val museum = ScreenClassifier.classify(Screens.unbrandedWeekly + line("Museum pass", 200, 100) + line("Musement", 200, 150))
        assertNull(museum.provider)
    }

    @Test
    fun signalsSayWhatWasFound() {
        val r = ScreenClassifier.classify(Screens.claude)
        assertTrue(r.signals.toString(), "usage figure: 84% used" in r.signals)
        assertTrue(r.signals.toString(), "reset or limit wording: Resets in 58 min" in r.signals)
        assertTrue(r.signals.toString(), "Claude +3: fable" in r.signals)
        assertTrue(r.signals.toString(), "Claude +2: current session" in r.signals)

        val battery = ScreenClassifier.classify(Screens.battery)
        assertTrue(battery.signals.toString(), "no percentage saying used, left or remaining" in battery.signals)
    }
}
