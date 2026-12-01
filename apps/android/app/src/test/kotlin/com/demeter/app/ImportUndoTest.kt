package com.demeter.app

import com.demeter.app.platform.capture.ImportUndo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportUndoTest {

    @Test
    fun `an import whose readings are still the latest can be undone`() {
        assertTrue(ImportUndo.stillLatest("10,11", latestRowIds = setOf(10L, 11L, 3L)))
    }

    @Test
    fun `a newer reading on any window the import touched stops the Undo`() {
        // Undo writes the pre-import reading back on top, which would bury row 12 under
        // something older — an older reading must never overwrite newer evidence.
        assertFalse(ImportUndo.stillLatest("10,11", latestRowIds = setOf(10L, 12L)))
    }

    @Test
    fun `a window removed after the import stops the Undo`() {
        // A removed window has no latest reading at all; Undo would bring it back.
        assertFalse(ImportUndo.stillLatest("10", latestRowIds = emptySet()))
    }
}
