package app.vibecheck.background

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import app.vibecheck.data.DebugLog
import app.vibecheck.newmusic.NewMusic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * What VibeCheck checks a few times a day while it's closed. Android picks the moments, to save
 * battery, and only when there's a connection, so a check can come hours late.
 */
class BackgroundChecks : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var work: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        DebugLog.init(this)
        work = scope.launch {
            // Each check stands alone, so one that fails doesn't stop the next.
            attempt("missing songs") { MissingSongsCheck.runAndNotify(applicationContext) }
            attempt("new music") { NewMusic.checkInBackground(applicationContext) }
            jobFinished(params, false)
        }
        return true
    }

    /** Android needs the phone for something else, or the connection is gone. True: try again later. */
    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        return true
    }

    private suspend fun attempt(what: String, check: suspend () -> Unit) {
        try {
            check()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DebugLog.e("The background check for $what failed", e)
        }
    }

    companion object {
        private const val JOB_ID = 1
        private const val EVERY_MS = 6 * 60 * 60 * 1000L

        /** Turns the checks on. They stay on when the app closes and when the phone restarts. */
        fun schedule(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            // Scheduling it again would start the wait over, so opening the app often would keep putting it off.
            if (scheduler.getPendingJob(JOB_ID) != null) return
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, BackgroundChecks::class.java))
                .setPeriodic(EVERY_MS)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .build()
            if (scheduler.schedule(job) != JobScheduler.RESULT_SUCCESS) DebugLog.e("Android didn't take the background checks")
        }

        fun cancel(context: Context) = context.getSystemService(JobScheduler::class.java).cancel(JOB_ID)
    }
}
