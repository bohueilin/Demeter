package com.demeter.app

import com.demeter.app.data.ImportCodec
import com.demeter.app.data.UsageScreenParser.ParsedWindow
import com.demeter.domain.model.WindowKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class ImportCodecTest {

    private val session = ParsedWindow(
        label = "Current session",
        kind = WindowKind.SESSION,
        usedPercent = 84,
        remainingPercent = 16,
        resetAt = Instant.ofEpochSecond(1_796_530_056),
        resetText = "Resets in 58 min",
        exhausted = false,
        saysUsedOrLeft = true,
        resetTimeShown = true,
    )

    private val weekly = ParsedWindow(
        label = "Weekly",
        kind = WindowKind.WEEKLY,
        usedPercent = null,
        remainingPercent = null,
        resetAt = Instant.ofEpochSecond(1_796_400_000),
        resetText = null,
        exhausted = true,
        saysUsedOrLeft = false,
        resetTimeShown = false,
    )

    @Test
    fun `a review entry round-trips every parsed field`() {
        assertEquals(listOf(session, weekly), ImportCodec.decode(ImportCodec.encode(listOf(session, weekly))))
    }

    @Test
    fun `nothing parsed is stored as an empty list`() {
        assertEquals(emptyList<ParsedWindow>(), ImportCodec.decode(ImportCodec.encode(emptyList())))
    }

    @Test
    fun `damaged or foreign JSON never crashes Review`() {
        assertTrue(ImportCodec.decode("not json").isEmpty())
        assertTrue(ImportCodec.decode("{}").isEmpty())
        // A row with no label is dropped; an unknown kind becomes CUSTOM rather than failing.
        val decoded = ImportCodec.decode("""[{"kind":"WEEKLY"},{"label":"Odd","kind":"HOURLY","exhausted":false}]""")
        assertEquals(1, decoded.size)
        assertEquals("Odd", decoded.single().label)
        assertEquals(WindowKind.CUSTOM, decoded.single().kind)
    }

    @Test
    fun `entries written before the flags existed read as the parser's defaults`() {
        val old = """[{"label":"Weekly","kind":"WEEKLY","used":20,"remaining":80,"resetAt":1796400000,"resetText":null,"exhausted":false}]"""
        val w = ImportCodec.decode(old).single()
        assertTrue(w.saysUsedOrLeft)
        assertTrue(w.resetTimeShown)
        assertEquals(80, w.remainingPercent)
    }
}
