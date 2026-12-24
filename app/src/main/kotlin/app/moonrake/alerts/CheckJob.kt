package app.moonrake.alerts

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import androidx.core.content.getSystemService
import app.moonrake.graph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * Short looks at the printer without any lasting service. Android decides when exactly, and later during deep sleep.
 *
 * [FOLLOW] finds out how a print ended that the monitor lost sight of. [PERIODIC] is the optional check about every
 * 15 minutes. It raises its alerts itself, since Android does not let a job start the monitor from the background.
 */
class CheckJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var work: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        work = scope.launch { jobFinished(params, run(params.jobId)) }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean { work?.cancel(); return true }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    /** Returns true to be called again. */
    private suspend fun run(id: Int): Boolean {
        val center = graph.alerts
        // The monitor is on it already.
        if (PrintMonitor.running != null || !center.active) return false
        val job = center.waiting.job
        if (id == FOLLOW && (job == null || System.currentTimeMillis() / 1000.0 - job.startedAt > FOLLOW_MAX_S)) return false
        val follower = center.follower() ?: return false
        return try {
            val look = center.look(follower, discover = id == PERIODIC)
            id == FOLLOW && look.watching != null
        } catch (_: IOException) {
            id == FOLLOW
        }
    }

    companion object {
        const val FOLLOW = 1
        const val PERIODIC = 2
        private const val MINUTE = 60_000L
        private const val FOLLOW_MAX_S = 7 * 24 * 3600.0

        private fun job(context: Context, id: Int): JobInfo.Builder {
            // A home address is only worth trying from home. Mobile data would send the request nowhere, or to a stranger.
            val local = context.graph.settings.now.endpoint?.isLocal ?: true
            return JobInfo.Builder(id, ComponentName(context, CheckJob::class.java))
                .setRequiredNetworkType(if (local) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
        }

        fun follow(context: Context) {
            if (context.graph.alerts.waiting.job == null) return
            context.getSystemService<JobScheduler>()?.schedule(
                job(context, FOLLOW).setMinimumLatency(5 * MINUTE).setBackoffCriteria(15 * MINUTE, JobInfo.BACKOFF_POLICY_LINEAR).build(),
            )
        }

        /** Call after every change of the settings and when the app starts. */
        fun plan(context: Context) {
            val scheduler = context.getSystemService<JobScheduler>() ?: return
            val s = context.graph.settings.now
            if (!s.alerts || s.endpoint == null) scheduler.cancel(FOLLOW)
            if (!s.alerts || !s.backgroundCheck || s.endpoint == null) return scheduler.cancel(PERIODIC)
            val next = job(context, PERIODIC).setPeriodic(15 * MINUTE).build()
            // Scheduling again would start the interval over.
            val current = scheduler.getPendingJob(PERIODIC)
            if (current == null || current.networkType != next.networkType) scheduler.schedule(next)
        }
    }
}
