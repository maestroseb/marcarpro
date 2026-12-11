package com.maestroseb.marcarpro

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EraserGrowthTest {
    // Both 3840×2160: the ViewBoard at 480 dpi (720 dp tall), the SMART at 320 (1080 dp).
    private val viewBoard = EraserGrowth.unit(2160, 3f)
    private val smart = EraserGrowth.unit(2160, 2f)

    /** A hand at [pxPerMs] for [ms], reported every [step] ms. */
    private fun sweep(g: EraserGrowth, pxPerMs: Float, ms: Long, step: Long, unit: Float, from: Long = 0): Float {
        var t = from
        while (t < from + ms) {
            t += step
            g.move(pxPerMs * step, t, unit)
        }
        return g.factor
    }

    @Test
    fun sameHandGrowsAlikeOnBothBoards() {
        for (v in listOf(0.5f, 1.5f, 2.5f, 4f)) for (ms in listOf(40L, 80L, 160L, 400L)) {
            val a = sweep(EraserGrowth(0), v, ms, 10, viewBoard)
            for (step in listOf(1L, 2L, 4L, 5L, 8L)) {
                assertEquals("$v px/ms, $ms ms, every $step", a, sweep(EraserGrowth(0), v, ms, step, smart), 0.2f)
            }
        }
    }

    @Test
    fun carefulRubKeepsTheSizeAndASweepGrowsAndSettles() {
        assertEquals(1f, sweep(EraserGrowth(0), 1f, 1000, 10, smart), 0.001f)
        val g = EraserGrowth(0)
        assertTrue(sweep(g, 5f, 30, 5, smart) < 2f) // not at once
        assertTrue(sweep(g, 5f, 300, 5, smart, 30) > 2.8f)
        assertTrue(sweep(g, 0.2f, 900, 5, smart, 330) < 1.1f)
    }

    /** The same on the ViewBoard as before (what was per sample, every 10 ms). */
    @Test
    fun viewBoardFeelsAsItDid() {
        for (v in listOf(1.5f, 2.5f, 4f)) {
            var speed = 0f
            var old = 1f
            val g = EraserGrowth(0)
            for (k in 1..40) {
                speed += (v / 3f - speed) * 0.3f
                val target = 1f + 2f * ((speed - 0.35f) / 0.95f).coerceIn(0f, 1f)
                old += (target - old) * if (target > old) 0.35f else 0.06f
                g.move(v * 10, k * 10L, viewBoard)
                assertEquals(old, g.factor, 0.05f)
            }
        }
    }
}
