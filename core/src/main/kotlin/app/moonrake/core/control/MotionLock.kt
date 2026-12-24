package app.moonrake.core.control

/**
 * Movement stays locked until the user confirms once. That opens it for [HOLD_MS]; every move made in that time starts
 * the period again, up to [MAX_MS] after the confirmation. Leaving the screen or a starting print locks it at once.
 *
 * [era] is the printer's situation it was opened in, see [app.moonrake.core.session.SessionState.era]. It is good for no other.
 */
data class MotionLock(private val openedAt: Long? = null, private val until: Long = 0, val era: Int = 0) {
    fun open(now: Long, era: Int = 0): MotionLock = MotionLock(now, now + HOLD_MS, era)

    fun moved(now: Long): MotionLock {
        val from = openedAt ?: return this
        return if (!isOpen(now)) MotionLock() else MotionLock(from, minOf(now + HOLD_MS, from + MAX_MS), era)
    }

    fun isOpen(now: Long): Boolean = openedAt != null && now >= openedAt && now < until

    fun secondsLeft(now: Long): Int = if (isOpen(now)) ((until - now + 999) / 1000).toInt() else 0

    companion object {
        const val HOLD_MS = 60_000L
        const val MAX_MS = 300_000L
    }
}
