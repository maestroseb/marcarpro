package com.maestroseb.marcarpro

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Build
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Hands finger touches that land on empty space to the app underneath the ink layer.
 *
 * An app's overlay window either receives every touch or none, so the layer catches them all
 * and replays the ones meant for the app below as accessibility gestures. This is what lets the
 * pen keep writing while a finger opens the browser, folders or menus. (Routing touches live,
 * through touch exploration, was tried and left the ViewBoard almost without touch: CLAUDE.md.)
 *
 * It takes the screenshot for "cut out to the whiteboard" ([screenshot]), only when asked.
 *
 * It also tells the layer which page is on screen: in a browser, the address in its address
 * bar (so each tab keeps its own ink); in any other app, that app's board; on the home screen,
 * the general board. Only that one field
 * is read, a moment after the screen changes, and the address never leaves the device.
 */
class TouchRelayService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private val check = Runnable {
        checkAt = 0L
        checkPage()
    }
    private var checkAt = 0L

    /** The page currently on screen (see [PageKeys]). */
    var page = PageKeys.GENERAL
        private set

    override fun onServiceConnected() {
        instance = this
        eventsAtOnce(frontApp() in PageKeys.BROWSERS)
        checkPage()
        onConnected?.invoke()
    }

    override fun onDestroy() {
        handler.removeCallbacks(check)
        handler.removeCallbacks(lookAtFront)
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        if (pkg == packageName) return
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
            if (pkg in PageKeys.BROWSERS) scrolled(event)
            return
        }
        val switched = event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        if (switched) {
            // On at once for a browser; off only once the app really in front isn't one (other
            // apps' windows, like SMART's annotation, come up over the browser).
            if (pkg in PageKeys.BROWSERS) eventsAtOnce(true)
            onAppShown?.invoke(pkg)
            // Bars and overlays may settle on top a moment later: the app in front is looked at again.
            handler.removeCallbacks(lookAtFront)
            handler.postDelayed(lookAtFront, FRONT_SETTLE_MS)
        }
        if (!switched) {
            // In a browser a new address or tab shows up as changed text; videos and animations
            // change other things all the time and are ignored.
            if (pkg !in PageKeys.BROWSERS) return
            if (event.contentChangeTypes and AccessibilityEvent.CONTENT_CHANGE_TYPE_TEXT == 0) return
        }
        // Throttle, don't debounce: a page that never stops changing must still be looked at.
        val at = SystemClock.uptimeMillis() + if (switched) SWITCH_SETTLE_MS else LOAD_SETTLE_MS
        if (checkAt != 0L && checkAt <= at) return
        handler.removeCallbacks(check)
        checkAt = at
        handler.postAtTime(check, at)
    }

    /**
     * The app really in front: the top application window, whatever bars, overlays or keyboards
     * lie over it (ours included). Null if it can't be told.
     */
    private val scroller = Rect()

    /**
     * A browser page scrolled. Chromium reports the page's own scroll position (screen pixels), a
     * few times a second while it moves (see [eventsAtOnce]); no deltas. Lists, menus and
     * boxes scrolling inside the page are smaller than half the screen and ignored.
     */
    private fun scrolled(event: AccessibilityEvent) {
        if (event.maxScrollY <= 0 || event.scrollY < 0) return
        val node = event.source ?: return
        node.getBoundsInScreen(scroller)
        val screen = resources.displayMetrics
        if (scroller.width().toLong() * scroller.height() * 2 < screen.widthPixels.toLong() * screen.heightPixels) return
        val x = if (event.maxScrollX > 0 && event.scrollX > 0) event.scrollX else 0
        // The page area itself is left out: it bounces while the page overscrolls, and on large
        // screens the browser's toolbar never hides.
        onScrolled?.invoke(page, -x, -event.scrollY)
    }

    private var atOnce = false

    /**
     * Events normally come at most every 150 ms per kind, the last one standing for the rest. In a
     * browser that would lose page scrolls (its toolbar's scroll comes right after the page's), so
     * while one is in front they come as they happen: only while the page moves, a few a second.
     */
    private fun eventsAtOnce(on: Boolean) {
        if (on == atOnce) return
        atOnce = on
        val info = serviceInfo ?: return
        info.notificationTimeout = if (on) 0 else EVENT_TIMEOUT_MS
        serviceInfo = info
    }

    /** Home screens (a panel may have several): they show the general board. */
    private val homes: Set<String> by lazy {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        runCatching { packageManager.queryIntentActivities(home, 0).map { it.activityInfo.packageName }.toSet() }
            .getOrDefault(emptySet())
    }

    fun frontApp(): String? = runCatching {
        // Each window's root asked for once (a call to the other app each time), and given back.
        for (w in windows) {
            if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
            val root = w.root ?: continue
            val pkg = root.packageName?.toString()
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) root.recycle()
            if (pkg != null && pkg != packageName) return@runCatching pkg
        }
        null
    }.getOrNull()

    private val lookAtFront = Runnable {
        val front = frontApp()
        eventsAtOnce(front in PageKeys.BROWSERS)
        front?.let { onFrontApp?.invoke(it) }
    }

    private fun checkPage() {
        val root = rootInActiveWindow ?: return
        val pkg = root.packageName?.toString() ?: return
        // Our own windows, the keyboard and the system shade don't change the page.
        if (pkg == packageName || pkg in TRANSIENT) return
        val next = if (pkg in PageKeys.BROWSERS) {
            val bar = root.findAccessibilityNodeInfosByViewId("$pkg:id/url_bar").firstOrNull() ?: return
            // While the teacher types in the bar, the page hasn't changed yet.
            if (bar.isFocused) return
            // A new tab shows the bar's hint ("Search or type URL"): a blank page, the general board.
            if (bar.isShowingHintText) PageKeys.GENERAL else PageKeys.fromAddressBar(bar.text) ?: return
        } else if (pkg in PASSING) {
            // Dialogs and pickers over an app: still that app's page.
            return
        } else if (pkg in homes) {
            PageKeys.GENERAL
        } else {
            PageKeys.forApp(pkg)
        }
        if (next != page) {
            page = next
            onPageChanged?.invoke(next)
        }
    }

    override fun onInterrupt() = Unit

    /**
     * Where the on-screen keyboard is, or an empty rect with none. A floating keyboard (the
     * ViewBoard's) doesn't tell apps what it covers: only this list of windows knows.
     */
    fun keyboardBounds(): Rect {
        val bounds = Rect()
        runCatching { windows }.getOrNull().orEmpty()
            .firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }?.getBoundsInScreen(bounds)
        return bounds
    }

    /** The on-screen windows of [pkg], top first. */
    private fun rootsOf(pkg: String): List<AccessibilityNodeInfo> =
        (runCatching { windows }.getOrNull().orEmpty().mapNotNull { it.root } + listOfNotNull(rootInActiveWindow))
            .filter { it.packageName?.toString() == pkg }

    /** The visible nodes of [pkg]'s windows whose text is exactly [text]. */
    fun exact(pkg: String, text: String): List<AccessibilityNodeInfo> =
        rootsOf(pkg).flatMap { root -> root.findAccessibilityNodeInfosByText(text) }
            .filter { it.isVisibleToUser && it.text?.toString()?.trim() == text }

    /** Whether a window titled one of [titles] is on screen (even one whose views can't be read). */
    fun showsWindow(titles: Collection<String>): Boolean = runCatching {
        windows.any { w -> w.title?.toString() in titles }
    }.getOrDefault(false)

    /** Whether [pkg] shows [text] anywhere on screen (a dialog's title, say). */
    fun shows(pkg: String, text: String): Boolean =
        rootsOf(pkg).any { root -> root.findAccessibilityNodeInfosByText(text).any { it.isVisibleToUser } }

    /**
     * Presses a button of [pkg]'s window as a finger would: found by its view id, or by its
     * [label]. Returns false if it isn't on screen.
     */
    fun press(pkg: String, viewId: String?, label: String?): Boolean {
        for (root in rootsOf(pkg)) {
            val node = viewId?.let { id -> root.findAccessibilityNodeInfosByViewId("$pkg:id/$id").firstOrNull { it.isVisibleToUser } }
                ?: label?.let { l -> root.findAccessibilityNodeInfosByText(l).firstOrNull { it.isVisibleToUser && it.text?.toString() == l } }
                ?: continue
            // The label may sit inside the clickable part.
            var target: AccessibilityNodeInfo? = node
            while (target != null && !target.isClickable) target = target.parent
            if (target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return true
        }
        return false
    }

    /**
     * What is on screen now, as a plain bitmap, or null (Android 10 and older, or refused).
     * Called back on the main thread.
     */
    fun screenshot(done: (Bitmap?) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            done(null)
            return
        }
        takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
            override fun onSuccess(result: ScreenshotResult) {
                val buffer = result.hardwareBuffer
                // A hardware bitmap can't be cut or saved: copy it to a normal one.
                val shot = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false)
                buffer.close()
                done(shot)
            }

            override fun onFailure(errorCode: Int) = done(null)
        })
    }

    /** Replays a tap (or a long press, when [durationMs] is long) at screen coordinates. */
    fun tap(x: Float, y: Float, durationMs: Long = TAP_MS, done: () -> Unit) {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        val sent = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) = done()
            override fun onCancelled(gestureDescription: GestureDescription?) = done()
        }, null)
        if (!sent) done()
    }

    /**
     * Replays a finger drag (a scroll, a swipe) along the given screen points, taking about as
     * long as the original so lists scroll the same distance, or fling when it was quick.
     */
    fun drag(xs: FloatArray, ys: FloatArray, durationMs: Long, done: () -> Unit) {
        if (xs.size < 2) {
            done()
            return
        }
        val path = Path().apply {
            moveTo(xs[0], ys[0])
            for (k in 1 until xs.size) lineTo(xs[k], ys[k])
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs.coerceIn(MIN_DRAG_MS, MAX_DRAG_MS)))
            .build()
        val sent = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) = done()
            override fun onCancelled(gestureDescription: GestureDescription?) = done()
        }, null)
        if (!sent) done()
    }

    companion object {
        private const val TAP_MS = 40L
        private const val MIN_DRAG_MS = 60L
        private const val MAX_DRAG_MS = 2000L
        private const val SWITCH_SETTLE_MS = 150L
        private const val LOAD_SETTLE_MS = 400L
        /** Windows that open over any app (permissions, share and file pickers): they keep its page. */
        private val PASSING = setOf(
            "android",
            "com.android.intentresolver",
            "com.android.documentsui",
            "com.google.android.documentsui",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.smart.inputmethod.latin",
        )
        private val TRANSIENT = setOf(
            "com.android.systemui",
            "com.google.android.inputmethod.latin",
            "com.android.inputmethod.latin",
        )

        @Volatile
        var instance: TouchRelayService? = null
            private set

        /** Called (on the main thread) when the teacher turns the service on. */
        var onConnected: (() -> Unit)? = null

        /** Called on the main thread when the page on screen changes. */
        var onPageChanged: ((String) -> Unit)? = null

        /** A browser page scrolled (main thread): (page key, page offset x, y in screen pixels). */
        var onScrolled: ((String, Int, Int) -> Unit)? = null

        /** Any app's window came up (its package): to know when Android's share menu has gone. */
        var onAppShown: ((String) -> Unit)? = null

        /** The app really in front (see [frontApp]), a moment after any window came up. */
        var onFrontApp: ((String) -> Unit)? = null

        private const val FRONT_SETTLE_MS = 500L
        /** As in touch_relay.xml. */
        private const val EVENT_TIMEOUT_MS = 150L
    }
}
