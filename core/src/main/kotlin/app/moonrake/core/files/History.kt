package app.moonrake.core.files

import app.moonrake.core.model.arr
import app.moonrake.core.model.bool
import app.moonrake.core.model.num
import app.moonrake.core.model.obj
import app.moonrake.core.model.str
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

enum class JobResult(val label: String) {
    InProgress("Printing"), Completed("Finished"), Cancelled("Cancelled"), Failed("Failed"), Interrupted("Interrupted"), Unknown("Unknown");

    companion object {
        /** Moonraker's history status texts. The last group means Klipper or the host went away during the print. */
        fun of(text: String?): JobResult = when (text) {
            "in_progress" -> InProgress
            "completed" -> Completed
            "cancelled" -> Cancelled
            "error" -> Failed
            "klippy_shutdown", "klippy_disconnect", "server_exit", "interrupted" -> Interrupted
            else -> Unknown
        }
    }
}

data class HistoryJob(
    val id: String,
    val file: String,
    val result: JobResult,
    val startTime: Double,
    val endTime: Double?,
    val printDuration: Double,
    val totalDuration: Double,
    val filamentUsed: Double,
    /** False once the file has been deleted. */
    val exists: Boolean,
    val meta: FileMeta?,
)

data class HistoryTotals(val jobs: Int, val printTime: Double, val filament: Double, val longest: Double)

object History {
    fun jobs(result: JsonElement): List<HistoryJob> =
        (result as? JsonObject)?.arr("jobs").orEmpty().mapNotNull { e -> (e as? JsonObject)?.let { job(it) } }

    fun job(o: JsonObject): HistoryJob? {
        val file = o.str("filename") ?: return null
        return HistoryJob(
            id = o.str("job_id") ?: return null,
            file = file,
            result = JobResult.of(o.str("status")),
            startTime = o.num("start_time") ?: 0.0,
            endTime = o.num("end_time"),
            printDuration = o.num("print_duration") ?: 0.0,
            totalDuration = o.num("total_duration") ?: 0.0,
            filamentUsed = o.num("filament_used") ?: 0.0,
            exists = o.bool("exists") ?: true,
            meta = o.obj("metadata")?.takeIf { it.isNotEmpty() }?.let { Files.meta(it, file) },
        )
    }

    fun totals(result: JsonElement): HistoryTotals? {
        val t = (result as? JsonObject)?.obj("job_totals") ?: return null
        return HistoryTotals(
            jobs = t.num("total_jobs")?.toInt() ?: 0,
            printTime = t.num("total_print_time") ?: 0.0,
            filament = t.num("total_filament_used") ?: 0.0,
            longest = t.num("longest_print") ?: 0.0,
        )
    }
}
