package com.maestroseb.marcarpro

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TextRunsTest {
    private val b = TextRun.BOLD
    private val i = TextRun.ITALIC

    @Test
    fun `plain letters have no runs`() {
        val s = TextStyles()
        s.load(emptyList(), 5)
        assertTrue(s.runs().isEmpty())
    }

    @Test
    fun `runs round trip through the letters`() {
        val runs = listOf(TextRun(2, 0, 0), TextRun(3, b, 0), TextRun(1, b or i, 0xFFFF0000.toInt()), TextRun(2, 0, 0))
        val s = TextStyles()
        s.load(runs, 8)
        assertEquals(runs, s.runs())
    }

    @Test
    fun `runs shorter or longer than the text are padded or cut`() {
        val s = TextStyles()
        s.load(listOf(TextRun(3, b, 0)), 5)
        assertEquals(listOf(TextRun(3, b, 0), TextRun(2, 0, 0)), s.runs())
        s.load(listOf(TextRun(30, i, 0)), 4)
        assertEquals(listOf(TextRun(4, i, 0)), s.runs())
    }

    @Test
    fun `new letters take the style of the one before`() {
        val s = TextStyles()
        s.load(listOf(TextRun(2, b, 0), TextRun(2, 0, 0)), 4)
        s.edit(2, 0, 2, 0) // typed after the bold ones
        assertEquals(listOf(TextRun(4, b, 0), TextRun(2, 0, 0)), s.runs())
    }

    @Test
    fun `typing at the start takes the first letter's style`() {
        val s = TextStyles()
        s.load(listOf(TextRun(2, i, 0)), 2)
        s.edit(0, 0, 1, 0)
        assertEquals(listOf(TextRun(3, i, 0)), s.runs())
    }

    @Test
    fun `replacing letters takes the style of the first replaced`() {
        val s = TextStyles()
        s.load(listOf(TextRun(1, b, 0), TextRun(3, 0, 0), TextRun(1, i, 0)), 5)
        s.edit(1, 3, 2, 0) // three plain letters replaced by two
        assertEquals(listOf(TextRun(1, b, 0), TextRun(2, 0, 0), TextRun(1, i, 0)), s.runs())
        s.load(listOf(TextRun(2, b, 0), TextRun(2, 0, 0)), 4)
        s.edit(1, 2, 1, 0) // a bold and a plain one replaced by one: bold
        assertEquals(listOf(TextRun(2, b, 0), TextRun(1, 0, 0)), s.runs())
    }

    @Test
    fun `withoutColor clears the inks and joins neighbours`() {
        val red = 0xFFFF0000.toInt()
        assertEquals(listOf(TextRun(3, b, 0)), listOf(TextRun(1, b, 0), TextRun(2, b, red)).withoutColor())
        assertTrue(listOf(TextRun(1, 0, 0), TextRun(2, 0, red)).withoutColor().isEmpty())
    }

    @Test
    fun `an emptied text types with the pending style`() {
        val s = TextStyles()
        s.load(listOf(TextRun(2, b, 0)), 2)
        s.edit(0, 2, 0, 0)
        assertEquals(0, s.size)
        s.edit(0, 0, 3, i)
        assertEquals(listOf(TextRun(3, i, 0)), s.runs())
    }

    @Test
    fun `deleting keeps the other letters' styles in place`() {
        val s = TextStyles()
        s.load(listOf(TextRun(1, 0, 0), TextRun(1, b, 0), TextRun(1, i, 0)), 3)
        s.edit(1, 1, 0, 0)
        assertEquals(listOf(TextRun(1, 0, 0), TextRun(1, i, 0)), s.runs())
    }

    @Test
    fun `toggle turns all on unless all have it`() {
        val s = TextStyles()
        s.load(listOf(TextRun(1, b, 0), TextRun(2, 0, 0)), 3)
        assertFalse(s.all(0, 3, b))
        assertTrue(s.toggle(0, 3, b))
        assertTrue(s.all(0, 3, b))
        assertFalse(s.toggle(0, 3, b))
        assertTrue(s.runs().isEmpty())
    }

    @Test
    fun `a colour equal to the text's own clears the letter's`() {
        val s = TextStyles()
        s.load(emptyList(), 3)
        s.paint(0, 2, 0xFFFF0000.toInt(), 0xFF000000.toInt())
        assertEquals(listOf(TextRun(2, 0, 0xFFFF0000.toInt()), TextRun(1, 0, 0)), s.runs())
        s.paint(0, 1, 0xFF000000.toInt(), 0xFF000000.toInt())
        assertEquals(listOf(TextRun(1, 0, 0), TextRun(1, 0, 0xFFFF0000.toInt()), TextRun(1, 0, 0)), s.runs())
        s.clearColors()
        assertTrue(s.runs().isEmpty())
    }

    @Test
    fun `extras round trip after the words`() {
        val runs = listOf(TextRun(2, b, 0), TextRun(1, i, 0xFF00FF00.toInt()))
        val words = "mamá".toByteArray()
        val (w, e) = TextExtras.decode(TextExtras(true, 321.5f, runs).encode(words))
        assertArrayEquals(words, w)
        assertNotNull(e)
        assertTrue(e!!.hard)
        assertEquals(321.5f, e.wrap, 0f)
        assertEquals(runs, e.runs)
    }

    @Test
    fun `an older text has no extras`() {
        val words = "hola\nmundo".toByteArray()
        val (w, e) = TextExtras.decode(words)
        assertArrayEquals(words, w)
        assertNull(e)
    }

    @Test
    fun `damaged extras leave the words`() {
        val words = "hola".toByteArray()
        val bad = words + byteArrayOf(0, 1, 0)
        val (w, e) = TextExtras.decode(bad)
        assertArrayEquals(words, w)
        assertNull(e)
    }

    // One letter is 10 wide, as in a monospaced font.
    private val width = { s: String -> s.length * 10f }

    @Test
    fun `unbake turns wrap breaks into spaces and keeps a short line the teacher ended`() {
        // The lines went as far as 30 (three letters).
        val text = "abc\nde\nfgh"
        val out = Unbake.run(text, { a, e -> width(text.substring(a, e)) }, width)
        // «de» (20) + " fgh" (40) > 30: the break after it was a wrap. «abc» (30) + " de" (30) > 30 too.
        assertEquals("abc de fgh", out)
        val short = "abc\nd\nef"
        // «d» (10) + " ef" (30) = 40 > 29.1: a wrap too; but a short line before a short word stays.
        val kept = "abcdef\nx\ny"
        val out2 = Unbake.run(kept, { a, e -> width(kept.substring(a, e)) }, width)
        assertEquals("abcdef x\ny", out2)
        assertNull(Unbake.run("no breaks", { _, _ -> 1f }, width))
        assertEquals("abc d ef", Unbake.run(short, { a, e -> width(short.substring(a, e)) }, width))
    }

    @Test
    fun `unbake keeps a break when the next word would have fitted`() {
        val text = "abcdefgh\nx\nyz"
        // Widest line 80: «x» (10) + " yz" (30) = 40 fits, so that break is the teacher's.
        val out = Unbake.run(text, { a, e -> width(text.substring(a, e)) }, width)
        // «abcdefgh» + " x" = 100 > 77.6: a wrap.
        assertEquals("abcdefgh x\nyz", out)
    }
}
