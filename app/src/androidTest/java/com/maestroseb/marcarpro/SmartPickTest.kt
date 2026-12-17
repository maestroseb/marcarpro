package com.maestroseb.marcarpro

import android.graphics.Color
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import androidx.core.graphics.createBitmap
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test

/** Things on top of each other: a finger takes the one it is on, not the one on top. */
class SmartPickTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val d = instrumentation.targetContext.resources.displayMetrics.density
    private lateinit var ink: AnnotationView

    /** A pen line through [p] (dp), of its own group. */
    private fun line(group: Int, vararg p: Pair<Float, Float>) = Stroke(InkTool.PEN, Color.BLACK, 4 * d, speedUnit = 14 * d).apply {
        for ((a, b) in p.toList().zipWithNext()) for (k in 0..10) add((a.first + (b.first - a.first) * k / 10) * d, (a.second + (b.second - a.second) * k / 10) * d, 1f)
        finish()
        this.group = group
    }

    private fun box(group: Int, l: Float, t: Float, r: Float, b: Float) = line(group, l to t, r to t, r to b, l to b, l to t)

    private fun picture(group: Int, l: Float, t: Float, r: Float, b: Float) =
        Stroke.picture(createBitmap(10, 10), null, l * d, t * d, r * d, b * d).apply { this.group = group }

    private fun open(vararg s: Stroke) = instrumentation.runOnMainSync {
        ink = AnnotationView(instrumentation.targetContext)
        ink.annotating = true
        val w = View.MeasureSpec.makeMeasureSpec((900 * d).toInt(), View.MeasureSpec.EXACTLY)
        ink.measure(w, w)
        ink.layout(0, 0, (900 * d).toInt(), (900 * d).toInt())
        ink.showBoard(ink.newBoard(s.toList(), paper = true))
    }

    private fun at(x: Float, y: Float): Int? {
        var g: Int? = null
        instrumentation.runOnMainSync { g = ink.groupAt(x * d, y * d) }
        return g
    }

    private fun finger(x0: Float, y0: Float, x1: Float, y1: Float) {
        val t0 = SystemClock.uptimeMillis()
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER })
        for (k in 0..10) {
            val c = arrayOf(MotionEvent.PointerCoords().apply { x = (x0 + (x1 - x0) * k / 10) * d; y = (y0 + (y1 - y0) * k / 10) * d; pressure = 1f; size = 1f })
            val action = when (k) { 0 -> MotionEvent.ACTION_DOWN; 10 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
            instrumentation.runOnMainSync {
                val e = MotionEvent.obtain(t0, t0 + k * 40L, action, 1, props, c, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
                ink.dispatchTouchEvent(e)
                e.recycle()
            }
            Thread.sleep(40) // slowly: nothing flies
        }
        if (x0 != x1 || y0 != y1) Thread.sleep(100)
    }

    @Test
    fun theNearestLineIsTakenNotTheOneOnTop() {
        open(line(1, 100f to 100f, 400f to 100f), line(2, 100f to 112f, 400f to 112f))
        assertEquals(1, at(250f, 99f))
        assertEquals(2, at(250f, 113f))
        assertEquals(null, at(250f, 200f))
    }

    @Test
    fun inkOnAPictureGoesBeforeItAndUnderItIsHidden() {
        open(line(1, 100f to 150f, 400f to 150f), picture(2, 50f, 50f, 450f, 450f), line(3, 100f to 300f, 400f to 300f))
        assertEquals("ink on the picture", 3, at(250f, 302f))
        assertEquals("the picture, away from that ink", 2, at(250f, 220f))
        assertEquals("what it covers isn't there", 2, at(250f, 150f))
    }

    @Test
    fun aSelectedBoxDoesNotCoverWhatLiesInside() {
        val inside = line(1, 200f to 300f, 300f to 300f)
        val around = box(2, 100f, 100f, 500f, 500f)
        open(inside, around)
        finger(100f, 300f, 100f, 300f) // a tap on the frame: it is selected
        val frame = around.bounds.left
        val before = inside.bounds.top
        finger(250f, 300f, 250f, 380f)
        assertEquals("the line in it moves", before + 80 * d, inside.bounds.top, 9 * d) // (the last step comes with the lift)
        assertEquals("the frame stays", frame, around.bounds.left, 1f)
    }

    @Test
    fun theBlankOfASelectedBoxStillMovesIt() {
        val around = box(2, 100f, 100f, 500f, 500f)
        open(line(1, 200f to 300f, 300f to 300f), around)
        finger(100f, 300f, 100f, 300f)
        val before = around.bounds.top
        finger(400f, 420f, 400f, 480f)
        assertEquals(before + 60 * d, around.bounds.top, 9 * d) // (the last step comes with the lift)
    }
}
