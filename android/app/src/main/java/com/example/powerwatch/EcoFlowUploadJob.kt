package com.example.powerwatch

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.concurrent.atomic.AtomicBoolean

/** Replays saved samples after a one-off BLE read. Never starts Bluetooth or captures grid events. */
class EcoFlowUploadJob : JobService() {
    private var active: AtomicBoolean? = null

    override fun onStartJob(params: JobParameters): Boolean {
        if (!allowed(this)) return false
        val running = AtomicBoolean(true)
        active = running
        val selection = EcoFlowRelay.selectionRevision(this)
        Thread({
            val result = runCatching {
                EcoFlowRelay(this).use { relay ->
                    relay.drain { running.get() && allowed(this) && selection == EcoFlowRelay.selectionRevision(this) }
                }
            }.getOrNull()
            Handler(Looper.getMainLooper()).post {
                if (!running.getAndSet(false)) return@post
                val current = allowed(this) && selection == EcoFlowRelay.selectionRevision(this)
                if (current && result?.message != null) {
                    Settings.prefs(this).edit().putString(EcoFlowMonitorService.DELIVERY, result.message).apply()
                }
                jobFinished(params, current && (result?.retry ?: true))
            }
        }, "EcoFlowUpload").start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        active?.set(false)
        return allowed(this)
    }

    companion object {
        private const val JOB_ID = 1003
        private const val PAUSED = "ecoflow_upload_paused"
        fun allowed(context: Context) = !Settings.prefs(context).getBoolean(PAUSED, false)

        fun resume(context: Context) {
            Settings.prefs(context).edit().remove(PAUSED).apply()
        }

        fun pause(context: Context) {
            Settings.prefs(context).edit().putBoolean(PAUSED, true).apply()
            context.getSystemService(JobScheduler::class.java).cancel(JOB_ID)
        }

        fun schedule(context: Context): Boolean {
            if (!allowed(context)) return false
            val scheduler = context.getSystemService(JobScheduler::class.java)
            val info = JobInfo.Builder(JOB_ID, ComponentName(context, EcoFlowUploadJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .setMinimumLatency(60_000L)
                .setBackoffCriteria(60_000L, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .build()
            return runCatching {
                scheduler.getPendingJob(JOB_ID) != null || scheduler.schedule(info) == JobScheduler.RESULT_SUCCESS
            }.getOrDefault(false)
        }
    }
}
