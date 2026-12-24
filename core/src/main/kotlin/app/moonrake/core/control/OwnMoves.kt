package app.moonrake.core.control

/**
 * Keeps track of jogs and extrusions sent by this app. Klipper reports "busy" during a move and for a moment after it,
 * which would block tapping an arrow twice. And until the next status update the reported position is out of date, which
 * would let two quick taps go further than one is allowed to.
 */
internal class OwnMoves {
    class Ticket(val axis: Char?, val target: Double, val sentAt: Long)

    private val open = ArrayList<Ticket>()
    private val expected = HashMap<Char, Pair<Double, Long>>()
    private var lastEnd: Long? = null
    private var ownSpell = false

    /** Call when the printer starts or stops being busy. A busy spell is ours if a move from here set it off. */
    @Synchronized fun busyChanged(busy: Boolean, now: Long) { ownSpell = busy && (open.isNotEmpty() || justEnded(now)) }

    /** True when nothing but our own moves keeps the printer busy. */
    @Synchronized fun only(busy: Boolean, now: Long): Boolean {
        // Klipper answers a jog at once unless other G-code is in the way.
        if (open.any { now - it.sentAt > STUCK_MS }) return false
        return !busy || ownSpell || open.isNotEmpty() || justEnded(now)
    }

    /** Null when too many are waiting already. */
    @Synchronized fun begin(axis: Char?, target: Double, now: Long): Ticket? {
        if (open.size >= MAX_OPEN) return null
        val t = Ticket(axis, target, now)
        open += t
        if (axis != null) expected[axis] = target to now
        return t
    }

    @Synchronized fun end(t: Ticket, ok: Boolean, now: Long) {
        open -= t
        lastEnd = now
        if (t.axis == null) return
        if (ok) expected[t.axis]?.let { expected[t.axis] = it.first to now } else expected.remove(t.axis)
    }

    /** Where the axis is heading, as long as the reported position may lag behind. */
    @Synchronized fun expected(axis: Char, now: Long): Double? =
        expected[axis]?.takeIf { (_, at) -> open.any { it.axis == axis } || now - at < LAG_MS }?.first

    private fun justEnded(now: Long) = lastEnd?.let { now - it < LAG_MS } == true

    private companion object {
        const val MAX_OPEN = 5
        const val STUCK_MS = 4_000L

        /** Status updates arrive every 250 ms. This leaves room for a slow link. */
        const val LAG_MS = 1_000L
    }
}
