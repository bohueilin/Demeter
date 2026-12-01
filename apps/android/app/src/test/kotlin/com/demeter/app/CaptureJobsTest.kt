package com.demeter.app

import com.demeter.app.platform.capture.CaptureJobs
import com.demeter.app.platform.capture.CaptureJobs.NewMediaStep
import org.junit.Assert.assertEquals
import org.junit.Test

class CaptureJobsTest {

    @Test
    fun `a cold start leaves the new-image job alone when it is already scheduled or running`() {
        // The job that started the process is still "pending" while it binds; re-scheduling
        // the same id would stop it before it reads the screenshot that triggered it.
        assertEquals(NewMediaStep.LEAVE, CaptureJobs.newMediaStep(inboxOn = true, scheduled = true))
    }

    @Test
    fun `the new-image job is armed when the inbox is on and nothing is scheduled`() {
        assertEquals(NewMediaStep.ARM, CaptureJobs.newMediaStep(inboxOn = true, scheduled = false))
    }

    @Test
    fun `a pass that ends after the inbox was turned off never re-arms the trigger`() {
        // The job re-arms itself with scheduled = false; the inbox setting alone decides.
        assertEquals(NewMediaStep.CANCEL, CaptureJobs.newMediaStep(inboxOn = false, scheduled = false))
        assertEquals(NewMediaStep.CANCEL, CaptureJobs.newMediaStep(inboxOn = false, scheduled = true))
    }
}
