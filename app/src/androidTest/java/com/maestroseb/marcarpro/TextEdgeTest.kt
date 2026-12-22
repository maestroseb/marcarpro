package com.maestroseb.marcarpro

import android.graphics.Color
import android.os.SystemClock
import android.view.WindowManager
import android.widget.EditText
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What is typed wraps at the screen's right edge, on any paper and wherever the text is. */
class TextEdgeTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context = inst.targetContext
    private val wm = context.getSystemService(WindowManager::class.java)
    private val screen = wm.screenSize()
    private val size = 40 * context.resources.displayMetrics.density
    private val long = "palabras que siguen y siguen hasta llegar al borde de la pantalla ".repeat(4).trim()

    /** Opens the editor on [text], types [typed] after it and gives what would be kept. */
    private fun write(x: Float, text: String, typed: String, wrap: Float = 0f, zoomed: Boolean = false, period: Float = 0f, joined: Boolean = false): TextEditor.Draft? {
        var draft: TextEditor.Draft? = null
        lateinit var ed: TextEditor
        inst.runOnMainSync {
            ed = TextEditor(context, wm)
            ed.onDone = { draft = it }
            ed.open(x, 200f, text, Color.BLACK, size, -1, period, wrap = wrap, zoomed = zoomed, joined = joined)
        }
        SystemClock.sleep(300)
        inst.runOnMainSync {
            if (typed.isNotEmpty()) (TextEditor::class.java.getDeclaredField("field").apply { isAccessible = true }.get(ed) as EditText).append(typed)
            ed.finish(commit = true)
            ed.undock()
        }
        return draft
    }

    private fun right(d: TextEditor.Draft) = d.x + TextBody(context, d.text, d.size, d.period, d.wrap, d.font, d.runs).width

    @Test fun aNewTextStopsAtTheEdge() {
        for (period in listOf(0f, size * 2)) {
            val d = write(screen.x * 0.6f, "", long, period = period)!!
            assertTrue("wraps", d.wrap > 0f)
            assertTrue("${right(d)} of ${screen.x}", right(d) <= screen.x)
        }
    }

    @Test fun aShortTextKeepsNoWidth() = assertEquals(0f, write(100f, "", "hola")!!.wrap, 0f)

    @Test fun aTextMovedToTheRightStopsAtTheEdgeWhenWritten() {
        val d = write(screen.x * 0.7f, "hola", " $long", wrap = screen.x * 0.8f)!!
        assertTrue("${right(d)} of ${screen.x}", right(d) <= screen.x)
    }

    @Test fun openingATextPastTheEdgeLeavesItAsItWas() {
        // Nothing changed, nothing to keep (the width it has may be more than the room there is).
        assertNull(write(screen.x * 0.5f, long, ""))
        assertNull(write(screen.x * 0.5f, long, "", wrap = screen.x * 0.8f))
        assertNull(write(screen.x * 0.8f, "hola", "", wrap = screen.x * 0.8f))
        assertNull(write(100f, long, "", period = size * 2, joined = true))
        // Zoomed in, not even written in: it would be cut again to what shows now.
        assertEquals(screen.x * 0.8f, write(screen.x * 0.5f, long, " y", wrap = screen.x * 0.8f, zoomed = true)!!.wrap, 1f)
    }

    @Test fun anOlderTextWithItsBreaksTakenOutWraps() {
        val d = write(100f, long, " y", zoomed = true, period = size * 2, joined = true)!!
        assertTrue("${right(d)} of ${screen.x}", d.wrap > 0f && right(d) <= screen.x)
    }
}
