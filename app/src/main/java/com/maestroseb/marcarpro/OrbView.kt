package com.maestroseb.marcarpro

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.animation.AnticipateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import androidx.core.animation.doOnEnd
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.withRotation
import androidx.core.graphics.withScale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Look of the floating controls (light, "classroom" style). */
internal object OrbStyle {
    const val TEAL = 0xFF3E8784.toInt()
    const val TEAL_DARK = 0xFF2D6E6B.toInt()
    const val INK = 0xFF1F2329.toInt()
    const val LABEL = 0xFF2C3138.toInt()
    const val DANGER = 0xFFC0392B.toInt()
    const val SHADOW = 0x29141E28

    /**
     * Colour has one job on the board: the orb (and its badge) wear the tool's colour, the dots
     * the ink's. Every other floating control is graphite on white, so nothing clashes with
     * whichever tool is in hand.
     */
    const val CHROME = 0xFF2C3138.toInt()
    const val CHROME_HAIRLINE = 0x332C3138

    /** The orb's radius and its ink dot's offset from the orb's centre, on each axis (dp). */
    const val ORB_RADIUS_DP = 34f
    const val INK_DOT_DP = ORB_RADIUS_DP * 0.62f

    /** The quick colours around the orb (degrees, clockwise from three o'clock), on either side. */
    val QUICK_ANGLES_RIGHT = doubleArrayOf(18.0, 54.0, 90.0)
    val QUICK_ANGLES_LEFT = doubleArrayOf(162.0, 126.0, 90.0)
}

/**
 * The one material of the controls that aren't the orb (1.6, "paper and graphite"): white with a
 * fine graphite edge and a soft shadow, the icon in graphite. On dark paper (chalkboard, black) it
 * turns over: graphite with a light icon, so white buttons don't glare on a dark board. [dark] goes
 * from 0 to 1 in a short fade; views read the colours below as they draw.
 */
internal object Chrome {
    var dark = 0f

    private const val SURFACE_DARK = 0xFF2C3138.toInt()
    private const val ICON_DARK = 0xFFF2F2EC.toInt()

    val surface get() = mix(Color.WHITE, SURFACE_DARK)
    val icon get() = mix(OrbStyle.CHROME, ICON_DARK)
    val text get() = mix(OrbStyle.INK, ICON_DARK)
    val hint get() = mix(0xFF6B7280.toInt(), 0xFFAEB4BD.toInt())
    val hairline get() = mix(OrbStyle.CHROME_HAIRLINE, 0x2EFFFFFF)
    val shadow get() = mix(OrbStyle.SHADOW, 0x66000000)
    val pressed get() = ColorUtils.setAlphaComponent(icon, 0x1A)

    /** The same soft shadow on every control. */
    fun shade(paint: Paint, radius: Float, dy: Float) = paint.setShadowLayer(radius, 0f, dy, shadow)

    private fun mix(light: Int, darkColor: Int) = if (dark <= 0f) light else ColorUtils.blendARGB(light, darkColor, dark)
}

/** Ring items that switch something on and off instead of picking a tool. */
internal enum class RingToggle { HIDE, PUPILS, TEXT, LOCK, PROTRACTOR, RULER, COMPASS, NUMBER_LINE }

/** One tool in the ring. */
internal class RingItem(
    val tool: Tool?,
    val icon: Int,
    val label: String,
    val toggle: RingToggle? = null,
    val tint: Int,
    /** A drawer: its tools fan out on a second, wider arc when it is tapped (with a zip on top). */
    val children: List<RingItem> = emptyList(),
    private val drawerKey: String? = null,
) {
    /** Stable name, for remembering the teacher's order. */
    val key: String get() = tool?.name ?: toggle?.name ?: drawerKey!!

    val isDrawer get() = children.isNotEmpty()
}

/**
 * The ring of tools around the main orb. It lives in its own window, under the orb's, and
 * only moves while it is empty: resizing a window that holds the orb made it jump for a frame.
 * The ring fans out towards the middle of the screen when it would not fit near an edge.
 *
 * Holding a tool puts the ring in edit mode, like the icons of a phone: the tools wiggle, a drag
 * puts one somewhere else, "–" takes one out of the ring (it stays there, faded, with a "+" to
 * bring it back) and "Done" (or a tap around) ends it. The pen can't be taken out.
 */
@SuppressLint("ViewConstructor")
internal class OrbitLayout(
    context: Context,
    items: List<RingItem>,
    order: List<String>,
    hidden: Set<String>,
    private val onItem: (RingItem, SatelliteView) -> Unit,
) : FrameLayout(context) {

    private val byKey = items.associate { item ->
        item.key to SatelliteView(context, item).also { s ->
            s.setOnClickListener { if (item.isDrawer) toggleDrawer(s) else { closeDrawer(); onItem(item, s) } }
            s.setOnLongClickListener {
                if (isOpen && !editing) startEditing()
                true
            }
        }
    }

    /** Each drawer's tools, in its order (they are not in the ring's order nor editable). */
    private val kids: Map<SatelliteView, List<SatelliteView>> = byKey.values.filter { it.item.isDrawer }.associateWith { host ->
        host.item.children.map { child ->
            SatelliteView(context, child).also { s ->
                s.setOnClickListener {
                    onItem(child, s)
                    closeDrawer()
                }
            }
        }
    }
    private val satellites = byKey.values.toList() + kids.values.flatten()

    /** The drawer open now, if any, and where its tools sit. */
    private var drawer: SatelliteView? = null
    private var kidSlots = emptyList<PointF>()

    // The teacher's order (tools added by a later version go at the end) and the tools left out.
    private val order = (order.filter { it in byKey } + byKey.keys.filter { it !in order }).toMutableList()
    private val hidden = hidden.filter { it in byKey && it != Tool.PEN.name }.toMutableSet()
    private val satSize = dpi(SatelliteView.SIZE_DP)
    private val orbitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.5f)
        color = 0x733E8784
        pathEffect = DashPathEffect(floatArrayOf(dp(5f), dp(5f)), 0f)
    }
    private var orbitAlpha = 0f
    private var orbitVisible = false

    /** Distance from the orb centre to each satellite centre, at most: fewer tools sit closer ([placeSlots]). */
    private val radius = dp(104f)

    /** The ring's radius as last opened (the dashed orbit follows it). */
    private var ringRadius = radius

    /** Near an edge the tools fan out on a wider arc of this radius instead of a full ring. */
    private val fanRadius = max(radius, (items.size - 1) * satSize * STEP.toFloat() / FAN_SPAN.toFloat())

    /** How much further out than the ring a drawer's tools sit. */
    private val drawerReach = satSize * DRAWER_REACH

    val openSize = (2 * (fanRadius + (if (kids.isEmpty()) 0f else drawerReach) + satSize / 2f + dp(34f))).toInt()

    var isOpen = false
        private set

    /** Called when a tap lands on empty space inside the open ring. */
    var onEmptyTap: (() -> Unit)? = null

    /** Called with the screen position of a touch outside this window while the ring is open. */
    var onOutside: ((x: Float, y: Float) -> Unit)? = null

    /** Called after the teacher changed the order or took a tool out (or put it back). */
    var onOrderChanged: ((order: List<String>, hidden: Set<String>) -> Unit)? = null

    /** Called when edit mode starts or ends. */
    var onEditChanged: ((editing: Boolean) -> Unit)? = null

    var editing = false
        private set

    // Where the ring was last opened, to place the tools again while editing.
    private var openCx = 0
    private var openCy = 0
    private var screenW = 0
    private var screenH = 0
    private var slots = emptyList<PointF>()
    private var doneAngle = PI / 2
    private var doneDistance = DONE_RING_DP
    private val doneRect = RectF()
    private val donePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = OrbStyle.CHROME }
    private val doneText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = context.sp(14f)
        typeface = Fonts.bold(context)
    }
    private val doneLabel = context.getString(R.string.ring_done)
    private var wiggle: android.animation.ValueAnimator? = null
    private val badgeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; setShadowLayer(dp(3f), 0f, dp(1f), OrbStyle.SHADOW) }
    private val badgeMark = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.5f)
        strokeCap = Paint.Cap.ROUND
        color = OrbStyle.LABEL
    }

    // A drag in edit mode.
    private var touching = false
    private var dragged: SatelliteView? = null
    private var pressedBadge: SatelliteView? = null
    private var pressedDone = false
    private var downX = 0f
    private var downY = 0f
    private var grabX = 0f
    private var grabY = 0f
    private var moved = false

    init {
        clipChildren = false
        clipToPadding = false
        setWillNotDraw(false)
        for (s in satellites) {
            s.alpha = 0f
            s.visibility = INVISIBLE
            addView(s, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        }
    }

    fun setActive(tool: Tool, hidden: Boolean, pupils: Boolean, protractor: Boolean = false, ruler: Boolean = false, compass: Boolean = false, numberLine: Boolean = false) {
        for (s in satellites) if (!s.item.isDrawer) s.active = when (s.item.toggle) {
            RingToggle.HIDE -> hidden
            RingToggle.PUPILS -> pupils
            RingToggle.PROTRACTOR -> protractor
            RingToggle.RULER -> ruler
            RingToggle.COMPASS -> compass
            RingToggle.NUMBER_LINE -> numberLine
            RingToggle.TEXT, RingToggle.LOCK -> false // one-off actions, never "on"
            null -> s.item.tool == tool
        }
        // A drawer wears its colour while one of its tools is on (hidden ink, a ruler in hand).
        for ((host, list) in kids) host.active = list.any { it.active }
    }

    // region Drawers

    /** Called when a drawer opens or closes: the ring is in use (it must not close itself for a while). */
    var onDrawer: (() -> Unit)? = null

    private fun toggleDrawer(host: SatelliteView) {
        if (editing) return
        if (drawer === host) closeDrawer() else openDrawer(host)
        onDrawer?.invoke()
    }

    /**
     * Its tools come out of it onto a wider arc, centred on it (turned towards the middle of the
     * screen if they would not fit); the rest of the ring steps back.
     */
    private fun openDrawer(host: SatelliteView) {
        closeDrawer(animate = false)
        val shown = shown()
        val i = shown.indexOf(host)
        if (i < 0 || i >= slots.size) return
        val list = kids[host] ?: return
        drawer = host
        host.zipOpen = true
        val hp = slots[i]
        val a = atan2(hp.y.toDouble(), hp.x.toDouble())
        val r = hypot(hp.x, hp.y) + drawerReach
        // A little more room than in the ring: a drawer's names are long ("Recta numérica").
        val step = satSize * DRAWER_STEP / r
        val n = list.size
        val margin = satSize / 2f + dp(8f)
        val labelRoom = dp(26f)
        // Mirrored on the left half, as the ring is: the same order from top to bottom on both sides.
        val dir = if (cos(a) > 0) -1 else 1
        val at = { base: Double -> (0 until n).map { j -> base + dir * (j - (n - 1) / 2.0) * step } }
        // Each tool and its name inside the screen (a long name sticks out further than its tool).
        val fits = { base: Double ->
            at(base).withIndex().all { (j, ang) ->
                val x = openCx + cos(ang) * r
                val y = openCy + sin(ang) * r
                val half = max(margin, list[j].pillHalf + dp(4f)).toDouble()
                x in half..(screenW - half) && y in margin..(screenH - margin - labelRoom)
            }
        }
        // Turned towards the screen as far as needed (a full drawer near a corner turns a lot).
        val base = FAN_TURNS.map { a + it * DRAWER_TURN }.firstOrNull(fits) ?: a
        kidSlots = at(base).map { ang -> PointF((cos(ang) * r).toFloat(), (sin(ang) * r).toFloat()) }
        spreadLabels(list, kidSlots)
        for (s in shown) if (s !== host) {
            s.animate().alpha(DIM_ALPHA).scaleX(DIM_SCALE).scaleY(DIM_SCALE).setStartDelay(0).setDuration(200)
                .setInterpolator(EASE).withEndAction(null).start()
        }
        list.forEachIndexed { j, s ->
            s.animate().cancel()
            s.visibility = VISIBLE
            s.bringToFront()
            s.translationX = hp.x
            s.translationY = hp.y - s.circleOffset()
            s.scaleX = 0.3f
            s.scaleY = 0.3f
            s.alpha = 0f
            s.animate().translationX(kidSlots[j].x).translationY(kidSlots[j].y - s.circleOffset()).scaleX(1f).scaleY(1f).alpha(1f)
                .setStartDelay(60L + j * 30L).setDuration(340).setInterpolator(OvershootInterpolator(1.2f))
                .withLayer().withEndAction(null).start()
        }
    }

    /** Its tools go back into it and the ring comes forward again. */
    fun closeDrawer(animate: Boolean = true) {
        val host = drawer ?: return
        drawer = null
        host.zipOpen = false
        val shown = shown()
        val i = shown.indexOf(host)
        val hp = slots.getOrNull(i) ?: PointF(0f, 0f)
        for (s in shown) if (s !== host) {
            s.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(0).setDuration(if (animate) 200 else 0)
                .setInterpolator(EASE).withEndAction(null).start()
        }
        for (s in kids[host].orEmpty()) {
            if (!animate) {
                s.animate().cancel()
                s.visibility = INVISIBLE
                s.alpha = 0f
                continue
            }
            s.animate().translationX(hp.x).translationY(hp.y - s.circleOffset()).scaleX(0.3f).scaleY(0.3f).alpha(0f)
                .setStartDelay(0).setDuration(200).setInterpolator(EASE)
                .withLayer().withEndAction { s.visibility = INVISIBLE }.start()
        }
    }

    // endregion

    /** The tools in the ring now: all of them while editing, else the ones not taken out. */
    private fun shown(): List<SatelliteView> = order.filter { editing || (it !in hidden && it !in away) }.map { byKey.getValue(it) }

    /** Tools that are somewhere else just now (on the whiteboard, "Pupils" is the orb's badge). */
    var away: Set<String> = emptySet()

    /**
     * Opens the ring around the orb, whose centre is at ([cx], [cy]) on a [sw]×[sh] screen.
     * The window must already be centred there.
     */
    fun open(cx: Int, cy: Int, sw: Int, sh: Int) {
        isOpen = true
        openCx = cx
        openCy = cy
        screenW = sw
        screenH = sh
        val shown = shown()
        slots = placeSlots(shown.size)
        spreadLabels(shown)
        for (s in satellites) if (s !in shown) {
            s.visibility = INVISIBLE
            s.alpha = 0f
        }
        shown.forEachIndexed { i, s ->
            s.animate().cancel() // a close still going on (its end hides the tool: before VISIBLE)
            s.visibility = VISIBLE
            s.translationX = 0f
            s.translationY = -s.circleOffset()
            s.scaleX = 0.3f
            s.scaleY = 0.3f
            // withLayer: each tool (its shadow and label) is drawn once, then only moved and scaled.
            s.animate().translationX(slots[i].x).translationY(slots[i].y - s.circleOffset()).scaleX(1f).scaleY(1f).alpha(1f)
                .setStartDelay(i * 28L).setDuration(380).setInterpolator(OvershootInterpolator(1.3f))
                .withLayer().withEndAction(null).start()
        }
        animateOrbit(if (orbitVisible) 1f else 0f)
    }

    /**
     * On the tight arc of a fan two neighbours' labels can land on each other: each moves aside by
     * half of what they overlap, or all of it when the other one is against the edge of the screen.
     */
    internal fun spreadLabels(shown: List<SatelliteView>, slots: List<PointF> = this.slots) {
        for (s in shown) s.labelShift = 0f
        val gap = dp(4f)
        val edge = dp(4f)
        for (i in 0 until shown.lastIndex) {
            val leftFirst = slots[i].x <= slots[i + 1].x
            val l = if (leftFirst) i else i + 1
            val r = if (leftFirst) i + 1 else i
            val a = shown[l]
            val b = shown[r]
            if (abs(slots[l].y - slots[r].y) >= a.pillHeight + dp(2f)) continue
            val leftEnd = slots[l].x + a.labelShift + a.pillHalf
            val rightStart = slots[r].x + b.labelShift - b.pillHalf
            val overlap = (leftEnd + gap - rightStart).coerceAtMost(dp(MAX_LABEL_SHIFT_DP))
            if (overlap <= 0f) continue
            val roomRight = screenW - edge - (openCx + slots[r].x + b.labelShift + b.pillHalf)
            val toRight = min(overlap / 2f, max(0f, roomRight))
            b.labelShift += toRight
            a.labelShift -= overlap - toRight
        }
    }

    /** Where each of [n] tools goes (circle centres, from the orb's centre); sets the orbit and "Done". */
    private fun placeSlots(n: Int): List<PointF> {
        val cx = openCx
        val cy = openCy
        val sw = screenW
        val sh = screenH
        val margin = satSize / 2f + dp(8f)
        val labelRoom = dp(26f)
        // As close to the orb as the tools shown leave room for, each a step apart on the arc.
        val nearest = dp(NEAREST_DP)
        val ringR = (n * satSize * STEP / (2 * PI)).toFloat().coerceIn(nearest, radius)
        val fanR = ((n - 1) * satSize * STEP / FAN_SPAN).toFloat().coerceIn(nearest, fanRadius)
        ringRadius = ringR
        val fits = cx - ringR - margin > 0 && cx + ringR + margin < sw &&
            cy - ringR - margin > 0 && cy + ringR + margin + labelRoom < sh
        val angles = DoubleArray(n)
        val r = if (fits) ringR else fanR
        if (fits) {
            for (i in 0 until n) angles[i] = -PI / 2 + i * 2 * PI / n
            doneAngle = PI / 2
            doneDistance = DONE_RING_DP
        } else {
            // Fan out towards the middle of the screen; turn the fan until every tool is on screen.
            val toCentre = atan2((sh / 2f - cy).toDouble(), (sw / 2f - cx).toDouble())
            // Fanning right (the orb on the left) the turn goes the other way: a mirror image, so
            // each tool keeps its height (the first at the bottom) whichever side the orb is on.
            val dir = if (cos(toCentre) > 0) -1 else 1
            val onScreen = { base: Double ->
                (0 until n).all { i ->
                    val a = base + dir * (if (n > 1) (i / (n - 1.0) - 0.5) * FAN_SPAN else 0.0)
                    val x = cx + cos(a) * r
                    val y = cy + sin(a) * r
                    x in margin..(sw - margin) && y in margin..(sh - margin - labelRoom)
                }
            }
            val base = FAN_TURNS.map { toCentre + it }.firstOrNull(onScreen) ?: toCentre
            for (i in 0 until n) angles[i] = base + dir * (if (n > 1) (i / (n - 1.0) - 0.5) * FAN_SPAN else 0.0)
            doneAngle = base
            doneDistance = DONE_FAN_DP
        }
        orbitVisible = fits
        return angles.map { a -> PointF((cos(a) * r).toFloat(), (sin(a) * r).toFloat()) }
    }

    /** Closes the ring; returns how long the tools take to go in (ms, at normal animation speed). */
    fun close(): Long {
        if (!isOpen) return 0
        if (editing) stopEditing()
        isOpen = false
        animateOrbit(0f)
        // The opening played backwards: the last tool out goes in first, each taking a small
        // breath outwards before it shrinks into the orb (the bounce, mirrored). Quicker than the
        // opening.
        val open = drawer?.let { kids[it] }.orEmpty()
        drawer?.zipOpen = false
        drawer = null
        val going = (shown() + open).filter { it.visibility == VISIBLE }
        for (s in satellites) if (s.visibility == VISIBLE && s !in going) s.visibility = INVISIBLE
        going.forEachIndexed { i, s ->
            s.animate().translationX(0f).translationY(-s.circleOffset()).scaleX(0.3f).scaleY(0.3f).alpha(0f)
                .setStartDelay((going.size - 1 - i) * CLOSE_STAGGER_MS).setDuration(CLOSE_MS)
                .setInterpolator(AnticipateInterpolator(1.3f))
                .withLayer().withEndAction { s.visibility = INVISIBLE }.start()
        }
        return if (going.isEmpty()) 0 else (going.size - 1) * CLOSE_STAGGER_MS + CLOSE_MS
    }

    // region Edit mode

    private fun startEditing() {
        closeDrawer(animate = false)
        editing = true
        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        relayout()
        wiggle = android.animation.ValueAnimator.ofFloat(0f, (2 * PI).toFloat()).apply {
            duration = WIGGLE_MS
            repeatCount = android.animation.ValueAnimator.INFINITE
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { a ->
                val v = a.animatedValue as Float
                satellites.forEachIndexed { i, s -> if (s !== dragged) s.rotation = sin(v + i * 1.7f) * WIGGLE_DEGREES }
                invalidate() // the badges follow the tools as they move
            }
            start()
        }
        onEditChanged?.invoke(true)
    }

    /** Ends edit mode (the ring stays open, with the tools left in it). */
    fun stopEditing() {
        if (!editing) return
        editing = false
        wiggle?.cancel()
        wiggle = null
        dragged = null
        for (s in satellites) {
            s.rotation = 0f
            s.badge = SatelliteView.Badge.NONE
        }
        relayout()
        onEditChanged?.invoke(false)
    }

    /** Moves the tools now in the ring to their places (after a change of mode, order or set). */
    private fun relayout() {
        val shown = shown()
        slots = placeSlots(shown.size)
        spreadLabels(shown)
        for (s in satellites) {
            if (s in shown) continue
            s.animate().scaleX(0.3f).scaleY(0.3f).alpha(0f).setStartDelay(0).setDuration(160)
                .withEndAction { s.visibility = INVISIBLE }.start()
        }
        shown.forEachIndexed { i, s ->
            s.visibility = VISIBLE
            s.badge = when {
                !editing -> SatelliteView.Badge.NONE
                s.item.tool == Tool.PEN -> SatelliteView.Badge.NONE
                s.item.key in hidden -> SatelliteView.Badge.PLUS
                else -> SatelliteView.Badge.MINUS
            }
            if (s === dragged) return@forEachIndexed
            val faded = editing && s.item.key in hidden
            s.animate().translationX(slots[i].x).translationY(slots[i].y - s.circleOffset())
                .scaleX(1f).scaleY(1f).alpha(if (faded) HIDDEN_ALPHA else 1f)
                .setStartDelay(0).setDuration(220).setInterpolator(EASE).withEndAction(null).start()
        }
        animateOrbit(if (orbitVisible) 1f else 0f)
        invalidate()
    }

    private fun circleX(s: SatelliteView) = width / 2f + s.translationX
    private fun circleY(s: SatelliteView) = height / 2f + s.translationY + s.circleOffset()

    private fun satelliteAt(x: Float, y: Float): SatelliteView? =
        shown().minByOrNull { hypot(x - circleX(it), y - circleY(it)) }
            ?.takeIf { hypot(x - circleX(it), y - circleY(it)) <= satSize / 2f + dp(6f) }

    private fun badgeAt(x: Float, y: Float): SatelliteView? = shown().firstOrNull { s ->
        s.badge != SatelliteView.Badge.NONE &&
            hypot(x - circleX(s) - s.badgeDx(), y - circleY(s) - s.badgeDy()) <= dp(18f)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean = editing

    private fun editTouch(e: MotionEvent) {
        val ending = e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL
        // The lift of the long press that started editing: nothing to do.
        if (!touching && ending) return
        val slop = 2 * android.view.ViewConfiguration.get(context).scaledTouchSlop
        if (e.actionMasked == MotionEvent.ACTION_DOWN || !touching) {
            // A new press (or the rest of the long press that started editing).
            touching = true
            moved = false
            downX = e.x
            downY = e.y
            pressedDone = doneRect.contains(e.x, e.y)
            pressedBadge = if (pressedDone) null else badgeAt(e.x, e.y)
            dragged = if (pressedDone || pressedBadge != null) null else satelliteAt(e.x, e.y)
            dragged?.let { s ->
                grabX = e.x - circleX(s)
                grabY = e.y - circleY(s)
                s.animate().cancel()
                s.rotation = 0f
                s.animate().scaleX(DRAG_SCALE).scaleY(DRAG_SCALE).setDuration(120).start()
                s.bringToFront()
            }
            return
        }
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val s = dragged ?: return
                if (!moved && hypot(e.x - downX, e.y - downY) <= slop) return
                moved = true
                s.translationX = e.x - grabX - width / 2f
                s.translationY = e.y - grabY - height / 2f - s.circleOffset()
                // Take the place nearest to where the tool is now; the others make room.
                val key = s.item.key
                val shown = shown()
                val from = shown.indexOf(s)
                val to = slots.indices.minByOrNull { hypot(circleX(s) - width / 2f - slots[it].x, circleY(s) - height / 2f - slots[it].y) } ?: from
                if (to != from && to >= 0) {
                    val target = shown[to].item.key
                    order.remove(key)
                    order.add(order.indexOf(target) + if (to > from) 1 else 0, key)
                    relayout()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                touching = false
                val up = e.actionMasked == MotionEvent.ACTION_UP
                val badge = pressedBadge
                val s = dragged
                dragged = null
                when {
                    up && pressedDone && doneRect.contains(e.x, e.y) -> stopEditing()
                    up && badge != null -> {
                        val key = badge.item.key
                        if (!hidden.remove(key)) hidden.add(key)
                        relayout()
                        save()
                    }
                    s != null -> {
                        s.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
                        relayout()
                        if (moved) save()
                    }
                    // A tap around the tools ends editing.
                    up && !moved -> stopEditing()
                }
            }
        }
    }

    private fun save() = onOrderChanged?.invoke(order.toList(), hidden.toSet())

    // endregion

    private fun animateOrbit(target: Float) {
        android.animation.ValueAnimator.ofFloat(orbitAlpha, target).apply {
            duration = 260
            addUpdateListener {
                orbitAlpha = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (orbitAlpha > 0f && orbitVisible) {
            orbitPaint.alpha = (115 * orbitAlpha).toInt()
            canvas.drawCircle(width / 2f, height / 2f, ringRadius * (0.6f + 0.4f * orbitAlpha), orbitPaint)
        }
        if (editing) {
            // "Done", between the orb and the tools.
            val tw = doneText.measureText(doneLabel)
            val x = width / 2f + (cos(doneAngle) * doneDistance * resources.displayMetrics.density).toFloat()
            val y = height / 2f + (sin(doneAngle) * doneDistance * resources.displayMetrics.density).toFloat()
            doneRect.set(x - tw / 2 - dp(14f), y - dp(16f), x + tw / 2 + dp(14f), y + dp(16f))
            canvas.drawRoundRect(doneRect, dp(16f), dp(16f), donePaint)
            canvas.drawText(doneLabel, x - tw / 2, y - (doneText.descent() + doneText.ascent()) / 2, doneText)
        } else {
            doneRect.setEmpty()
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (!editing) return
        // Only tools in the ring carry a badge while editing (no list built per wiggle frame).
        for (s in satellites) {
            if (s.badge == SatelliteView.Badge.NONE || s.visibility != VISIBLE) continue
            val bx = circleX(s) + s.badgeDx() * s.scaleX
            val by = circleY(s) + s.badgeDy() * s.scaleY
            badgeFill.alpha = if (s.alpha < 0.1f) 0 else 255 // "+" stays clear on a faded tool
            badgeMark.alpha = badgeFill.alpha
            canvas.drawCircle(bx, by, dp(11f), badgeFill)
            val a = dp(5f)
            canvas.drawLine(bx - a, by, bx + a, by, badgeMark)
            if (s.badge == SatelliteView.Badge.PLUS) canvas.drawLine(bx, by - a, bx, by + a, badgeMark)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (editing) {
            editTouch(event)
            return true
        }
        // Taps on the transparent area around an open ring close it (an open drawer first).
        if (event.actionMasked == MotionEvent.ACTION_DOWN && isOpen) {
            if (drawer != null) closeDrawer() else onEmptyTap?.invoke()
        }
        return isOpen
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
            if (isOpen) onOutside?.invoke(event.rawX, event.rawY)
            return false
        }
        // Closing (the window still catches touches until the tools are back): nothing to pick.
        if (!isOpen && !editing) return true
        return super.dispatchTouchEvent(event)
    }

    private companion object {
        val EASE = PathInterpolator(0.2f, 0f, 0f, 1f)
        const val CLOSE_MS = 230L
        const val CLOSE_STAGGER_MS = 20L
        const val FAN_SPAN = PI
        const val MAX_LABEL_SHIFT_DP = 60f
        /** Arc between two tools' centres, in tool widths (room for the label pills too). */
        const val STEP = 1.42
        /** A drawer's tools sit this many tool sizes further out than the ring. */
        const val DRAWER_REACH = 1.5f
        const val DRAWER_STEP = 1.7
        const val DRAWER_TURN = 1.3
        const val DIM_ALPHA = 0.3f
        const val DIM_SCALE = 0.85f
        /** The closest a tool sits to the orb's centre (the orb, a gap and the tool). */
        const val NEAREST_DP = 86f
        val FAN_TURNS = listOf(0.0, 0.2, -0.2, 0.4, -0.4, 0.6, -0.6, 0.8, -0.8, 1.0, -1.0)
        const val WIGGLE_MS = 700L
        const val WIGGLE_DEGREES = 2.5f
        const val HIDDEN_ALPHA = 0.45f
        const val DRAG_SCALE = 1.15f

        /** "Done" from the orb's centre (dp), between the orb and the tools: below it on a full ring, towards the fan. */
        const val DONE_RING_DP = 64.0
        const val DONE_FAN_DP = 90.0
    }
}

/**
 * The orb: in the active tool's colour (as in the ring), with the tool's icon, and a dot with the
 * ink colour and thickness. A small
 * cursor badge sits on its rim at two o'clock: tapping it switches between writing and using
 * the screen underneath. In the left half of the screen it all turns into its mirror image
 * ([setMirrored]): the dot and the badge travel round the rim and the tool's icon flips over.
 */
@SuppressLint("ViewConstructor")
internal class OrbButton(context: Context) : View(context) {
    private var spring: PressSpring? = null
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = OrbStyle.TEAL }
    // A white rim and the controls' own shadow (1.6), instead of a coloured halo.
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(2.5f) }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dotRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val badgeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { setShadowLayer(dp(5f), 0f, dp(2f), OrbStyle.SHADOW) }
    private val badgeRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(2f) }
    private val badgeHalo = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cursor = ContextCompat.getDrawable(context, R.drawable.ic_cursor)!!.mutate()
    private val pupilsIcon = ContextCompat.getDrawable(context, R.drawable.ic_pupils)!!.mutate()
    private var icon: Drawable? = null
    private var iconRes = 0
    var inkColor = Color.BLACK
        set(value) { if (field != value) { field = value; invalidate() } }

    /** The active tool's colour (its ring item's tint): the disc moves to it in a short blend. */
    var tint = OrbStyle.TEAL
        set(value) {
            if (field == value) return
            val from = fill.color
            field = value
            tintAnim?.cancel()
            if (!isAttachedToWindow) {
                fill.color = value
                invalidate()
                return
            }
            tintAnim = ValueAnimator.ofObject(ArgbEvaluator(), from, value).apply {
                duration = TINT_MS
                interpolator = EASE
                addUpdateListener {
                    fill.color = it.animatedValue as Int
                    invalidate()
                }
                start()
            }
        }
    private var tintAnim: ValueAnimator? = null

    // The icon that is leaving and how far the swap has gone (1 = done): the old one turns
    // away and fades while the new one turns in.
    private var oldIcon: Drawable? = null
    private var swap = 1f
    private var swapAnim: ValueAnimator? = null

    // The ripple from the ink dot when a colour lands in it (0..1, 1 = gone).
    private var ripple = 1f
    private var rippleAnim: ValueAnimator? = null
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    var sizeLevel = 1
        set(value) { if (field != value) { field = value; invalidate() } }

    /** Using the screen underneath: the orb fades and the cursor badge lights up. */
    var using = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    /**
     * On the whiteboard the badge is "Pupils" (the screen button already goes back to the
     * screen): violet while several can write with their fingers.
     */
    var pupilsBadge = false
        set(value) { if (field != value) { field = value; invalidate() } }
    var pupilsOn = false
        set(value) { if (field != value) { field = value; invalidate() } }

    /** Whether the press now going on started on the cursor badge. */
    var downOnBadge = false
        private set

    /** Whether the press now going on started on the ink colour dot. */
    var downOnDot = false
        private set

    init {
        isClickable = true
        isFocusable = true
        spring = PressSpring(this)
    }

    fun setIcon(res: Int, description: String) {
        contentDescription = description
        if (res == iconRes) return
        iconRes = res
        val old = icon
        icon = ContextCompat.getDrawable(context, res)?.mutate()?.apply { setTint(Color.WHITE) }
        swapAnim?.cancel()
        if (old == null || !isAttachedToWindow) {
            oldIcon = null
            swap = 1f
            invalidate()
            return
        }
        oldIcon = old
        swapAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = SWAP_MS
            interpolator = EASE
            addUpdateListener {
                swap = it.animatedValue as Float
                invalidate()
            }
            doOnEnd { oldIcon = null }
            start()
        }
    }

    // 0 is the look of the right half of the screen, 1 its mirror image (the left half).
    private var side = 0f
    private var sideAnim: ValueAnimator? = null

    /** Turns to the mirror image of the orb or back, at once or moving. */
    fun setMirrored(mirrored: Boolean, animate: Boolean) {
        val to = if (mirrored) 1f else 0f
        sideAnim?.cancel()
        if (!animate || !isAttachedToWindow) {
            side = to
            invalidate()
            return
        }
        sideAnim = ValueAnimator.ofFloat(side, to).apply {
            duration = SIDE_MS
            interpolator = EASE
            addUpdateListener {
                side = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    // The quick colours while the orb is dragged. Drawn here, close to the rim so they fit in this
    // window: three more windows following the finger would be three more calls per move.
    private var ghosts = IntArray(0)
    private var ghostActive = -1
    private var ghostGrow = 1f
    private var ghostAnim: ValueAnimator? = null
    private val ghostFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ghostRim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(1.5f); color = Color.WHITE }
    private val ghostEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(1f); color = 0x33000000 }

    /** Shows [colors] on the rim ([active] is the one in use), or nothing if null. */
    fun setGhosts(colors: IntArray?, active: Int) {
        val coming = ghosts.isEmpty() && colors != null
        ghosts = colors ?: IntArray(0)
        ghostActive = active
        if (colors == null) ghostAnim?.cancel()
        invalidate()
        if (!coming || !isAttachedToWindow) return
        ghostGrow = 0f
        ghostAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = GHOST_MS
            interpolator = EASE
            addUpdateListener {
                ghostGrow = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun drawGhosts(canvas: Canvas, cx: Float, cy: Float) {
        val left = OrbStyle.QUICK_ANGLES_LEFT
        val right = OrbStyle.QUICK_ANGLES_RIGHT
        for (i in ghosts.indices) {
            val a = Math.toRadians(left[i] + (right[i] - left[i]) * side)
            val x = cx + dp(GHOST_DISTANCE_DP) * cos(a).toFloat()
            val y = cy + dp(GHOST_DISTANCE_DP) * sin(a).toFloat()
            val r = dp(if (i == ghostActive) GHOST_ACTIVE_DP else GHOST_IDLE_DP) * ghostGrow
            ghostFill.color = ghosts[i]
            canvas.drawCircle(x, y, r, ghostFill)
            if (i == ghostActive) canvas.drawCircle(x, y, r - dp(0.75f), ghostRim)
            canvas.drawCircle(x, y, r, ghostEdge)
        }
    }

    // While a picked colour flies to the dot, the dot keeps the colour it had.
    private var heldInk: Int? = null

    /** Keeps the dot's colour until [pulse]: a colour is on its way to it. */
    fun holdInk() {
        if (heldInk == null) heldInk = inkColor
    }

    /** A ring spreads from the ink dot: the colour just landed there. */
    fun pulse() {
        heldInk = null
        rippleAnim?.cancel()
        invalidate()
        if (!isAttachedToWindow) return
        rippleAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = RIPPLE_MS
            interpolator = EASE
            addUpdateListener {
                ripple = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    // How much bigger the ink dot is drawn: it swells as the ripple leaves it, then settles.
    private fun dotSwell() = if (ripple >= 1f) 1f else 1f + 0.35f * sin(PI * min(1f, ripple * 2.2f)).toFloat()

    // The badge goes round over the orb, from two to ten o'clock; the dot under it, from half
    // past four to half past seven.
    private fun badgeAngle() = Math.toRadians(-30.0 - 120.0 * side)
    private fun badgeX() = width / 2f + dp(BADGE_DISTANCE) * cos(badgeAngle()).toFloat()
    private fun badgeY() = height / 2f + dp(BADGE_DISTANCE) * sin(badgeAngle()).toFloat()
    private fun dotAngle() = Math.toRadians(45.0 + 90.0 * side)
    private fun dotX() = width / 2f + dp(OrbStyle.INK_DOT_DP) * SQRT2 * cos(dotAngle()).toFloat()
    private fun dotY() = height / 2f + dp(OrbStyle.INK_DOT_DP) * SQRT2 * sin(dotAngle()).toFloat()

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            downOnBadge = kotlin.math.hypot(event.x - badgeX(), event.y - badgeY()) <= dp(21f)
            downOnDot = !downOnBadge && kotlin.math.hypot(event.x - dotX(), event.y - dotY()) <= dp(17f)
        }
        return super.dispatchTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = dp(OrbStyle.ORB_RADIUS_DP)
        // Fingers on the screen (cursor) or pupils writing with them: the pen steps back.
        val faded = using || (pupilsBadge && pupilsOn)
        val layer = if (faded) canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), (255 * USING_ALPHA).toInt()) else -1
        Chrome.shade(fill, dp(10f), dp(4f))
        canvas.drawCircle(cx, cy, r, fill)
        rim.color = ColorUtils.blendARGB(Color.WHITE, 0xD9FFFFFF.toInt(), Chrome.dark)
        canvas.drawCircle(cx, cy, r - rim.strokeWidth / 2, rim)
        // The tool's icon flips over like a coin, on its upright axis.
        val flip = 1f - 2f * side
        val iconSize = dp(ORB_ICON_DP)
        val drawIcon = { d: Drawable, turn: Float, alpha: Float ->
            val h = iconSize / 2
            d.setBounds((cx - h).toInt(), (cy - h).toInt(), (cx + h).toInt(), (cy + h).toInt())
            d.alpha = (255 * alpha).toInt()
            canvas.withScale(flip, 1f, cx, cy) { withRotation(turn, cx, cy) { d.draw(this) } }
        }
        oldIcon?.let { drawIcon(it, SWAP_DEGREES * swap, 1f - min(1f, swap * 2f)) }
        icon?.let { drawIcon(it, -SWAP_DEGREES * (1f - swap), swap) }
        val dr = dp(DOT_RADII[sizeLevel.coerceIn(0, DOT_RADII.lastIndex)]) * dotSwell()
        val dx = dotX()
        val dy = dotY()
        canvas.drawCircle(dx, dy, dr + dp(2f), dotRing)
        dot.color = heldInk ?: inkColor
        canvas.drawCircle(dx, dy, dr, dot)
        if (ripple < 1f) {
            ripplePaint.color = inkColor
            ripplePaint.alpha = (200 * (1f - ripple)).toInt()
            ripplePaint.strokeWidth = dp(3f) * (1f - ripple) + dp(0.5f)
            canvas.drawCircle(dx, dy, dr + dp(RIPPLE_REACH_DP) * ripple, ripplePaint)
        }
        if (layer >= 0) canvas.restoreToCount(layer)
        drawGhosts(canvas, cx, cy)

        val bx = badgeX()
        val by = badgeY()
        val br = dp(15f)
        // The badge belongs to the orb: it takes the orb's own colour (the tool's), never a
        // colour of its own that would clash with some tools. White with the icon in that colour;
        // lit, filled with it and a white rim that parts it from the orb.
        val lit = if (pupilsBadge) pupilsOn else using
        // The colour the disc shows now (it may be blending into the next tool's).
        val hue = fill.color
        val deep = ColorUtils.blendARGB(hue, Color.BLACK, 0.18f)
        // Lit, like a chosen tool in the ring: full colour, white rim and a halo, so "on" reads
        // at a glance even over the orb's own colour.
        if (lit) {
            badgeHalo.color = ColorUtils.setAlphaComponent(hue, 0x66)
            canvas.drawCircle(bx, by, br + dp(5f), badgeHalo)
        }
        // At rest it is made of the controls' material (graphite on a dark board), the icon in the tool's colour.
        badgeFill.color = if (lit) deep else Chrome.surface
        Chrome.shade(badgeFill, dp(5f), dp(2f))
        canvas.drawCircle(bx, by, br, badgeFill)
        badgeRing.strokeWidth = dp(if (lit) 2.5f else 1f)
        badgeRing.color = if (lit) Color.WHITE else ColorUtils.blendARGB(ColorUtils.setAlphaComponent(deep, 0x59), Chrome.hairline, Chrome.dark)
        canvas.drawCircle(bx, by, br - badgeRing.strokeWidth / 2, badgeRing)
        val mark = if (pupilsBadge) pupilsIcon else cursor
        mark.setTint(if (lit) Color.WHITE else ColorUtils.blendARGB(deep, ColorUtils.blendARGB(hue, Color.WHITE, 0.45f), Chrome.dark))
        val s = dp(if (pupilsBadge) 19f else 17f)
        mark.setBounds((bx - s / 2).toInt(), (by - s / 2).toInt(), (bx + s / 2).toInt(), (by + s / 2).toInt())
        // The badge moves, but its drawing keeps its orientation on both sides.
        mark.draw(canvas)
    }

    override fun setPressed(pressed: Boolean) {
        if (pressed != isPressed) spring?.press(pressed)
        super.setPressed(pressed)
    }

    override fun performClick(): Boolean = super.performClick()

    companion object {
        /** How strong the orb is drawn while the screen is in use or pupils write. */
        const val USING_ALPHA = 0.55f

        const val SQRT2 = 1.41421356f

        /** Badge centre from the orb centre, in dp: it overlaps the orb's rim. */
        const val BADGE_DISTANCE = 37f

        /** Colour dot radius (dp) for each ink thickness. */
        val DOT_RADII = floatArrayOf(4.5f, 6f, 7.5f)

        /** The tool's icon on the 68 dp disc: large enough to read from the back of the class. */
        const val ORB_ICON_DP = 38f

        val EASE = PathInterpolator(0.2f, 0f, 0f, 1f)
        const val TINT_MS = 220L
        const val SWAP_MS = 220L
        const val SWAP_DEGREES = 40f
        const val RIPPLE_MS = 460L
        const val RIPPLE_REACH_DP = 16f
        const val SIDE_MS = 280L
        const val GHOST_MS = 160L

        /** The quick colours while dragging: they must fit in the orb's 55 dp half-window. */
        const val GHOST_DISTANCE_DP = 44f
        const val GHOST_ACTIVE_DP = 8.5f
        const val GHOST_IDLE_DP = 6.5f
    }
}

/**
 * A tool button: a disc of the controls' material ([Chrome]) with a graphite icon, its name in a
 * pill underneath. The chosen one turns to the tool's full colour with a white icon, a white rim
 * and a pill of its colour: colour on the ring means "in hand".
 */
@SuppressLint("ViewConstructor")
internal class SatelliteView(context: Context, val item: RingItem) : View(context) {
    private val size = dp(SIZE_DP)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = context.sp(12f)
        typeface = Fonts.bold(context)
    }
    private val labelWidth = labelPaint.measureText(item.label)
    private val pillH = dp(20f)

    val pillHeight get() = pillH
    val pillHalf get() = labelWidth / 2f + dp(8f)

    /** The label moved sideways, off a neighbour's ([OrbitLayout.spreadLabels]). */
    var labelShift = 0f
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
            invalidate()
        }
    private val disc = Paint(Paint.ANTI_ALIAS_FLAG)

    // At rest the controls' material (1.6: white, a hairline, a graphite icon); chosen, the tool's
    // full colour with a white rim, as the orb then wears it.
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(1f) }
    private val chosenRim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(3f); color = Color.WHITE }
    private val pill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val icon = ContextCompat.getDrawable(context, item.icon)!!.mutate()
    private val pillRect = RectF()
    private var spring: PressSpring? = null

    var active = false
        set(value) {
            if (field == value) return
            field = value
            isSelected = value
            invalidate()
        }

    // region Zip (drawers only): along the top of the disc, its pull runs across as the drawer opens.

    private val teeth = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.6f)
        pathEffect = DashPathEffect(floatArrayOf(dp(1.5f), dp(1.3f)), 0f)
    }
    private val rail = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.2f)
        pathEffect = DashPathEffect(floatArrayOf(dp(1.5f), dp(1.3f)), 0f)
    }
    private val pullFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pullEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(1.3f) }
    private val arcBox = RectF()

    /** 0 = zipped (pull on the left), 1 = open (pull on the right). */
    private var zip = 0f
    private var zipAnim: android.animation.ValueAnimator? = null

    var zipOpen = false
        set(value) {
            if (field == value || !item.isDrawer) return
            field = value
            zipAnim?.cancel()
            zipAnim = android.animation.ValueAnimator.ofFloat(zip, if (value) 1f else 0f).apply {
                duration = if (value) 420 else 300
                interpolator = if (value) OvershootInterpolator(1.4f) else android.view.animation.DecelerateInterpolator()
                addUpdateListener { zip = it.animatedValue as Float; invalidate() }
                start()
            }
        }

    private fun drawZip(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        val ink = if (active) Color.WHITE else item.tint
        val from = ZIP_FROM
        val sweep = ZIP_TO - ZIP_FROM
        val at = from + sweep * zip.coerceIn(-0.05f, 1.05f)
        val mid = r - dp(4f)
        // Still zipped: the teeth from the pull to the end.
        teeth.color = ink
        arcBox.set(cx - mid, cy - mid, cx + mid, cy + mid)
        if (at < ZIP_TO) canvas.drawArc(arcBox, at, ZIP_TO - at, false, teeth)
        // Opened: two rails behind the pull.
        if (at > from) {
            rail.color = ink
            val inner = mid - dp(1.8f)
            val outer = mid + dp(1.8f)
            arcBox.set(cx - inner, cy - inner, cx + inner, cy + inner)
            canvas.drawArc(arcBox, from, at - from, false, rail)
            arcBox.set(cx - outer, cy - outer, cx + outer, cy + outer)
            canvas.drawArc(arcBox, from, at - from, false, rail)
        }
        // The pull: a little tab across the rim, pointing out.
        canvas.save()
        canvas.rotate(at + 90f, cx, cy)
        val w = dp(4.6f)
        arcBox.set(cx - w / 2, cy - r - dp(4f), cx + w / 2, cy - mid + dp(2.5f))
        pullFill.color = if (active) item.tint else Chrome.surface
        canvas.drawRoundRect(arcBox, w / 2, w / 2, pullFill)
        pullEdge.color = ink
        canvas.drawRoundRect(arcBox, w / 2, w / 2, pullEdge)
        pullFill.color = ink
        canvas.drawCircle(cx, cy - r - dp(1.2f), dp(1f), pullFill)
        canvas.restore()
    }

    // endregion

    /** In edit mode: "–" takes the tool out of the ring, "+" puts it back. */
    enum class Badge { NONE, MINUS, PLUS }

    /** Drawn by the ring, above every tool (a neighbour's label would cover it). */
    var badge = Badge.NONE

    /** The badge's centre from the circle's centre. */
    fun badgeDx() = size * 0.36f
    fun badgeDy() = -size * 0.36f

    init {
        contentDescription = item.label
        isClickable = true
        isFocusable = true
        spring = PressSpring(this)
    }

    /** Offset from the view's centre to the circle's centre (the label hangs below the circle). */
    fun circleOffset(): Float = -(measuredOrEstimatedHeight() - size - dp(8f)) / 2f

    private fun measuredOrEstimatedHeight() = size + dp(4f) + pillH + dp(8f)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = max(size + dp(16f), labelWidth + dp(22f) + 2 * abs(labelShift))
        setMeasuredDimension(w.toInt(), measuredOrEstimatedHeight().toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = size / 2f + dp(4f)
        val r = size / 2f
        disc.color = if (active) item.tint else Chrome.surface
        Chrome.shade(disc, dp(8f), dp(3f))
        canvas.drawCircle(cx, cy, r, disc)
        if (active) {
            canvas.drawCircle(cx, cy, r - dp(1.5f), chosenRim)
        } else {
            edge.color = Chrome.hairline
            canvas.drawCircle(cx, cy, r - dp(0.5f), edge)
        }
        icon.setTint(if (active) Color.WHITE else Chrome.icon)
        val s = dp(ICON_DP)
        icon.setBounds((cx - s / 2).toInt(), (cy - s / 2).toInt(), (cx + s / 2).toInt(), (cy + s / 2).toInt())
        icon.draw(canvas)
        if (item.isDrawer) drawZip(canvas, cx, cy, r)
        val top = cy + r - dp(4f)
        val labelX = cx + labelShift
        pillRect.set(labelX - pillHalf, top, labelX + pillHalf, top + pillH)
        pill.color = if (active) ColorUtils.blendARGB(item.tint, Color.BLACK, 0.12f) else OrbStyle.LABEL
        canvas.drawRoundRect(pillRect, dp(6f), dp(6f), pill)
        val baseline = top + pillH / 2f - (labelPaint.descent() + labelPaint.ascent()) / 2f
        canvas.drawText(item.label, labelX - labelWidth / 2f, baseline, labelPaint)
    }

    /**
     * Only its circle and its name take a touch: the view is a wider box (the name is long), and a
     * corner of it must not steal a tap meant for the neighbour's circle underneath.
     */
    @SuppressLint("ClickableViewAccessibility")
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN && !hits(e.x, e.y)) return false
        return super.dispatchTouchEvent(e)
    }

    private fun hits(x: Float, y: Float): Boolean {
        val cx = width / 2f
        val cy = size / 2f + dp(4f)
        if (hypot(x - cx, y - cy) <= size / 2f + dp(HIT_SLACK_DP)) return true
        val top = cy + size / 2f - dp(4f)
        val labelX = cx + labelShift
        return x in (labelX - pillHalf)..(labelX + pillHalf) && y in top..(top + pillH)
    }

    override fun setPressed(pressed: Boolean) {
        if (pressed != isPressed) spring?.press(pressed)
        super.setPressed(pressed)
    }

    override fun performClick(): Boolean = super.performClick()

    companion object {
        /** The disc, smaller than the orb's 68 dp so the ring sits close around it (1.6). */
        const val SIZE_DP = 46f
        /** The icon on that disc. */
        const val ICON_DP = 26f
        /** A touch this far outside the disc still counts as on it (a finger is broad). */
        const val HIT_SLACK_DP = 8f
        /** The zip runs over the top of a drawer's disc, between these angles (degrees, 0 = right). */
        private const val ZIP_FROM = 215f
        private const val ZIP_TO = 325f
    }
}
