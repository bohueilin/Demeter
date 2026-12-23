package com.demeter.app

import com.demeter.app.data.ScreenImporter
import com.demeter.app.platform.OcrLine
import com.demeter.domain.model.Provider
import com.demeter.domain.model.WindowKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * The Muse Android app's Settings screen on the owner's Pixel, 2026-12-23. The usage row sits at
 * the top and Muse's name appears nowhere, so its own menu entries are what identify it.
 */
class MuseSettingsScreenTest {

    private val screen = listOf(
        OcrLine("Settings", 458, 228, 622, 280),
        OcrLine("Free plan", 78, 434, 254, 486),
        OcrLine("24% used", 859, 440, 1002, 480),
        OcrLine("Weekly limit resets on Dec 24", 78, 491, 505, 531),
        OcrLine("Upgrade", 78, 659, 1002, 711),
        OcrLine("Connectors", 186, 845, 408, 897),
        OcrLine("Wallet", 186, 1004, 305, 1056),
        OcrLine("Secure credentials store", 186, 1163, 648, 1215),
        OcrLine("Permissions", 186, 1322, 417, 1374),
        OcrLine("Messaging channels", 186, 1481, 572, 1533),
        OcrLine("Devices", 186, 1640, 338, 1692),
        OcrLine("Notifications", 186, 1836, 425, 1888),
        OcrLine("Appearance", 186, 1995, 417, 2047),
        OcrLine("Browser", 186, 2154, 342, 2206),
        OcrLine("Voice and avatar", 186, 2313, 500, 2365),
    )

    @Test
    fun `Muse's settings screen applies on its own as the weekly limit`() {
        val zone = ZoneId.of("America/Los_Angeles")
        val captured = ZonedDateTime.of(2026, 12, 23, 10, 0, 0, 0, zone).toInstant()
        val candidate = ScreenImporter.analyze(screen, captured, zone)!!
        assertEquals(Provider.MUSE, candidate.provider)
        assertNull(candidate.needsReviewBecause)
        val w = candidate.windows.single()
        assertEquals("Weekly limit", w.label)
        assertEquals(WindowKind.WEEKLY, w.kind)
        assertEquals(76, w.remainingPercent)
        assertEquals(LocalDate.of(2026, 12, 24).atStartOfDay(zone).toInstant(), w.resetAt)
        assertFalse(w.resetTimeShown)
    }
}
