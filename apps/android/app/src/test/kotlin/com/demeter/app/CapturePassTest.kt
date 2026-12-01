package com.demeter.app

import com.demeter.app.platform.capture.CapturePass
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CapturePassTest {

    @Test
    fun `work run exclusively waits for the pass already holding the lock`() = runBlocking {
        val order = mutableListOf<String>()
        val passStarted = CompletableDeferred<Unit>()
        val finishPass = CompletableDeferred<Unit>()

        // Stands in for an in-flight capture pass (run() takes the same lock).
        val pass = launch {
            CapturePass.exclusive {
                passStarted.complete(Unit)
                finishPass.await()
                order += "pass"
            }
        }
        passStarted.await()
        // Stands in for Delete all data arriving mid-pass.
        val wipe = launch { CapturePass.exclusive { order += "wipe" } }
        repeat(5) { yield() }
        assertTrue("the wipe must not start while the pass holds the lock", order.isEmpty())
        assertTrue(wipe.isActive)

        finishPass.complete(Unit)
        pass.join()
        wipe.join()
        assertEquals(listOf("pass", "wipe"), order)
    }

    @Test
    fun `exclusive returns the block's result`() = runBlocking {
        assertEquals(42, CapturePass.exclusive { 42 })
    }
}
