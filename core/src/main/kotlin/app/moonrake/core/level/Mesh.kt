package app.moonrake.core.level

import app.moonrake.core.model.MeshStatus
import app.moonrake.core.text.Format

/** A bed mesh split into the part that knobs can fix and the part they cannot. */
data class MeshReport(
    val min: Double,
    val max: Double,
    val mean: Double,
    /** Height difference of the best-fitting flat plane across the mesh: tilt. */
    val tilt: Double,
    /** Range left after taking that plane away: bumps, dips and twist. */
    val warp: Double,
    /** Grid positions (row, column) of the extremes. */
    val minAt: Pair<Int, Int>,
    val maxAt: Pair<Int, Int>,
) {
    val range: Double get() = max - min
}

object Meshes {
    fun report(mesh: MeshStatus): MeshReport? {
        val g = mesh.probed
        if (!mesh.loaded) return null
        val rows = g.size
        val cols = g.first().size
        var minAt = 0 to 0
        var maxAt = 0 to 0
        var sum = 0.0
        for (r in 0 until rows) for (c in 0 until cols) {
            val v = g[r][c]
            sum += v
            if (v < g[minAt.first][minAt.second]) minAt = r to c
            if (v > g[maxAt.first][maxAt.second]) maxAt = r to c
        }
        val mean = sum / (rows * cols)
        // Least squares plane. The points form a regular grid, so the two slopes can be worked out separately.
        val midR = (rows - 1) / 2.0
        val midC = (cols - 1) / 2.0
        var rr = 0.0; var cc = 0.0; var rz = 0.0; var cz = 0.0
        for (r in 0 until rows) for (c in 0 until cols) {
            val z = g[r][c] - mean
            rr += (r - midR) * (r - midR); cc += (c - midC) * (c - midC)
            rz += (r - midR) * z; cz += (c - midC) * z
        }
        val slopeR = if (rr > 0) rz / rr else 0.0
        val slopeC = if (cc > 0) cz / cc else 0.0
        var low = Double.MAX_VALUE
        var high = -Double.MAX_VALUE
        for (r in 0 until rows) for (c in 0 until cols) {
            val rest = g[r][c] - mean - slopeR * (r - midR) - slopeC * (c - midC)
            if (rest < low) low = rest
            if (rest > high) high = rest
        }
        return MeshReport(
            min = g[minAt.first][minAt.second],
            max = g[maxAt.first][maxAt.second],
            mean = mean,
            tilt = kotlin.math.abs(slopeR) * (rows - 1) + kotlin.math.abs(slopeC) * (cols - 1),
            warp = high - low,
            minAt = minAt,
            maxAt = maxAt,
        )
    }

    /** One plain sentence: is this worth turning knobs for? [hasKnobs] is false when the printer has no knob guide. */
    fun meaning(r: MeshReport, hasKnobs: Boolean): String {
        // The fitted plane can reach a little beyond the real points. More tilt than range would only confuse.
        val tilt = Format.fixed(minOf(r.tilt, r.range), 2)
        val warp = Format.fixed(r.warp, 2)
        val knobs = if (hasKnobs) "Level the bed to fix that." else "The bed screws can fix that."
        return when {
            r.range <= 0.10 -> "The bed is flat to within ${Format.fixed(r.range, 2)} mm. Nothing to fix."
            r.tilt > 0.10 && r.tilt >= r.warp -> "Mostly tilt: $tilt mm from one side to the other. $knobs"
            r.tilt > 0.10 -> "Mostly warp ($warp mm), which knobs cannot fix, plus $tilt mm of tilt, which they can. The mesh evens out the warp."
            r.warp > 0.40 -> "The bed is level but warped by $warp mm. Knobs cannot fix that. The mesh evens it out, but this much may still show in the first layer."
            else -> "The bed is level. What is left is $warp mm of warp, which knobs cannot fix and the mesh evens out."
        }
    }

    /** An adaptive mesh covers only the area of the last print, so it says little about the whole bed. */
    fun isPartial(mesh: MeshStatus): Boolean = mesh.profile.startsWith("adaptive", ignoreCase = true)
}
