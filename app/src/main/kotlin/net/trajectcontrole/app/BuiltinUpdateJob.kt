package net.trajectcontrole.app

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread
import net.trajectcontrole.engine.NightlyUpdate
import net.trajectcontrole.engine.Repository

/**
 * Downloads the newest built-in zone list every night, unless the user switched that off on the
 * About screen ([ZoneStore.nightlyUpdate]). Works like Update on the Manage zones screen: zones
 * the user edited or deleted stay as they are.
 *
 * Each run plans the next one. Android runs it at the planned time or, when the phone is asleep
 * or offline then, at the first opportunity after it.
 */
class BuiltinUpdateJob : JobService() {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var stopped = false

    override fun onStartJob(params: JobParameters): Boolean {
        stopped = false
        val app = applicationContext
        thread {
            val csv = runCatching { download() }
            // Saved on the main thread: a running monitor listens to zone changes there.
            main.post {
                if (stopped) return@post
                val result = csv.mapCatching { ZoneStore(app).updateBuiltin(it, restore = false) }
                result.exceptionOrNull()?.let { Log.w(TAG, "nightly zone download failed", it) }
                jobFinished(params, result.isFailure) // after a failure Android tries again later
                if (result.isSuccess && ZoneStore(app).nightlyUpdate) schedule(app, nightDelay())
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        stopped = true
        return true
    }

    companion object {
        private const val TAG = "BuiltinUpdateJob"
        private const val JOB_ID = 1
        private const val RETRY_MILLIS = 30 * 60_000L

        /** Fetches the newest list from GitHub. Not on the main thread. */
        fun download(): String {
            val conn = URL(Repository.ZONE_LIST_URL).openConnection() as HttpURLConnection
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.useCaches = false
            try {
                if (conn.responseCode != 200) throw java.io.IOException("GitHub answered ${conn.responseCode}")
                return conn.inputStream.bufferedReader().use { it.readText() }
            } finally {
                conn.disconnect()
            }
        }

        /**
         * Brings the planned download in line with the setting. After an install or app update the
         * first download is right away, because the list that came with the app may be old.
         */
        fun plan(context: Context) {
            val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
            val store = ZoneStore(context)
            if (!store.nightlyUpdate) {
                scheduler.cancel(JOB_ID)
                return
            }
            val updated = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
            when {
                NightlyUpdate.isDueNow(store.lastDownload, updated) -> schedule(context, 0)
                scheduler.getPendingJob(JOB_ID) == null -> schedule(context, nightDelay())
            }
        }

        private fun nightDelay() = NightlyUpdate.delayMillis(System.currentTimeMillis(), (0..59).random())

        private fun schedule(context: Context, delayMillis: Long) {
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, BuiltinUpdateJob::class.java))
                .setMinimumLatency(delayMillis)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setBackoffCriteria(RETRY_MILLIS, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .setPersisted(true) // survives a restart of the phone
                .build()
            (context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler).schedule(job)
        }
    }
}
