package com.demeter.app

import com.demeter.app.data.ScreenImporter
import com.demeter.app.data.UsageScreenParser.ParsedWindow
import com.demeter.app.platform.capture.PickedScreenshots.Outcome
import com.demeter.app.platform.capture.PickedScreenshots.Saved
import com.demeter.domain.model.WindowKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** Whatever became of the chosen pictures, the person is told in one sentence. */
class PickedScreenshotsTest {

    private fun saved(name: String, isNew: Boolean = false) = Saved("import-$name", name, name, isNew)

    @Test
    fun `saved pictures name their tools`() {
        assertEquals("Claude updated.", Outcome(saved = listOf(saved("Claude"))).message())
        assertEquals("Claude added.", Outcome(saved = listOf(saved("Claude", isNew = true))).message())
        assertEquals(
            "Claude, ChatGPT and Gemini updated.",
            Outcome(saved = listOf(saved("Claude"), saved("ChatGPT"), saved("Gemini", isNew = true))).message(),
        )
        // Two pictures of the same tool are still one tool.
        assertEquals("Claude updated.", Outcome(saved = listOf(saved("Claude"), saved("Claude"))).message())
    }

    @Test
    fun `pictures that could not be used are never dropped silently`() {
        assertEquals("Claude updated. 1 other picture couldn't be used.", Outcome(listOf(saved("Claude")), notUsage = 1).message())
        assertEquals("Claude updated. 2 other pictures couldn't be used.", Outcome(listOf(saved("Claude")), tooOld = 1, notUsage = 1).message())
        assertEquals("Demeter already had these numbers.", Outcome(alreadyKnown = 2).message())
        assertEquals(
            "Demeter already had these numbers. 1 other picture couldn't be used.",
            Outcome(alreadyKnown = 1, tooOld = 1).message(),
        )
        assertEquals("This picture is too old. Its limits have reset since, so take a new one.", Outcome(tooOld = 1).message())
        assertEquals(
            "This doesn't look like a usage page. It should show a percentage and a reset date.",
            Outcome(notUsage = 1).message(),
        )
        // The Review page that opens says the rest.
        assertNull(Outcome(needReview = 1).message())
        assertEquals("1 other picture couldn't be used.", Outcome(needReview = 1, notUsage = 1).message())
    }

    @Test
    fun `a picture that could not be opened is not called a wrong page`() {
        assertEquals("1 picture couldn't be read. Try again.", Outcome(unreadable = 1).message())
        assertEquals("Claude updated. 2 pictures couldn't be read. Try again.", Outcome(listOf(saved("Claude")), unreadable = 2).message())
        assertEquals(
            "This doesn't look like a usage page. It should show a percentage and a reset date. 1 picture couldn't be read. Try again.",
            Outcome(notUsage = 1, unreadable = 1).message(),
        )
    }

    @Test
    fun `a picture is too old once every reset it shows has passed`() {
        val now = Instant.parse("2026-12-24T17:00:00Z")
        fun limit(used: Int, resetAt: String?) = ParsedWindow(
            label = "All models", kind = WindowKind.WEEKLY, usedPercent = used, remainingPercent = 100 - used,
            resetAt = resetAt?.let(Instant::parse), resetText = null, exhausted = false,
        )
        val passed = limit(24, "2026-12-03T18:59:00Z")
        assertTrue(ScreenImporter.allReset(listOf(passed), now))
        // "You haven't used Fable yet" has no reset, and says nothing about now either.
        val unused = limit(0, null).copy(resetText = "You haven't used Fable yet")
        assertTrue(ScreenImporter.allReset(listOf(passed, unused), now))
        // 0% used without that line may still be true.
        assertFalse(ScreenImporter.allReset(listOf(passed, limit(0, null)), now))

        assertFalse(ScreenImporter.allReset(listOf(passed, limit(24, "2026-12-26T18:59:00Z")), now))
        // A figure whose reset isn't shown may still hold, so a person is asked instead.
        assertFalse(ScreenImporter.allReset(listOf(passed, limit(40, null)), now))
        assertFalse(ScreenImporter.allReset(listOf(limit(0, null)), now))
    }
}
