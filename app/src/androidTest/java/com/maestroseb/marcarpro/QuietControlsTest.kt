package com.maestroseb.marcarpro

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The floating controls go faint while the screen is used, and come back when touched. */
class QuietControlsTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private lateinit var view: View
    private lateinit var quiet: QuietControls
    @Volatile private var held = false

    @Before fun setUp() = inst.runOnMainSync {
        view = View(inst.targetContext)
        quiet = QuietControls(Handler(Looper.getMainLooper()), { listOf(view to 0.25f) }, { held })
        quiet.wake()
    }

    @After fun tearDown() = inst.runOnMainSync { quiet.stop() }

    private fun on(f: () -> Unit) = inst.runOnMainSync(f)
    private fun pause(ms: Long) = SystemClock.sleep(ms)

    @Test fun usingTheScreenSendsThemAwayInTwoSeconds() {
        on { quiet.screenUsed() }
        pause(1500)
        assertFalse(quiet.faint)
        pause(1500)
        assertTrue(quiet.faint)
        assertEquals(0.25f, view.transitionAlpha, 0.01f)
    }

    @Test fun idleTheyTakeFourSecondsAndATouchBringsThemBack() {
        pause(3200)
        assertFalse(quiet.faint)
        pause(1800)
        assertTrue(quiet.faint)
        var passed = false
        on {
            val now = SystemClock.uptimeMillis()
            val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 1f, 1f, 0)
            quiet.waking { _, _ -> true.also { passed = true } }.onTouch(view, down)
            down.recycle()
        }
        assertTrue("the same touch does its work", passed)
        assertFalse(quiet.faint)
        pause(400)
        assertEquals(1f, view.transitionAlpha, 0.01f)
    }

    @Test fun heldTheyStayAndComeBackIfTheyMust() {
        held = true
        on { quiet.screenUsed() }
        pause(4800)
        assertFalse(quiet.faint)
        held = false
        pause(6500)
        assertTrue(quiet.faint)
        held = true
        on { quiet.sync() }
        assertFalse(quiet.faint)
    }
}
