package com.maestroseb.marcarpro

import android.animation.ValueAnimator
import android.os.Build
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator

/**
 * The floating controls step back while the screen is being used and not written on: they go faint,
 * and the pen or a touch on them brings them back at once (the same as the Windows app's quiet.rs).
 * Nothing of theirs is redrawn, only blended, and once faint nothing runs.
 */
internal class QuietControls(
    private val handler: Handler,
    /** The controls on screen, with how faint each one goes. */
    private val views: () -> List<Pair<View, Float>>,
    /** They must stay: the whiteboard, a menu open, something selected... */
    private val held: () -> Boolean,
) {
    var faint = false
        private set
    private var own = SystemClock.uptimeMillis()
    private var used = 0L
    private var wasHeld = false

    /** How far they are gone: 0 in full, 1 faint. */
    private var gone = 0f
    private var anim: ValueAnimator? = null
    private val check = Runnable { look() }

    /** The teacher writes or uses the controls. */
    fun wake() {
        own = SystemClock.uptimeMillis()
        if (faint) {
            faint = false
            fade(0f, IN_MS)
        }
        lookIn(STAY_MS)
    }

    /** What is under the ink is being used: a finger's tap or scroll, another app. */
    fun screenUsed() {
        used = SystemClock.uptimeMillis()
        if (!faint) lookIn((own + STAY_MS - used).coerceAtLeast(0))
    }

    /** Something changed by itself: if they must stay now, they show. */
    fun sync() {
        if (!faint) return
        // (Else as faint as they go now: the orb is drawn paler in use of the screen.)
        if (held()) wake() else if (anim?.isRunning != true) show()
    }

    /** [listener] on a control, which a touch also wakes. */
    fun waking(listener: View.OnTouchListener? = null) = View.OnTouchListener { v, e ->
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> wake()
        }
        listener?.onTouch(v, e) ?: false
    }

    fun stop() {
        handler.removeCallbacks(check)
        anim?.cancel()
    }

    private fun lookIn(ms: Long) {
        handler.removeCallbacks(check)
        handler.postDelayed(check, ms)
    }

    private fun look() {
        if (faint) return
        val stay = held()
        // (Once more after what held them ends: they stay a while from then.)
        if (stay || wasHeld) {
            wasHeld = stay
            own = SystemClock.uptimeMillis()
            lookIn(STAY_MS)
            return
        }
        val still = SystemClock.uptimeMillis() - own
        val since = if (used >= own) STAY_MS else IDLE_MS
        if (still < since) {
            lookIn(since - still)
            return
        }
        faint = true
        fade(1f, OUT_MS)
        Log.i(TAG, "faint after $still ms (${if (used >= own) "screen used" else "idle"})")
    }

    private fun fade(to: Float, ms: Long) {
        anim?.cancel()
        anim = ValueAnimator.ofFloat(gone, to).apply {
            duration = ms
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener {
                gone = it.animatedValue as Float
                show()
            }
            start()
        }
    }

    private fun show() {
        for ((v, least) in views()) blend(v, 1f + (least - 1f) * gone)
    }

    // Apart from the view's own alpha, which its animations use (a quick colour popping out).
    private fun blend(v: View, a: Float) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) v.transitionAlpha = a else v.alpha = a
    }

    companion object {
        private const val TAG = "MarcarQuiet"
        const val FAINT = 0.25f

        /** They stay this long after the last stroke or touch, then go if the screen is in use... */
        private const val STAY_MS = 2000L

        /** ... and after this long whatever happens. */
        private const val IDLE_MS = 4000L
        private const val OUT_MS = 500L
        private const val IN_MS = 120L
    }
}
