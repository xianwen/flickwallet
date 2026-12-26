package app.flickwallet.data.live

import app.flickwallet.due.DueHost
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.PersistableBundle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

object PendingJobs {
    const val JOB_ID = 4201
    const val JOB_ID_2 = 4202
    private const val EXTRA_START = "start"
    private const val EXTRA_RUN = "run"
    private val FIRST_MINUTES = longArrayOf(1, 5, 15)
    private const val PERIOD_MIN = 15L
    private const val MAX_MS = 24 * 60 * 60 * 1000L

    fun dueMinutes(n: Int): Long = if (n < FIRST_MINUTES.size) FIRST_MINUTES[n] else FIRST_MINUTES.last() + PERIOD_MIN * (n - FIRST_MINUTES.size + 1)

    fun start(context: Context, nowMs: Long = ScheduleClock.nowMs()) = schedule(context, nowMs, run = 0, nowMs = nowMs)

    fun cancel(context: Context) {
        val js = context.getSystemService(JobScheduler::class.java)
        js.cancel(JOB_ID)
        js.cancel(JOB_ID_2)
    }

    fun idFor(run: Int) = if (run % 2 == 0) JOB_ID else JOB_ID_2

    internal fun scheduleNext(context: Context, params: JobParameters, nowMs: Long = ScheduleClock.nowMs()): Boolean {
        val start = params.extras.getLong(EXTRA_START)
        val run = params.extras.getInt(EXTRA_RUN) + 1
        if (dueMinutes(run) * 60_000 > MAX_MS) return false
        schedule(context, start, run, nowMs)
        return true
    }

    private fun schedule(context: Context, startMs: Long, run: Int, nowMs: Long) {
        val latency = (startMs + dueMinutes(run) * 60_000 - nowMs).coerceAtLeast(0)
        val job = JobInfo.Builder(idFor(run), ComponentName(context, PendingJobService::class.java))
            .setMinimumLatency(latency)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPersisted(true)
            .setExtras(
                PersistableBundle().apply {
                    putLong(EXTRA_START, startMs)
                    putInt(EXTRA_RUN, run)
                },
            )
            .build()
        context.getSystemService(JobScheduler::class.java).schedule(job)
    }
}

class PendingJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var running: Job? = null
    @Volatile private var stopped = false

    override fun onStartJob(params: JobParameters): Boolean {
        val host = (application as? DueHost)?.dueWork ?: return false
        stopped = false
        running = scope.launch {
            val stillPending = try {
                host.runPendingCheck()
            } catch (e: kotlinx.coroutines.CancellationException) {
                if (stopped) throw e
                true
            } catch (_: Exception) {
                true
            } finally {
                if (!stopped) jobFinished(params, false)
            }
            if (!stopped && stillPending) PendingJobs.scheduleNext(applicationContext, params)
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
