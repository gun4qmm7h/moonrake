package app.moonrake.alerts

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import androidx.core.content.getSystemService
import app.moonrake.core.sparing
import app.moonrake.data.Settings
import app.moonrake.graph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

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
        work = scope.launch { jobFinished(params, graph.faults.sparing("check the print", { params.jobId == FOLLOW }) { check(this@CheckJob, params.jobId) }) }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean { work?.cancel(); return true }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    companion object {
        const val FOLLOW = 1
        const val PERIODIC = 2
        private const val MINUTE = 60_000L
        private const val FOLLOW_MAX_S = 7 * 24 * 3600.0

        /** The work itself. Returns true to be called again. */
        internal suspend fun check(context: Context, id: Int): Boolean {
            val center = context.graph.alerts
            // The monitor is on it already.
            if (PrintMonitor.running != null || !center.active) return false
            center.lookAtObico()
            val job = center.waiting.job
            if (id == FOLLOW && (job == null || System.currentTimeMillis() / 1000.0 - job.startedAt > FOLLOW_MAX_S)) return false
            val follower = center.follower() ?: return false
            val look = center.look(follower, discover = id == PERIODIC)
            return id == FOLLOW && (look == null || look.watching != null)
        }

        private fun job(context: Context, id: Int, settings: Settings): JobInfo.Builder {
            // A home address is only worth trying from home. Over mobile data the request would go nowhere, or to a stranger.
            val local = settings.endpoint?.isLocal ?: true
            return JobInfo.Builder(id, ComponentName(context, CheckJob::class.java))
                .setRequiredNetworkType(if (local) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
        }

        /** Finds out later how the followed print ended. */
        fun follow(context: Context) {
            if (context.graph.alerts.waiting.job == null) return
            context.getSystemService<JobScheduler>()?.schedule(
                job(context, FOLLOW, context.graph.settings.now).setMinimumLatency(5 * MINUTE).setBackoffCriteria(15 * MINUTE, JobInfo.BACKOFF_POLICY_LINEAR).build(),
            )
        }

        /** Starts or stops the regular check, whatever the settings say. */
        fun plan(context: Context, s: Settings) {
            val scheduler = context.getSystemService<JobScheduler>() ?: return
            if (!s.alerts || s.endpoint == null) scheduler.cancel(FOLLOW)
            if (!s.alerts || !s.backgroundCheck || s.endpoint == null) return scheduler.cancel(PERIODIC)
            val next = job(context, PERIODIC, s).setPeriodic(15 * MINUTE).build()
            // Scheduling the same again would start the interval over.
            val current = scheduler.getPendingJob(PERIODIC)
            if (current == null || current.networkType != next.networkType) scheduler.schedule(next)
        }
    }
}
