package io.github.spearb0lt.einkhub

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context

/**
 * Hourly background refresh, only when a network is up. It never turns Wi-Fi on; on a sleeping
 * e-reader it simply runs the next time the device is awake and online. It also refreshes the
 * weather (and with it the sleep-screen image) when the saved copy is over 45 minutes old.
 */
class RefreshJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        Thread {
            val ok = Sync.run(applicationContext)
            val wok = if (WeatherStore.autoRefresh(applicationContext) && WeatherSync.isStale(applicationContext, 45 * 60 * 1000L)) WeatherSync.run(applicationContext) else true
            jobFinished(params, ok == false || wok == false) // retry later with backoff only on a real failure
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters) = true

    companion object {
        private const val ID = 1

        fun schedule(ctx: Context) {
            val js = ctx.getSystemService(JobScheduler::class.java) ?: return
            if (js.getPendingJob(ID) != null) return
            js.schedule(
                JobInfo.Builder(ID, ComponentName(ctx, RefreshJob::class.java))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPeriodic(60 * 60 * 1000L, 15 * 60 * 1000L)
                    .setPersisted(true)
                    .build()
            )
        }
    }
}
