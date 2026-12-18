package com.maestroseb.marcarpro

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.core.view.children
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pen writes on the number line, its ink shows on it, and a finger still moves it. */
class PenOnToolsTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var ink: AnnotationView
    private val line: View get() = ink.children.first { it is NumberLineView }

    private val wm get() = instrumentation.targetContext.getSystemService(WindowManager::class.java)
    private var w = 0
    private var h = 0

    /** In a window of its own (the ink is drawn by frames), the size of the screen. */
    private fun open() {
        instrumentation.uiAutomation.executeShellCommand("appops set ${instrumentation.targetContext.packageName} SYSTEM_ALERT_WINDOW allow").close()
        Thread.sleep(500)
        instrumentation.runOnMainSync {
            ink = AnnotationView(instrumentation.targetContext)
            ink.annotating = true
            ink.inkColor = Color.RED
            ink.setBackgroundColor(Color.WHITE)
            val p = WindowManager.LayoutParams(
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT,
            )
            p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            wm.addView(ink, p)
        }
        Thread.sleep(800)
        instrumentation.runOnMainSync {
            w = ink.width
            h = ink.height
            ink.toggleNumberLine {}
        }
        Thread.sleep(800)
    }

    @After
    fun close() = instrumentation.runOnMainSync { wm.removeView(ink) }

    private fun drag(tool: Int, x0: Float, y0: Float, x1: Float, y1: Float) {
        val t0 = SystemClock.uptimeMillis()
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = tool })
        for (k in 0..20) {
            val c = arrayOf(MotionEvent.PointerCoords().apply { x = x0 + (x1 - x0) * k / 20; y = y0 + (y1 - y0) * k / 20; pressure = 1f; size = 1f })
            val action = when (k) { 0 -> MotionEvent.ACTION_DOWN; 20 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
            val source = if (tool == MotionEvent.TOOL_TYPE_FINGER) InputDevice.SOURCE_TOUCHSCREEN else InputDevice.SOURCE_STYLUS
            instrumentation.runOnMainSync {
                val e = MotionEvent.obtain(t0, t0 + k * 16L, action, 1, props, c, 0, 0, 1f, 1f, 0, 0, source, 0)
                ink.dispatchTouchEvent(e)
                e.recycle()
            }
            Thread.sleep(8)
        }
    }

    private fun picture(): Bitmap {
        Thread.sleep(200)
        return instrumentation.uiAutomation.takeScreenshot()!!.copy(Bitmap.Config.ARGB_8888, false)
    }

    private fun reds(b: Bitmap, y: Int) = (0 until w).count { x -> (y - 6..y + 6).any { b.getPixel(x, it).let { p -> Color.red(p) > 200 && Color.green(p) < 60 && Color.blue(p) < 60 } } }

    @Test
    fun thePenWritesOnTheLineAndAFingerMovesIt() {
        open()
        val paper = picture()
        // The strip itself is drawn (in its place under the ink).
        val cy = (line.translationY + line.height * 0.5f).toInt()
        assertTrue("the line shows", (0 until w step 4).any { x -> paper.getPixel(x, cy) != paper.getPixel(x, h / 8) })
        val before = line.translationX to line.translationY
        drag(MotionEvent.TOOL_TYPE_STYLUS, w * 0.4f, cy.toFloat(), w * 0.6f, cy.toFloat())
        assertEquals("the pen doesn't move it", before, line.translationX to line.translationY)
        val shot = picture()
        java.io.File(instrumentation.targetContext.cacheDir, "pen.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val wet = reds(shot, cy)
        Thread.sleep(1500)
        val dry = reds(picture(), cy)
        assertTrue("its ink shows on it, at full strength (wet $wet, dry $dry)", wet > w * 0.18f && dry > w * 0.18f)
        // The strip's lower band, with a finger.
        val low = line.translationY + line.height * 0.5f + 1f
        val y = generateSequence(low) { it + 4f }.takeWhile { it < line.translationY + line.height }
            .lastOrNull { (line as MathTool).hitsParent(w * 0.5f, it) }!!
        drag(MotionEvent.TOOL_TYPE_FINGER, w * 0.5f, y - 4f, w * 0.5f, y - 204f)
        assertTrue("a finger moves it (${before.second} → ${line.translationY})", line.translationY < before.second - 100f)
    }

    /** What was written on the line is taken by a finger on it; the line stays, and moves elsewhere. */
    @Test
    fun aFingerTakesWhatWasWrittenOnTheLine() {
        open()
        val y = line.translationY + line.height * 0.5f
        drag(MotionEvent.TOOL_TYPE_STYLUS, w * 0.4f, y, w * 0.6f, y)
        Thread.sleep(1500)
        val before = line.translationX to line.translationY
        drag(MotionEvent.TOOL_TYPE_FINGER, w * 0.5f, y, w * 0.5f, y - h * 0.3f)
        assertEquals("the line stays", before, line.translationX to line.translationY)
        Thread.sleep(1500)
        assertTrue("its ink went with the finger", reds(picture(), y.toInt()) < w * 0.02f)
    }

    /** The same for what was written elsewhere and dragged or thrown onto the line. */
    @Test
    fun aFingerTakesWhatWasMovedOntoTheLine() {
        open()
        val y = line.translationY + line.height * 0.5f
        val away = if (y > h / 2f) y - h * 0.35f else y + h * 0.35f
        drag(MotionEvent.TOOL_TYPE_STYLUS, w * 0.4f, away, w * 0.6f, away)
        Thread.sleep(1500)
        val before = line.translationX to line.translationY
        drag(MotionEvent.TOOL_TYPE_FINGER, w * 0.5f, away, w * 0.5f, y)
        Thread.sleep(3000) // wherever it slides to, if it was let go fast
        val p = picture()
        val top = line.translationY.toInt()
        val at = (top + 10 until top + line.height - 10 step 6).maxByOrNull { reds(p, it) }!!
        assertTrue("it lies on the line", reds(p, at) > w * 0.15f)
        drag(MotionEvent.TOOL_TYPE_FINGER, w * 0.5f, at.toFloat(), w * 0.5f, away)
        assertEquals("the line stays", before, line.translationX to line.translationY)
        Thread.sleep(1500)
        assertTrue("its ink went with the finger", reds(picture(), at) < w * 0.02f)
    }

    /** A picture doesn't hide a tool laid on it, nor the ink written on the tool. */
    @Test
    fun aToolShowsOverAPicture() {
        open()
        val blue = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        instrumentation.runOnMainSync {
            ink.showBoard(ink.newBoard(listOf(Stroke.picture(blue, null, 0f, 0f, w.toFloat(), h.toFloat()).apply { group = 1 })))
        }
        Thread.sleep(800)
        val y = (line.translationY + line.height * 0.5f)
        drag(MotionEvent.TOOL_TYPE_STYLUS, w * 0.4f, y, w * 0.6f, y)
        Thread.sleep(1500)
        val p = picture()
        assertTrue("the ink on it shows", reds(p, y.toInt()) > w * 0.18f)
        val pale = (0 until h).count { k -> p.getPixel(w / 4, k).let { Color.red(it) > 150 && Color.green(it) > 150 } }
        assertTrue("the line shows over the picture ($pale px)", pale > line.height / 4)
    }
}
