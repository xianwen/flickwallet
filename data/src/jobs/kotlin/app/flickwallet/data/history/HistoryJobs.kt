package app.flickwallet.data.history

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

object HistoryJobs {
    const val JOB_ID = 4301
    const val JOB_ID_2 = 4302
    private const val EVERY_MS = 15 * 60_000L
    const val STEP_MS = 8 * 60_000L

    fun start(context: Context) = schedule(context, JOB_ID, EVERY_MS)

    fun cancel(context: Context) {
        val js = context.getSystemService(JobScheduler::class.java)
        js.cancel(JOB_ID)
        js.cancel(JOB_ID_2)
    }

    internal fun scheduleNext(context: Context, params: JobParameters) =
        schedule(context, if (params.jobId == JOB_ID) JOB_ID_2 else JOB_ID, EVERY_MS)

    private fun schedule(context: Context, id: Int, latencyMs: Long) {
        val job = JobInfo.Builder(id, ComponentName(context, HistoryJobService::class.java))
            .setMinimumLatency(latencyMs)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setRequiresBatteryNotLow(true)
            .setPersisted(true)
            .build()
        context.getSystemService(JobScheduler::class.java).schedule(job)
    }
}

class HistoryJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var running: Job? = null
    @Volatile private var stopped = false

    override fun onStartJob(params: JobParameters): Boolean {
        val host = (application as? DueHost)?.dueWork ?: return false
        stopped = false
        running = scope.launch {
            val complete = try {
                host.runHistoryStep(HistoryJobs.STEP_MS)
            } catch (e: kotlinx.coroutines.CancellationException) {
                if (stopped) throw e
                false
            } catch (_: Exception) {
                false
            } finally {
                if (!stopped) jobFinished(params, false)
            }
            if (!stopped && !complete) HistoryJobs.scheduleNext(applicationContext, params)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        stopped = true
        running?.cancel()
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
