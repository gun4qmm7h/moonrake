package app.moonrake.core.gcode

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Works out how far a print has come on its path.
 *
 * Klipper tells how far it has read the file, but it reads some seconds ahead of the nozzle. It also tells where the nozzle
 * is. So the nozzle is looked for on the stretch that has been read since the last time it was found. That fails while
 * a macro moves it, or if the printer corrects a skew. Then the only thing sure is that whatever was read a while ago has
 * been driven by now.
 */
class Tracker(private val path: Toolpath) {
    /** The place reached. Everything up to here has been printed. */
    var place = 0.0; private set

    /** False while the nozzle is somewhere else than on the path. */
    var found = false; private set

    private var started = false
    private var foundAt = 0L
    private var lastAt = 0L
    private var speed = 50.0
    private val heads = ArrayDeque<Head>()

    /** How well the printer's coordinates and the file go together, 1 at best. If they do not, a match is a coincidence. */
    private var trust = 1.0
    private var nearest = 0.0

    private class Head(val time: Long, val move: Int)

    /**
     * [read] is how far Klipper has read the file, [x] and [y] are where the nozzle is in the coordinates of the file, if
     * known, and [skipped] says which objects are left out. [now] counts milliseconds.
     */
    fun update(now: Long, read: Long, x: Double?, y: Double?, skipped: (Int) -> Boolean = { false }): Double {
        val head = path.readUpTo(read)
        if (started && head < place.toInt()) started = false
        if (!started) { heads.clear(); foundAt = now; lastAt = now; trust = 1.0 }
        heads.addLast(Head(now, head))
        while (heads.size > 1 && heads[1].time <= now - DRIVEN) heads.removeFirst()

        val from = if (started) place else back(head, REACH)
        val expected = if (started) speed * (now - lastAt) / 1000 else max(0.0, path.between(from, head.toDouble()) - speed * 1.5)
        var at = if (x == null || y == null) null else search(from, head, x, y, expected, skipped)
        // Far away from the path it is busy with something else, which says nothing about the coordinates.
        if (at != null || nearest < BESIDE) trust += ((if (at != null) 1 else 0) - trust) * 0.1
        if (trust < 0.85) at = null
        found = at != null
        if (at != null) {
            if (started && now > lastAt) speed = (speed + min(path.between(place, at, 1_000.0) * 1000 / (now - lastAt), 500.0)) / 2
            place = at
            foundAt = now
        } else {
            if (!started) place = back(head, NEAR)
            if (now - foundAt >= DRIVEN && heads.first().time <= now - DRIVEN) place = max(place, heads.first().move.toDouble())
        }
        started = true
        lastAt = now
        return place
    }

    /**
     * The place between [from] and the end of move [head] where the nozzle is. The path may pass a spot more than once, for
     * example where an outline closes. Then the place counts that fits best, both on the path and [expected] millimetres on.
     */
    private fun search(from: Double, head: Int, x: Double, y: Double, expected: Double, skipped: (Int) -> Boolean): Double? {
        // Klipper reports the commanded position, which is exact.
        val reach = path.tolerance + 0.015
        val exact = path.tolerance / 2
        val usual = 5 + expected / 2
        var best = -1.0
        var least = Double.MAX_VALUE
        nearest = Double.MAX_VALUE
        var gone = 0.0
        var start = from - from.toInt()
        for (i in from.toInt() + 1..head) {
            if (path.jumps(i) || skipped(path.part(i))) { start = 0.0; continue }
            val ax = path.x[i - 1]
            val ay = path.y[i - 1]
            val dx = (path.x[i] - ax).toDouble()
            val dy = (path.y[i] - ay).toDouble()
            val square = dx * dx + dy * dy
            val f = if (square < 1e-12) 1.0 else (((x - ax) * dx + (y - ay) * dy) / square).coerceIn(start, 1.0)
            val whole = path.length(i)
            val aside = hypot(ax + f * dx - x, ay + f * dy - y)
            nearest = min(nearest, aside)
            if (aside <= reach) {
                val off = square(aside / exact) + square((gone + (f - start) * whole - expected) / usual)
                if (off < least) { least = off; best = i - 1 + f }
            }
            gone += (1 - start) * whole
            start = 0.0
            // Nothing further on can fit better.
            if (gone > expected && square((gone - expected) / usual) > least) break
        }
        return if (best < 0) null else best
    }

    private fun square(v: Double) = v * v

    /** The place [mm] before the end of move [head]. */
    private fun back(head: Int, mm: Double): Double {
        var i = head
        var left = mm
        while (i > 0 && left > 0) left -= path.length(i--)
        return i.toDouble()
    }

    private companion object {
        /** Klipper plans up to two seconds ahead. After this long, everything it had read is done, in milliseconds. */
        const val DRIVEN = 4_000L

        /** How far back to look for the nozzle the first time, in millimetres. */
        const val REACH = 800.0
        const val NEAR = 150.0
        const val BESIDE = 3.0
    }
}

/** Runs along the path from one known place to the next, so that the nozzle glides instead of hopping four times a second. */
class Glide(private val path: Toolpath) {
    var place = 0.0; private set
    private var goal = 0.0
    private var until = 0L
    private var last = 0L

    val moving: Boolean get() = place < goal

    fun aim(to: Double, now: Long, smooth: Boolean = true) {
        step(now)
        goal = to
        if (!smooth || to < place || path.between(place, to, FAR) >= FAR) place = to
        until = now + STEP
        last = now
    }

    fun step(now: Long): Double {
        if (moving) place = if (now >= until) goal else path.onward(place, path.between(place, goal) * (now - last) / (until - last), goal)
        last = now
        return place
    }

    private companion object {
        /** A little longer than the time between two reports, so that it does not stop in between. */
        const val STEP = 320L

        /** Too far to be shown as one movement. */
        const val FAR = 400.0
    }
}
