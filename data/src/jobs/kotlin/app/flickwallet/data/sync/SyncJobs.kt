package app.flickwallet.data.sync

import app.flickwallet.due.DueHost
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

object SyncJobs {
    const val JOB_ID = 4401
    const val PERIOD_MS = 15 * 60_000L
    const val FLEX_MS = 5 * 60_000L

    fun jobInfo(context: Context): JobInfo = JobInfo.Builder(JOB_ID, ComponentName(context, SyncJobService::class.java))
        .setPeriodic(PERIOD_MS, FLEX_MS)
        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
        .setRequiresBatteryNotLow(true)
        .setPersisted(true)
        .build()

    fun ensureScheduled(context: Context): Boolean {
        val js = context.getSystemService(JobScheduler::class.java)
        val pending = js.getPendingJob(JOB_ID)
        if (pending != null && pending.flexMillis == FLEX_MS) return false
        js.schedule(jobInfo(context))
        return true
    }

    fun cancel(context: Context) = context.getSystemService(JobScheduler::class.java).cancel(JOB_ID)
}

class SyncJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var running: Job? = null
    @Volatile private var stopped = false

    override fun onStartJob(params: JobParameters): Boolean {
        val host = (application as? DueHost)?.dueWork ?: return false
        stopped = false
        running = scope.launch {
            try {
                host.runSyncRound()
            } catch (e: kotlinx.coroutines.CancellationException) {
                if (stopped) throw e
            } catch (_: Exception) {
            } finally {
                if (!stopped) jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        stopped = true
        running?.cancel()
        return false
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
