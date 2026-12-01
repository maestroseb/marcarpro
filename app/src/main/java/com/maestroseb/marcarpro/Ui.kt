package com.maestroseb.marcarpro

import android.content.Context
import android.util.TypedValue
import android.view.InputDevice
import android.view.View
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation

internal fun Context.dp(value: Float): Float = value * resources.displayMetrics.density
internal fun Context.dpi(value: Float): Int = (dp(value) + 0.5f).toInt()
internal fun Context.sp(value: Float): Float =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)

internal fun View.dp(value: Float): Float = context.dp(value)
internal fun View.dpi(value: Float): Int = context.dpi(value)

/** Design tokens for the overlay UI, which is built in code rather than XML. */
internal object Tokens {
    const val ACCENT = 0xFF0A84FF.toInt()
}

/**
 * The overlay's typeface (1.6): Atkinson Hyperlegible, drawn by the Braille Institute to be told
 * apart at a glance, from across a classroom. Loaded once; the system font if it can't be.
 */
internal object Fonts {
    private var regular: android.graphics.Typeface? = null
    private var bold: android.graphics.Typeface? = null

    fun regular(c: Context) = regular ?: load(c, R.font.atkinson_regular).also { regular = it }
    fun bold(c: Context) = bold ?: load(c, R.font.atkinson_bold).also { bold = it }

    /** The school letter (Playwrite España), for texts on the school ruling. */
    private var school: android.graphics.Typeface? = null
    fun school(c: Context) = school ?: load(c, R.font.playwrite_es).also { school = it }

    /** The print school letter (Andika: «a» and «g» as written by hand). */
    private var print: android.graphics.Typeface? = null
    fun print(c: Context) = print ?: load(c, R.font.andika_regular).also { print = it }

    /** A text's letter ([TextFonts]). */
    fun text(c: Context, font: Int) = when (font) {
        TextFonts.LIGADA -> school(c)
        TextFonts.IMPRENTA -> print(c)
        else -> regular(c)
    }

    private fun load(c: Context, res: Int) =
        runCatching { androidx.core.content.res.ResourcesCompat.getFont(c, res) }.getOrNull() ?: android.graphics.Typeface.DEFAULT
}

/**
 * The letters a typed text may have (the writing bar's «Letra»): the joined school letter, the print
 * school letter and Atkinson Hyperlegible. Unknown (-1, texts saved before): the joined one on the
 * school ruling, else the normal one.
 */
internal object TextFonts {
    const val LIGADA = 0
    const val IMPRENTA = 1
    const val NORMAL = 2
    val NAMES = intArrayOf(R.string.font_joined, R.string.font_print, R.string.font_normal)

    /** Each one's x-height (in em), from its OS/2 table: on the ruling the small letters fill the body. */
    private val X_HEIGHT = floatArrayOf(0.5f, 0.508f, 0.496f)

    fun resolve(font: Int, period: Float) = if (font in 0..2) font else if (period > 0f) LIGADA else NORMAL
    fun xHeight(font: Int) = X_HEIGHT[font.coerceIn(0, 2)]
}

/** Springy press feedback: shrinks on touch, bounces back on release. */
internal class PressSpring(view: View) {
    private val x = SpringAnimation(view, DynamicAnimation.SCALE_X, 1f)
    private val y = SpringAnimation(view, DynamicAnimation.SCALE_Y, 1f)

    init {
        for (s in listOf(x, y)) {
            s.spring.stiffness = 900f
            s.spring.dampingRatio = 0.5f
        }
    }

    fun press(down: Boolean) {
        val target = if (down) 0.86f else 1f
        x.animateToFinalPosition(target)
        y.animateToFinalPosition(target)
    }
}

/** True when any connected input device declares stylus support. */
internal fun hasStylusHardware(): Boolean = InputDevice.getDeviceIds().any { id ->
    InputDevice.getDevice(id)?.supportsSource(InputDevice.SOURCE_STYLUS) == true
}
