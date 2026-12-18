package com.bookeasy.app

import android.app.job.JobParameters
import android.app.job.JobService

/** Background periodic sync (minimum 15 min, only when network is available). */
class SyncJobService : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        Thread {
            var retry = false
            try {
                val db = AppDb(applicationContext)
                val settings = db.loadSettings()
                if (settings.syncConfigured) {
                    val res = SyncEngine.sync(db)
                    retry = !res.ok
                }
            } catch (e: Exception) {
                retry = true
            }
            jobFinished(params, retry)
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean = false
}
