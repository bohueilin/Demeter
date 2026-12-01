package com.demeter.app.platform.capture

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.provider.MediaStore
import com.demeter.app.DemeterApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/**
 * Background work, on plain JobScheduler (WorkManager would merge network-state and
 * foreground-service permissions this app deliberately lacks).
 *
 * - Maintenance (persisted, periodic): rolls projected reset cycles forward so reminders
 *   keep renewing even if the app is never opened, and scans enabled inboxes. Every 15
 *   minutes while an inbox is on (Android's floor), otherwise every 6 hours.
 * - New media (one-shot content trigger): fires when a new image appears, so a screenshot
 *   is usually imported within moments. Content triggers cannot be periodic or persisted,
 *   so it is re-armed after every run; the periodic job is the backstop if it never fires.
 */
object CaptureJobs {

    const val JOB_MAINTENANCE = 4101
    const val JOB_NEW_MEDIA = 4102

    fun schedule(context: Context) {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        val settings = CaptureSettings(context)
        val interval = if (settings.anyInboxEnabled) TimeUnit.MINUTES.toMillis(15) else TimeUnit.HOURS.toMillis(6)
        val existing = scheduler.getPendingJob(JOB_MAINTENANCE)
        if (existing == null || existing.intervalMillis != interval) {
            scheduler.schedule(
                JobInfo.Builder(JOB_MAINTENANCE, ComponentName(context, CaptureJobService::class.java))
                    .setPeriodic(interval)
                    .setPersisted(true)
                    .build(),
            )
        }
        if (settings.screenshotTree != null) armNewMedia(context) else scheduler.cancel(JOB_NEW_MEDIA)
    }

    fun armNewMedia(context: Context) {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        runCatching {
            scheduler.schedule(
                JobInfo.Builder(JOB_NEW_MEDIA, ComponentName(context, CaptureJobService::class.java))
                    .addTriggerContentUri(
                        JobInfo.TriggerContentUri(
                            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                            JobInfo.TriggerContentUri.FLAG_NOTIFY_FOR_DESCENDANTS,
                        ),
                    )
                    // Let the screenshot finish writing before we read it.
                    .setTriggerContentUpdateDelay(1_500)
                    .setTriggerContentMaxDelay(10_000)
                    .build(),
            )
        }
    }
}

class CaptureJobService : JobService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var running: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val app = applicationContext as DemeterApp
        val reason = if (params.jobId == CaptureJobs.JOB_NEW_MEDIA) "new_image" else "maintenance"
        running = scope.launch {
            try {
                CapturePass.run(app, reason)
            } finally {
                if (params.jobId == CaptureJobs.JOB_NEW_MEDIA) CaptureJobs.armNewMedia(app)
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running?.cancel()
        if (params.jobId == CaptureJobs.JOB_NEW_MEDIA) CaptureJobs.armNewMedia(applicationContext)
        return true
    }
}
