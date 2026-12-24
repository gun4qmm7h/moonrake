package app.moonrake.core.control

/**
 * Movement stays locked until the user confirms once. That opens it for [HOLD_MS]; every move made in that time starts
 * the period again, up to [MAX_MS] after the confirmation. Leaving the screen or a starting print locks it at once.
 */
data class MotionLock(private val openedAt: Long? = null, private val until: Long = 0) {
    fun open(now: Long): MotionLock = MotionLock(now, now + HOLD_MS)

    fun moved(now: Long): MotionLock {
        val from = openedAt ?: return this
        return if (!isOpen(now)) MotionLock() else MotionLock(from, minOf(now + HOLD_MS, from + MAX_MS))
    }

    fun isOpen(now: Long): Boolean = openedAt != null && now >= openedAt && now < until

    fun secondsLeft(now: Long): Int = if (isOpen(now)) ((until - now + 999) / 1000).toInt() else 0

    companion object {
        const val HOLD_MS = 60_000L
        const val MAX_MS = 300_000L
    }
}
