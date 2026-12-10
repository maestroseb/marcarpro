package com.maestroseb.marcarpro

import android.content.Context
import android.graphics.Point
import androidx.core.content.edit

/** Remembers the floating controls and ink setup between sessions. */
internal class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("marcar_pro", Context.MODE_PRIVATE)

    var tool: Tool
        get() = Tool.entries.firstOrNull { it.name == sp.getString("tool", null) } ?: Tool.PEN
        set(value) = sp.edit { putString("tool", value.name) }

    var fingerMode: FingerMode
        get() = FingerMode.entries.firstOrNull { it.name == sp.getString("finger_mode", null) } ?: FingerMode.APPS
        set(value) = sp.edit { putString("finger_mode", value.name) }

    /** The pen's colour (a preset or a custom one); see [colorFor]. */
    private var inkColor: Int
        get() {
            if (sp.contains("ink_color")) return sp.getInt("ink_color", DEFAULT_COLOR)
            // Saved by an older version as a position in its palette: carry it over once.
            val old = sp.getInt("color", -1)
            val color = if (old == OLD_AMBER) Presets.COLORS[NEW_YELLOW] else Presets.OLD_COLORS.getOrNull(old) ?: DEFAULT_COLOR
            sp.edit {
                putInt("ink_color", color)
                remove("color")
            }
            return color
        }
        set(value) = sp.edit { putInt("ink_color", value) }

    /** Each ink tool keeps its own colour: the highlighter its own, the rest the pen's. */
    fun colorFor(tool: Tool): Int =
        if (tool == Tool.HIGHLIGHTER) sp.getInt("highlighter_color", Presets.HIGHLIGHTER_COLOR) else inkColor

    fun setColorFor(tool: Tool, color: Int) {
        if (tool == Tool.HIGHLIGHTER) sp.edit { putInt("highlighter_color", color) } else inkColor = color
    }

    /** The three fixed colours next to the orb (blue, red and black until the teacher changes one). */
    val quickColors: List<Int>
        get() {
            val saved = sp.getString("quick_colors", null)?.split(',')?.mapNotNull { it.toIntOrNull() }.orEmpty()
            return if (saved.size == QUICK_COUNT) saved else DEFAULT_QUICK
        }

    fun setQuickColor(slot: Int, color: Int) {
        val list = quickColors.toMutableList()
        if (slot !in list.indices) return
        list[slot] = color
        sp.edit { putString("quick_colors", list.joinToString(",")) }
    }

    /** The letter size of new texts, as a position in [TextEditor.SIZES_DP]. */
    var textSize: Int
        get() = sp.getInt("text_size", 1).coerceIn(TextEditor.SIZES_DP.indices)
        set(value) = sp.edit { putInt("text_size", value) }

    /** The letter last chosen for texts on the school ruling, and off it ([TextFonts]). */
    var textFontRuled: Int
        get() = sp.getInt("text_font_ruled", TextFonts.LIGADA).coerceIn(0, 2)
        set(value) = sp.edit { putInt("text_font_ruled", value) }
    var textFontPlain: Int
        get() = sp.getInt("text_font_plain", TextFonts.NORMAL).coerceIn(0, 2)
        set(value) = sp.edit { putInt("text_font_plain", value) }

    /** The ring's tools in the teacher's order ([RingItem.key]s); empty until reordered. */
    var ringOrder: List<String>
        get() = sp.getString("ring_order", null).orEmpty().split(',').filter { it.isNotEmpty() }
        set(value) = sp.edit { putString("ring_order", value.joinToString(",")) }

    /** Ring tools the teacher took out of the ring. */
    var ringHidden: Set<String>
        get() = sp.getString("ring_hidden", null).orEmpty().split(',').filter { it.isNotEmpty() }.toSet()
        set(value) = sp.edit { putString("ring_hidden", value.joinToString(",")) }

    /** Colours made with the picker, newest first. */
    val customColors: List<Int>
        get() = sp.getString("custom_colors", null).orEmpty().split(',').mapNotNull { it.toIntOrNull() }

    fun addCustomColor(color: Int) {
        val list = (listOf(color) + customColors.filter { it != color }).take(Presets.MAX_CUSTOM_COLORS)
        sp.edit { putString("custom_colors", list.joinToString(",")) }
    }

    /** The whiteboard's background (dots at first). */
    /**
     * When a real keyboard was last typed on in a text (wall clock, ms). Some panels hand Android the
     * keys of a USB keyboard through a virtual device, so no keyboard shows in the device list: a key
     * typed recently is the only sign one is there. 0 = the on-screen keyboard was chosen by hand.
     */
    var realKeyAt: Long
        get() = sp.getLong("real_key_at", 0L)
        set(value) = sp.edit { putLong("real_key_at", value) }

    var paper: Paper
        get() = Paper.entries.firstOrNull { it.name == sp.getString("paper", null) } ?: Paper.DOTS
        set(value) = sp.edit { putString("paper", value.name) }

    /** The whiteboard's paper colour (white at first). */
    var paperColor: PaperColor
        get() = PaperColor.entries.firstOrNull { it.name == sp.getString("paper_color", null) } ?: PaperColor.WHITE
        set(value) = sp.edit { putString("paper_color", value.name) }

    /** The quick board's pages, and the one shown (see [Boards]). */
    var quickPages: Int
        get() = sp.getInt("quick_pages", 1).coerceIn(1, Boards.MAX_PAGES)
        set(value) = sp.edit { putInt("quick_pages", value) }
    var quickPage: Int
        get() = sp.getInt("quick_page", 0)
        set(value) = sp.edit { putInt("quick_page", value) }

    /** The day the quick board was last written on (0: not known yet). */
    var quickDay: Int
        get() = sp.getInt("quick_day", 0)
        set(value) = sp.edit { putInt("quick_day", value) }

    /** The saved board on the whiteboard, or null for the quick board. */
    var currentBoard: String?
        get() = sp.getString("current_board", null)
        set(value) = sp.edit { putString("current_board", value) }

    /** Each ink tool keeps its own thickness; until it has one, the one all tools shared before 1.7.1. */
    fun sizeFor(tool: Tool): Int =
        sp.getInt("size_${tool.name}", sp.getInt("size", 1)).coerceIn(0, Presets.SIZES_DP.lastIndex)

    fun setSizeFor(tool: Tool, index: Int) = sp.edit { putInt("size_${tool.name}", index) }

    var eraserIndex: Int
        get() = sp.getInt("eraser", 1).coerceIn(0, Presets.ERASER_DP.lastIndex)
        set(value) = sp.edit { putInt("eraser", value) }

    /** Remembered once a stylus has been used, for boards that don't declare one. */
    var stylusSeen: Boolean
        get() = sp.getBoolean("stylus_seen", false)
        set(value) = sp.edit { putBoolean("stylus_seen", value) }

    var askedNotifications: Boolean
        get() = sp.getBoolean("asked_notifications", false)
        set(value) = sp.edit { putBoolean("asked_notifications", value) }

    /** The PC's Windows Marcar Pro this panel listens to (see [WindowsBeacon]); null = not paired. */
    var windowsPairedId: String?
        get() = sp.getString("windows_paired_id", null)
        set(value) = sp.edit { putString("windows_paired_id", value) }

    var windowsPairedName: String?
        get() = sp.getString("windows_paired_name", null)
        set(value) = sp.edit { putString("windows_paired_name", value) }

    fun forgetWindows() = sp.edit {
        remove("windows_paired_id")
        remove("windows_paired_name")
        remove("windows_paired_addr")
    }

    /** Last address the paired PC spoke from: Android greets it there directly (no broadcast needed). */
    var windowsPairedAddr: String?
        get() = sp.getString("windows_paired_addr", null)
        set(value) = sp.edit { putString("windows_paired_addr", value) }

    /** Centre of a floating control, in screen pixels; [fallback] until it has been moved. */
    fun position(key: String, fallback: Point): Point =
        if (sp.contains("${key}_x")) Point(sp.getInt("${key}_x", 0), sp.getInt("${key}_y", 0)) else fallback

    fun savePosition(key: String, x: Int, y: Int) = sp.edit {
        putInt("${key}_x", x)
        putInt("${key}_y", y)
    }

    companion object {
        const val QUICK_COUNT = 3
        private val DEFAULT_QUICK = listOf(Presets.COLORS[6], Presets.COLORS[2], Presets.COLORS[0]) // blue, red, black

        const val DEFAULT_COLOR = 0xFFC0392B.toInt() // red: stands out on most lesson content
        const val OLD_AMBER = 4 // the old amber became the new yellow
        const val NEW_YELLOW = 4
    }
}
