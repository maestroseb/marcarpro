package com.maestroseb.marcarpro

/**
 * [n] letters (UTF-16 units) of a typed text in one style, one run after another from the text's
 * start (as saved). [flags] is [BOLD] and/or [ITALIC]; [color] is the letters' own ink (0: the text's).
 * Pure data: the same idea as the Windows version's `Run`.
 */
data class TextRun(val n: Int, val flags: Int, val color: Int) {
    companion object {
        const val BOLD = 1
        const val ITALIC = 2
    }
}

/**
 * Each letter's own style while a text is typed, kept in step with the field's text (see [edit]).
 * Flat arrays rather than a list of objects: typing touches them letter by letter.
 */
internal class TextStyles {
    private var flags = IntArray(32)
    private var colors = IntArray(32)

    var size = 0
        private set

    private fun room(n: Int) {
        if (n <= flags.size) return
        val cap = maxOf(n, flags.size * 2)
        flags = flags.copyOf(cap)
        colors = colors.copyOf(cap)
    }

    fun flagsAt(i: Int) = flags[i]
    fun colorAt(i: Int) = colors[i]

    /** Each letter's style from [runs], for a text [len] units long (a damaged file's runs are cut or padded). */
    fun load(runs: List<TextRun>, len: Int) {
        room(len)
        size = len
        flags.fill(0, 0, len)
        colors.fill(0, 0, len)
        var at = 0
        for (r in runs) {
            val end = minOf(len, at + maxOf(0, r.n))
            for (k in at until end) {
                flags[k] = r.flags
                colors[k] = r.color
            }
            at = end
        }
    }

    /** The runs of the first [len] letters: none when every letter is plain. */
    fun runs(len: Int = size): List<TextRun> {
        val n = minOf(len, size)
        if ((0 until n).all { flags[it] == 0 && colors[it] == 0 }) return emptyList()
        val out = ArrayList<TextRun>()
        var from = 0
        for (k in 1..n) {
            if (k == n || flags[k] != flags[from] || colors[k] != colors[from]) {
                out += TextRun(k - from, flags[from], colors[from])
                from = k
            }
        }
        return out
    }

    /**
     * The field's text changed: [before] letters at [start] were replaced by [count] new ones. The new
     * letters take the style of the one before them (as in any word processor), or the first letter's
     * at the start; in a text emptied they take [pending] (bold or italic pressed before typing).
     */
    fun edit(start: Int, before: Int, count: Int, pending: Int) {
        val end = minOf(size, start + before)
        val s = minOf(start, end)
        // The letters that stay, closed up over the ones that went.
        val remaining = size - (end - s)
        val flag: Int
        val colour: Int
        if (remaining == 0) {
            flag = pending
            colour = 0
        } else {
            // Letters that replace others (an IME recomposing, an autocorrect) take the style of the
            // first one replaced; a plain insertion, the letter before it, else the first one that stays.
            val from = if (end > s) s else if (s > 0) s - 1 else end
            flag = flags[from]
            colour = colors[from]
        }
        val total = remaining + count
        room(total)
        flags.copyInto(flags, s + count, end, size)
        colors.copyInto(colors, s + count, end, size)
        for (k in s until s + count) {
            flags[k] = flag
            colors[k] = colour
        }
        size = total
    }

    /** Whether every letter from [from] to [to] has [flag]. */
    fun all(from: Int, to: Int, flag: Int): Boolean {
        for (k in from until minOf(to, size)) if (flags[k] and flag == 0) return false
        return to > from
    }

    /** [flag] on the letters, all of them if any lacks it, else off. Returns whether it is on now. */
    fun toggle(from: Int, to: Int, flag: Int): Boolean {
        val on = !all(from, to, flag)
        for (k in from until minOf(to, size)) flags[k] = if (on) flags[k] or flag else flags[k] and flag.inv()
        return on
    }

    /** [color] on the letters ([ownColor]: the text's own, which clears theirs). */
    fun paint(from: Int, to: Int, color: Int, ownColor: Int) {
        for (k in from until minOf(to, size)) colors[k] = if (color == ownColor) 0 else color
    }

    fun clearColors() = colors.fill(0, 0, size)
}

/** The runs with no letter's own ink, equal neighbours joined (none when all are plain). */
internal fun List<TextRun>.withoutColor(): List<TextRun> {
    val out = ArrayList<TextRun>()
    for (r in this) {
        val last = out.lastOrNull()
        if (last != null && last.flags == r.flags) out[out.lastIndex] = TextRun(last.n + r.n, r.flags, 0) else out += TextRun(r.n, r.flags, 0)
    }
    return if (out.all { it.flags == 0 }) emptyList() else out
}

/**
 * Older texts on the school ruling were saved with a line break where each line wrapped. Those breaks
 * go back to spaces, so the text can wrap at another width. A break counts as a wrap when the next
 * line's first word wouldn't have fitted on its line (the longest line says how far lines went); a
 * short line the teacher ended keeps its break. Same length: the letters' styles stay where they were.
 */
internal object Unbake {
    /**
     * The text with those breaks as spaces, or null when none changes. [widthOf] measures the letters
     * from..to of [text]; [wordWidth] measures a space and a word.
     */
    fun run(text: String, widthOf: (Int, Int) -> Float, wordWidth: (String) -> Float): String? {
        if ('\n' !in text) return null
        val ranges = ArrayList<IntArray>()
        var st = 0
        for (i in text.indices) {
            if (text[i] == '\n') {
                ranges += intArrayOf(st, i)
                st = i + 1
            }
        }
        ranges += intArrayOf(st, text.length)
        val ws = FloatArray(ranges.size) { widthOf(ranges[it][0], ranges[it][1]) }
        val most = ws.max()
        val out = text.toCharArray()
        for (i in 0 until ranges.size - 1) {
            val (a, e) = ranges[i + 1]
            if (ws[i] <= 0f || e <= a) continue
            val sp = text.indexOf(' ', a)
            val end = if (sp in a until e) sp else e
            val word = " " + text.substring(a, end)
            if (ws[i] + wordWidth(word) > most * 0.97f) out[ranges[i][1]] = ' '
        }
        val result = String(out)
        return if (result != text) result else null
    }
}

/**
 * What a saved text carries besides its words: whether all its line breaks are the teacher's
 * ([hard]), the width its lines wrap at (board units, 0: no wrapping) and its letters' [runs].
 * It follows the words after a NUL (a typed text never holds one), so an older file's text, which
 * has no NUL, reads as before with none of this.
 */
internal class TextExtras(val hard: Boolean, val wrap: Float, val runs: List<TextRun>) {
    fun encode(words: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream(words.size + 16 + 9 * runs.size)
        val data = java.io.DataOutputStream(out)
        data.write(words)
        data.writeByte(0)
        data.writeByte(if (hard) 1 else 0)
        data.writeFloat(wrap)
        data.writeInt(runs.size)
        for (r in runs) {
            data.writeInt(r.n)
            data.writeByte(r.flags)
            data.writeInt(r.color)
        }
        return out.toByteArray()
    }

    companion object {
        /** Only worth writing when it says something (a text of an older file has none of it). */
        fun needed(hard: Boolean, wrap: Float, runs: List<TextRun>) = hard || wrap > 0f || runs.isNotEmpty()

        /** The words and the extras of a saved text's bytes (the extras null when there are none or they're damaged). */
        fun decode(bytes: ByteArray): Pair<ByteArray, TextExtras?> {
            val nul = bytes.indexOf(0)
            if (nul < 0) return bytes to null
            val words = bytes.copyOfRange(0, nul)
            return try {
                val data = java.io.DataInputStream(java.io.ByteArrayInputStream(bytes, nul + 1, bytes.size - nul - 1))
                val hard = data.readUnsignedByte() != 0
                val wrap = data.readFloat()
                val n = data.readInt()
                if (n !in 0..MAX_RUNS) return words to null
                val runs = List(n) { TextRun(data.readInt(), data.readUnsignedByte(), data.readInt()) }
                words to TextExtras(hard, if (wrap.isFinite() && wrap > 0f) wrap else 0f, runs)
            } catch (_: java.io.IOException) {
                words to null
            }
        }

        private const val MAX_RUNS = 100_000
    }
}
