package com.maestroseb.marcarpro

import kotlin.math.exp
import kotlin.math.max

/**
 * How much the eraser has grown with the hand's speed (1 = the size the teacher chose). A hand
 * sweeping fast means a big area is going: it grows soon and shrinks back gently, so careful rubbing
 * keeps the chosen size.
 *
 * The speed is measured against the height of the screen, not in dp: a SMART board has 1080 dp and a
 * ViewBoard 720 on the same glass, so the same hand looked 1.5 times faster there. And everything goes
 * by time, not by sample: a panel that reports more often made it grow in an instant.
 */
class EraserGrowth(private var at: Long) {
    var factor = 1f
        private set
    private var speed = 0f
    private var way = 0f

    /** The hand moved [moved] px by [time]; [unit] is the screen's height / 720, in px. */
    fun move(moved: Float, time: Long, unit: Float) {
        way += moved
        val dt = time - at
        // Samples may come in bursts with hardly any time between them: their way is kept till then.
        if (dt < MIN_STEP_MS) return
        at = time
        val now = way / unit / dt
        way = 0f
        speed += (now - speed) * share(dt, SPEED_MS)
        val push = ((speed - SLOW) / (FAST - SLOW)).coerceIn(0f, 1f)
        val target = 1f + (MOST - 1f) * push
        factor += (target - factor) * share(dt, if (target > factor) GROW_MS else SHRINK_MS)
    }

    private fun share(dt: Long, ms: Float) = 1f - exp(-dt / ms)

    companion object {
        const val MOST = 3f

        // Units per ms: a careful rub stays under SLOW, a sweep of the arm passes FAST.
        private const val SLOW = 0.35f
        private const val FAST = 1.3f

        // What it takes to get 63 % of the way (as it felt right on the ViewBoard).
        private const val SPEED_MS = 28f
        private const val GROW_MS = 23f
        private const val SHRINK_MS = 160f
        private const val MIN_STEP_MS = 8L

        /** A screen's unit: 1 dp on the ViewBoard (720 dp tall); never under 1 dp (phones). */
        fun unit(shortSide: Int, dp: Float) = max(dp, shortSide / 720f)
    }
}
