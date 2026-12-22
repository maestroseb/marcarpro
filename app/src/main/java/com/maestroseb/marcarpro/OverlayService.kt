package com.maestroseb.marcarpro

import android.annotation.SuppressLint

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams as WLP
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.edit
import androidx.core.graphics.get
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Hosts the ink layer and its floating controls, each in its own overlay window:
 *  - the main orb, which opens the ring of tools (long press = undo); on its rim, the cursor
 *    badge (writing ↔ using the screen underneath) and the ink-colour dot, which opens the ring
 *    of colours (tap, or press and slide onto one);
 *  - the ring of tools, "several pupils" among them, in the teacher's order;
 *  - the whiteboard button (on its own, draggable): an endless white page to write on; its
 *    scissors badge cuts a box of the screen out onto it (an exercise of the digital book…);
 *  - the clear-all button (press and hold);
 *  - a palette card next to the pen, highlighter or eraser, or next to the orb.
 */
class OverlayService : Service() {

    companion object {
        const val ACTION_STOP = "com.maestroseb.marcarpro.action.STOP"

        /** Opens the whiteboard (e.g. from a shortcut). */
        const val ACTION_WHITEBOARD = "com.maestroseb.marcarpro.action.WHITEBOARD"
        const val ACTION_PANEL_CROP = "com.maestroseb.marcarpro.action.PANEL_CROP"
        const val ACTION_SETUP = "com.maestroseb.marcarpro.action.SETUP"

        /** Readable without binding (the boot receiver checks it). */
        @Volatile
        var running = false
            private set

        internal const val CHANNEL = "overlay"

        /** Started by the boot receiver: a good moment to install a waiting update. */
        const val EXTRA_BOOT = "boot"
        private const val NOTIFICATION_ID = 7
        private const val PASS_THROUGH_ALPHA = 0.8f
        private const val RELAY_SETTLE_MS = 40L
        private const val RELAY_TIMEOUT_MS = 1000L
        private const val IDLE_CLOSE_MS = 10_000L
        private const val UNDO_HOLD_MS = 550L
        private const val REOPEN_GUARD_MS = 600L
        private const val CLEAR_HOLD_MS = 900L
        private const val SAVE_DELAY_MS = 1500L
        private const val SAVE_ON_EXIT_MS = 2000L
        private const val MAX_BOARDS = 24
        private const val ANNOUNCE_RETRY_MS = 100L
        private const val PAGE_RETRY_MS = 300L
        private const val PAGE_FILE_DAYS = 30L
        private const val UPDATE_FIRST_CHECK_MS = 60_000L
        private const val FRESH_START_MS = 10L * 60 * 1000
        private const val UPDATE_TICK_MS = 10L * 60 * 1000
        private const val WINDOWS_TICK_MS = 3000L
        private const val RELAY_WATCH_MS = 1000L
        private const val WINDOWS_ASK_GAP_MS = 20_000L
        private const val WINDOWS_ASKS = 3
        private const val VERSION_ANSWER_MS = 4000L
        private const val UPDATE_IDLE_MS = 30L * 60 * 1000

        // Before the screenshot: the floating controls (and the whiteboard's ink) must be gone.
        private const val CROP_SETTLE_MS = 120L
        private const val CROP_AFTER_WHITEBOARD_MS = 400L
        private const val CROP_LOADING_RETRY_MS = 100L
        private const val BLANK_GRID = 20
        private const val BLANK_INK_DP = 6f
        private const val BLANK_TOLERANCE = 20
        private const val BLANK_SHARE = 0.9f
        private const val PASTE_FOCUS_MS = 400L
        private const val QUICK_DISTANCE_DP = 54f
        private const val QUICK_POP_STAGGER_MS = 40L
        private const val SIDE_MARGIN_DP = 16f
        private const val PALETTE_FROM = 0.86f
        private const val PALETTE_GROW_MS = 220L
        // The clear-all button's first place (its centre, from the top right corner), and the page
        // pill under it: its card's right edge lines up with the button's (40 − 16 = 24 dp).
        private const val TRASH_RIGHT_DP = 40f
        private const val TRASH_TOP_DP = 100f
        // A new key since 1.5.0: the clear-all button's old spot, top right, is now the page pill's.
        private const val TRASH_POSITION = "clearAll"
        private const val CLOCK_POSITION = "clock"
        private const val LOCK_POSITION = "lock"
        private const val LOCK_HOLD_MS = 1500L
        private const val PILL_EDGE_DP = 24f
        private const val SHARE_WAIT_MS = 150L
        private const val PDF_MIME = "application/pdf"
        private const val DRIVE_DONE_MS = 6000L
        private const val DRIVE_ASK_MS = 2500L
        private const val DRIVE_QR_MS = 5 * 60_000L
        // Android's share menu (its package before and after Android 13's own module).
        private val SHARE_MENUS = setOf(
            "android", "com.android.intentresolver", BuildConfig.APPLICATION_ID,
            "com.android.documentsui", "com.google.android.documentsui",
        )
        private const val SHARE_MENU_SETTLE_MS = 800L
        /** Panels' own whiteboards: Marcar Pro hides while they are in front (see [stepAsideFor]). */
        private val OWN_WHITEBOARDS = setOf("com.smarttech.notebookplayer")
        /** Windows that come and go over any app (they don't mean the whiteboard was left). */
        private val PASSING_WINDOWS = setOf("com.android.systemui", "com.smart.inputmethod.latin", "android")
        private const val SHARE_MENU_MAX_MS = 180_000L
        // A PDF page may be at most 14,400 points a side; images stay under 4096 px a side.
        private const val PDF_MAX_POINTS = 14000f
        private const val CHROME_FADE_MS = 350L
        private const val RING_HIDE_SLACK_MS = 60L
        // An arc around the colour dot, pointing to four–five o'clock (mirrored at the right edge):
        // 36° apart at 54 dp is 33 dp between centres, a little more than each dot's window (they
        // must not overlap). Their angles are in OrbStyle: the orb draws them too during a drag.
        private const val QUICK_WINDOW_DP = 32f
        private const val SETUP_POLL_MS = 1000L
        private const val SETUP_WAIT_MS = 3L * 60 * 1000
        private const val PANEL_CROP_TIMEOUT_MS = 10L * 60 * 1000
        private const val PANEL_CROP_RETRIES = 30
        private const val PANEL_CROP_RETRY_MS = 150L
        private const val PANEL_CROP_WATCH_MS = 150L
        private const val PASTE_MAX_PX = 2400
        private const val CANVAS_FLAGS = WLP.FLAG_LAYOUT_IN_SCREEN or
            WLP.FLAG_LAYOUT_NO_LIMITS or WLP.FLAG_NOT_FOCUSABLE
    }

    private lateinit var wm: WindowManager
    private lateinit var prefs: Prefs
    private val handler = Handler(Looper.getMainLooper())

    private var canvas: AnnotationView? = null
    private var orbit: OrbitLayout? = null
    private var ringFloater: Floater? = null
    private var orbButton: OrbButton? = null

    // The ring's tools, for the orb's colour (each tool's tint).
    private var ringItems: List<RingItem> = emptyList()
    private var orbFloater: Floater? = null
    private var colorRing: ColorRingView? = null
    private var colorFloater: Floater? = null
    private var trashFloater: Floater? = null
    private var clockFloater: Floater? = null
    private var timerCard: TimerCardView? = null
    private var lockShield: View? = null
    private var lockFloater: Floater? = null
    private var locked = false
    /** Touches resting on the shield right now (a sheet of paper, a hand): the padlock ignores them. */
    private var shieldTouches = 0
    private var timerShown = false
    private val timerParams = WLP(
        WLP.WRAP_CONTENT, WLP.WRAP_CONTENT, WLP.TYPE_APPLICATION_OVERLAY,
        WLP.FLAG_NOT_FOCUSABLE or WLP.FLAG_LAYOUT_IN_SCREEN or WLP.FLAG_WATCH_OUTSIDE_TOUCH, PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        title = "Marcar Pro timer"
    }
    private var whiteView: MiniOrbView? = null
    private var whiteFloater: Floater? = null
    private var paperPicker: PaperPickerView? = null
    private var paperShown = false
    private val paperParams = WLP(
        WLP.WRAP_CONTENT, WLP.WRAP_CONTENT, WLP.TYPE_APPLICATION_OVERLAY,
        WLP.FLAG_NOT_FOCUSABLE or WLP.FLAG_LAYOUT_IN_SCREEN or WLP.FLAG_WATCH_OUTSIDE_TOUCH, PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.BOTTOM or Gravity.START
        title = "Marcar Pro paper"
    }
    // The saved whiteboards ("My boards", over the paper picker) and the page pill at the bottom.
    private lateinit var whiteboards: Boards
    private var boardList: BoardListView? = null
    private var boardsShown = false
    private val boardsParams = WLP(
        WLP.WRAP_CONTENT, WLP.WRAP_CONTENT, WLP.TYPE_APPLICATION_OVERLAY,
        WLP.FLAG_NOT_FOCUSABLE or WLP.FLAG_LAYOUT_IN_SCREEN or WLP.FLAG_WATCH_OUTSIDE_TOUCH, PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.BOTTOM or Gravity.START
        title = "Marcar Pro boards"
    }
    private var pagePill: PagePillView? = null
    private var pillShown = false
    private val pillParams = WLP(
        WLP.WRAP_CONTENT, WLP.WRAP_CONTENT, WLP.TYPE_APPLICATION_OVERLAY,
        WLP.FLAG_NOT_FOCUSABLE or WLP.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        title = "Marcar Pro pages"
    }
    private var driveCard: DriveCardView? = null
    private var driveShown = false
    private val driveParams = WLP(
        WLP.WRAP_CONTENT, WLP.WRAP_CONTENT, WLP.TYPE_APPLICATION_OVERLAY,
        WLP.FLAG_NOT_FOCUSABLE or WLP.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        title = "Marcar Pro drive"
    }
    private var shareCard: ShareCardView? = null
    private var shareShown = false
    private var sharing = false
    private val shareParams = WLP(
        WLP.WRAP_CONTENT, WLP.WRAP_CONTENT, WLP.TYPE_APPLICATION_OVERLAY,
        WLP.FLAG_NOT_FOCUSABLE or WLP.FLAG_LAYOUT_IN_SCREEN or WLP.FLAG_WATCH_OUTSIDE_TOUCH, PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        title = "Marcar Pro share"
    }
    // Docked windows (see [dock]).
    private val docked = ArrayList<View>()
    private var cropView: CropView? = null
    private var cropping = false
    private var cropFromWhiteboard = false
    private var cropWasPaused = false
    private var prompt: PromptView? = null
    private var hintView: HintView? = null

    // The whiteboard covers whatever is on screen; [underPage] is the page waiting underneath.
    private var whiteboard = false
    private var underPage = PageKeys.GENERAL
    private var closeTarget: CloseTargetView? = null
    private var closeFloater: Floater? = null
    private var palette: PaletteView? = null
    private var paletteShown = false
    private var paletteHiddenAt = 0L
    private var paletteTool = Tool.PEN
    private val paletteAnchor = Point()

    /** The controls go faint while the screen is used and not written on. */
    private val quiet = QuietControls(handler, ::quietViews, ::quietHeld)

    // Starts "using the screen" (the cursor): the panel is switched on for many things besides writing.
    private var paused = true

    // On the ViewBoard showing the PC, keeps our touches from also reaching the PC.
    private var panel: PanelTouch? = null

    // True while the panel shows another source (the OPS PC, HDMI…) instead of Android. Touch
    // there goes to the PC unless the board is reserved before it lands, and a contact can't be
    // re-routed once down: so it is either "writing" (whole board reserved) or "using the PC"
    // (paused, nothing reserved). The orb's cursor badge switches between the two.
    private var external = false

    private var screenRect = Rect()
    private var relaying = false
    private var relayHintShown = false

    private val canvasParams = WLP(
        WLP.MATCH_PARENT, WLP.MATCH_PARENT, WLP.TYPE_APPLICATION_OVERLAY, CANVAS_FLAGS, PixelFormat.TRANSLUCENT,
    ).apply {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            layoutInDisplayCutoutMode = WLP.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        title = "Marcar Pro ink"
    }

    private val paletteParams = WLP(
        WLP.WRAP_CONTENT, WLP.WRAP_CONTENT, WLP.TYPE_APPLICATION_OVERLAY,
        WLP.FLAG_NOT_FOCUSABLE or WLP.FLAG_WATCH_OUTSIDE_TOUCH or WLP.FLAG_LAYOUT_IN_SCREEN or WLP.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        title = "Marcar Pro palette"
    }

    private val idleClose = Runnable { closeRing() }

    // The board is saved shortly after every change, off the main thread, and on exit.
    private val io = Executors.newSingleThreadExecutor()

    // Updates: checked and downloaded on their own thread (a download must never delay a save),
    // installed only when nobody is writing.
    private val updates = Executors.newSingleThreadExecutor()
    private lateinit var updater: Updater
    private val startedAt = SystemClock.uptimeMillis()
    private var lastActivity = startedAt
    private var firstCheck = true
    private val updateTick = object : Runnable {
        override fun run() {
            // The first look after starting (the panel switched on) always asks GitHub.
            val force = firstCheck
            firstCheck = false
            updates.execute {
                updater.checkAndDownload(force)
                val version = updater.readyVersion ?: return@execute
                handler.post { showVersionReady(version) }
                // Just switched on and nobody has used it yet: the update goes in now, before class
                // (a few seconds; the ink is saved and comes back). Otherwise the teacher is asked.
                if (lastActivity == startedAt && SystemClock.uptimeMillis() - startedAt < FRESH_START_MS) {
                    handler.post(::installUpdate)
                } else {
                    handler.post { offerUpdate(version) }
                }
            }
            if (SystemClock.uptimeMillis() - lastActivity > UPDATE_IDLE_MS) installUpdate()
            handler.postDelayed(this, UPDATE_TICK_MS)
        }
    }
    private val saveInk = Runnable { saveNow() }

    // Each browser page has its own board (and undo history); the most recent stay in memory.
    private var pageKey = PageKeys.GENERAL
    private var pendingPage: String? = null
    private val retryPage = Runnable { pendingPage?.let { showPage(it) } }
    private val boards = object : LinkedHashMap<String, AnnotationView.Board>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, AnnotationView.Board>) = size > MAX_BOARDS
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        Chrome.dark = 0f // the layer starts on the PC, never on a dark whiteboard
        startInForeground()
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        wm = getSystemService(WindowManager::class.java)
        prefs = Prefs(this)
        whiteboards = Boards(filesDir, prefs)
        windowsListener = WindowsBeacon(this, handler) { checkWindows() }.also { it.start() }
        val gone = whiteboards.tidy()
        val keep = whiteboards.ids
        io.execute {
            for (k in gone) InkStore.delete(pageFile(k))
            // Pictures of boards that are gone.
            filesDir.listFiles { f -> f.name.startsWith("thumb_") }?.forEach { f ->
                if (f.name.removePrefix("thumb_").removeSuffix(".png") !in keep) f.delete()
            }
        }
        val screen = wm.screenSize()
        val touch = PanelTouch(this).also { it.start() }
        panel = touch
        screenRect = Rect(0, 0, screen.x, screen.y)
        touch.onSourceChanged = { ext ->
            external = ext
            if (ext) askedWindows.clear()
            checkWindows()
            applyCanvasWindow()
            applyReservation()
            refresh()
            if (ext && !asideForWindows) toast(if (paused) R.string.mode_use_pc else R.string.mode_write_pc)
        }

        // 1. The ink layer. The saved ink is read off the main thread, so the orb is up at once.
        val ink = AnnotationView(windowContext()).apply {
            contentDescription = getString(R.string.canvas_description)
            fingerDraws = !(prefs.stylusSeen || hasStylusHardware())
            onStylusDetected = { prefs.stylusSeen = true }
            onPassThroughTap = { x, y ->
                quiet.screenUsed()
                relayTap(x, y)
            }
            onPassThroughDrag = { xs, ys, ms ->
                quiet.screenUsed()
                relayDrag(xs, ys, ms)
            }
            onWorking = { quiet.wake() }
            onInkShown = { refresh() }
            onMessage = { toast(it) }
            onPasteRequest = { x, y, copiedAt -> pasteFromClipboard(x, y, copiedAt) }
            onTextPlace = ::newText
            onVersionTap = ::onVersionTap
            showVersion(getString(R.string.version_mark, BuildConfig.VERSION_NAME), AnnotationView.VersionMark.IDLE)
            onTextEdit = ::editText
            onTypingTouch = { textEditor?.finish(commit = true) }
        }
        canvas = ink
        wm.addView(ink, canvasParams)
        pageKey = TouchRelayService.instance?.page ?: PageKeys.GENERAL
        ink.showBoard(loadBoard(ink, pageKey))
        TouchRelayService.onPageChanged = ::switchPage
        TouchRelayService.onAppShown = { pkg ->
            if (inkAway && !inkHeld && pkg !in SHARE_MENUS && SystemClock.uptimeMillis() - inkAwayAt > SHARE_MENU_SETTLE_MS) bringInkBack()
            // A whiteboard app coming up is believed at once; leaving it, only once it is
            // really gone from the front (bars and overlays come and go over it).
            if (pkg in OWN_WHITEBOARDS) stepAsideFor(true)
            else if (pkg !in PASSING_WINDOWS) frontAppChanged(TouchRelayService.instance?.frontApp() ?: pkg)
        }
        TouchRelayService.onFrontApp = ::frontAppChanged
        TouchRelayService.onScrolled = { key, dx, dy ->
            quiet.screenUsed()
            boards[key]?.let { canvas?.scrollBoard(it, dx.toFloat(), dy.toFloat()) }
        }
        io.execute(::forgetOldPages)
        ink.listener = AnnotationView.Listener {
            lastActivity = SystemClock.uptimeMillis()
            changed.add(pageKey)
            if (PageKeys.isWhiteboard(pageKey) && whiteboards.current == null) whiteboards.markQuickUsed()
            handler.removeCallbacks(saveInk)
            handler.postDelayed(saveInk, SAVE_DELAY_MS)
        }

        // 1b. What comes with the whiteboard: background picker, boards list, page pill (with the
        // share button) and share card. Docked now, under every floating button (see [dock]).
        // The quick board keeps the last paper chosen; a saved board, its own.
        paperPicker = PaperPickerView(this, onPick = { p ->
            if (whiteboards.current == null) prefs.paper = p else whiteboards.setPaper(p, whiteboards.current!!.color)
            canvas?.paperStyle = p
        }, onColor = { c ->
            if (whiteboards.current == null) prefs.paperColor = c else whiteboards.setPaper(whiteboards.current!!.paper, c)
            canvas?.paperColor = c
            applyChrome()
        }, onBoards = ::showBoards).apply {
            paper = prefs.paper
            paperColor = prefs.paperColor
            // Opening the list makes the window taller (upwards): the PC must not get those touches either.
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> if (paperShown) reservePaper() }
        }
        applyBoardPaper()
        boardList = BoardListView(this, boardListener)
        pagePill = PagePillView(this, onPrev = { goToPage(whiteboards.page - 1) }, onNext = { goToPage(whiteboards.page + 1) }, onAdd = ::addPage, onShare = ::toggleShare)
        shareCard = ShareCardView(this, onPick = ::share, onOutside = ::hideShare)
        dock(paperPicker!!, paperParams)
        dock(boardList!!, boardsParams)
        dock(pagePill!!, pillParams)
        dock(shareCard!!, shareParams)
        driveCard = DriveCardView(this, onClose = ::closeDrive)
        dock(driveCard!!, driveParams)
        timerCard = TimerCardView(this, onOutside = ::hideTimerCard, onDone = ::hideTimerCard)
        dock(timerCard!!, timerParams)
        textEditor().dock()

        // 2. Clear-all: press and hold.
        val trash = TrashView(this)
        val trashF = Floater(wm, trash, dpi(52f), core = dpi(20f))
        trashFloater = trashF
        trashF.attach(prefs.position(TRASH_POSITION, Point(screen.x - dpi(TRASH_RIGHT_DP), dpi(TRASH_TOP_DP))))
        reserve(PanelTouch.AREA_TRASH, trashF)
        trash.setOnTouchListener(quiet.waking(FloatGestures(trashF, CLEAR_HOLD_MS,
            onTap = {
                textEditor?.finish(commit = true)
                toast(R.string.clear_hold)
            },
            onLongPress = ::clearAll,
            onPressChanged = { pressing -> trash.hold(pressing, CLEAR_HOLD_MS) },
            onDragEnd = { x, y, _ ->
                prefs.savePosition(TRASH_POSITION, x, y)
                reserve(PanelTouch.AREA_TRASH, trashF)
            },
        )))

        // 2b. Clock: only with the whiteboard; at first just left of the share button, then wherever dropped.
        var clockF: Floater? = null
        val clock = ClockView(this,
            onResize = { w ->
                clockF?.let { f ->
                    // It grows towards the free side: on the right of the screen (next to Share, at
                    // first) to the left, so it never covers the buttons in the corner.
                    if ((f.view as ClockView).timerOnLeft) f.resizeKeepingRight(w) else f.resizeKeepingLeft(w)
                    if (pillShown) reserve(PanelTouch.AREA_CLOCK, f)
                }
            },
            onEnd = ::timerEnded,
        )
        timerCard?.clock = clock
        clock.growLeft = { (clockF?.cx ?: 0) > wm.screenSize().x / 2 }
        clockF = Floater(wm, clock, clock.windowWidth, core = clock.windowHeight / 2,
            coreRight = clock.windowWidth / 2, coreLeft = clock.windowWidth / 2, height = clock.windowHeight)
        clockFloater = clockF
        clockF.attach(prefs.position(CLOCK_POSITION, clockHome(clock)))
        clockF.params.flags = clockF.params.flags or WLP.FLAG_NOT_TOUCHABLE
        clock.visibility = View.INVISIBLE
        runCatching { wm.updateViewLayout(clock, clockF.params) }
        clock.setOnTouchListener(FloatGestures(clockF,
            onTap = ::toggleTimerCard,
            longPressEnabled = { false },
            onPressChanged = { pressing -> clock.pressedLook = pressing },
            onDragStart = ::hideTimerCard,
            onDragEnd = { x, y, _ ->
                prefs.savePosition(CLOCK_POSITION, x, y)
                reserve(PanelTouch.AREA_CLOCK, clockF)
            },
        ))

        // 3. Close target, shown while the main orb is dragged (under the orb, never touchable).
        val target = CloseTargetView(this)
        closeTarget = target
        val targetF = Floater(wm, target, dpi(124f), core = dpi(62f), flags = WLP.FLAG_NOT_TOUCHABLE)
        closeFloater = targetF
        targetF.attach(screen.x / 2, screen.y - dpi(96f))

        // 4. Main orb and its ring, each in its own window (added last, so they float above the others).
        // What is used all the time sits in the ring; the rest waits in drawers that open on a second
        // arc. A drawer with a single tool would be a needless tap: that tool sits in the ring.
        val caseTint = 0xFF0C8F6F.toInt()
        val caseDrawer = listOf(
            RingItem(Tool.SHAPE, R.drawable.ic_shape, getString(R.string.tool_shape), tint = caseTint),
            RingItem(null, R.drawable.ic_ruler, getString(R.string.tool_ruler), RingToggle.RULER, tint = caseTint),
            RingItem(null, R.drawable.ic_protractor, getString(R.string.tool_protractor), RingToggle.PROTRACTOR, tint = caseTint),
            RingItem(null, R.drawable.ic_compass, getString(R.string.tool_compass), RingToggle.COMPASS, tint = caseTint),
            RingItem(null, R.drawable.ic_numberline, getString(R.string.tool_numberline), RingToggle.NUMBER_LINE, tint = caseTint),
        )
        val classTint = 0xFF5C677D.toInt()
        val classDrawer = listOf(
            RingItem(null, R.drawable.ic_hide, getString(R.string.tool_hide), RingToggle.HIDE, tint = classTint),
            RingItem(null, R.drawable.ic_lock, getString(R.string.tool_lock), RingToggle.LOCK, tint = classTint),
        )
        val ring = listOf(
            RingItem(Tool.PEN, R.drawable.ic_pen, getString(R.string.tool_pen), tint = 0xFF3B5BDB.toInt()),
            RingItem(Tool.HIGHLIGHTER, R.drawable.ic_highlighter, getString(R.string.tool_highlighter), tint = 0xFFF08C00.toInt()),
            RingItem(Tool.ERASER, R.drawable.ic_eraser, getString(R.string.tool_eraser), tint = 0xFFE03E5E.toInt()),
            RingItem(Tool.MAGIC, R.drawable.ic_magic, getString(R.string.tool_magic), tint = 0xFFC2255C.toInt()),
            RingItem(null, R.drawable.ic_text, getString(R.string.tool_text), RingToggle.TEXT, tint = 0xFF1C7ED6.toInt()),
            RingItem(null, R.drawable.ic_pupils, getString(R.string.tool_pupils), RingToggle.PUPILS, tint = 0xFF7048E8.toInt()),
            RingItem(null, R.drawable.ic_case, getString(R.string.tool_case), tint = caseTint, children = caseDrawer, drawerKey = "CASE"),
            RingItem(null, R.drawable.ic_school, getString(R.string.tool_class), tint = classTint, children = classDrawer, drawerKey = "CLASS"),
        )
        ringItems = ring
        // First time: against the right edge, a little above the middle (clear of the panel's own side tab).
        val orbAt = prefs.position("orb", Point(screen.x - dpi(64f), (screen.y * 0.4f).toInt()))
        // "Text" took the place of "Lasso" (1.7) in the teacher's order.
        val ringOrder = prefs.ringOrder.map { if (it == "LASSO") RingToggle.TEXT.name else it }
        val orbitView = OrbitLayout(this, ring, ringOrder, prefs.ringHidden, ::onRingItem)
        orbit = orbitView
        orbitView.onDrawer = ::armIdle
        orbitView.onOrderChanged = { order, hidden ->
            prefs.ringOrder = order
            prefs.ringHidden = hidden
        }
        orbitView.onEditChanged = { editing ->
            if (editing) {
                handler.removeCallbacks(idleClose)
                hidePalette()
                toast(R.string.ring_edit_hint)
            } else {
                armIdle()
            }
        }
        val ringF = Floater(wm, orbitView, orbitView.openSize, core = 0,
            flags = WLP.FLAG_NOT_TOUCHABLE or WLP.FLAG_WATCH_OUTSIDE_TOUCH)
        ringFloater = ringF
        ringF.attach(orbAt)
        orbitView.visibility = View.GONE // closed (see Floater.setTouchable)
        orbitView.onEmptyTap = ::closeRing
        orbitView.onOutside = ::onOutsideRing
        val colors = ColorRingView(this, ::onColorItem)
        colorRing = colors
        val colorF = Floater(wm, colors, colors.openSize, core = 0,
            flags = WLP.FLAG_NOT_TOUCHABLE or WLP.FLAG_WATCH_OUTSIDE_TOUCH)
        colorFloater = colorF
        colorF.attach(orbAt)
        colors.visibility = View.GONE
        colors.onEmptyTap = ::closeColors
        colors.onOutside = { x, y -> if (!nearOrb(x, y)) closeColors() }
        colors.onLanded = { orbButton?.pulse() }
        val orb = OrbButton(this)
        orbButton = orb
        // The cursor badge sticks out sideways, so the orb keeps a little further from the side edges.
        val orbF = Floater(wm, orb, dpi(110f), core = dpi(44f), coreRight = dpi(50f), coreLeft = dpi(50f))
        orbFloater = orbF
        orbF.attach(orbAt)
        screenWidth = screen.x
        orbMirrored = orbF.cx < screen.x / 2
        orb.setMirrored(orbMirrored, animate = false)
        reserve(PanelTouch.AREA_ORB, orbF)
        orb.setOnTouchListener(quiet.waking(FloatGestures(orbF, UNDO_HOLD_MS,
            // The cursor badge switches writing ↔ using the screen; while in use, the orb brings the pen back.
            // The colour dot opens the colours right there (or press it and slide onto one).
            onTap = {
                textEditor?.finish(commit = true)
                when {
                    orbitView.editing -> orbitView.stopEditing()
                    // On the whiteboard the badge is "Pupils" (its screen button goes back to the screen).
                    // While pupils write (anywhere) the badge is "Pupils" too: it brings the teacher back.
                    orb.downOnBadge && orb.pupilsBadge -> togglePupils()
                    orb.downOnBadge || paused -> togglePause()
                    // Pupils writing: the orb brings the teacher's pen back, like after the cursor.
                    orb.pupilsBadge && orb.pupilsOn -> {
                        closeRing()
                        togglePupils()
                    }
                    colors.isOpen -> closeColors()
                    orb.downOnDot -> openColors()
                    else -> toggleRing()
                }
            },
            // Holding the cursor badge goes straight to "Pupils" (a shortcut past the ring).
            onLongPress = {
                textEditor?.finish(commit = true)
                if (orb.downOnBadge) pupilsNow() else undo()
            },
            // A slow press on the dot (or on the badge already showing "Pupils") is still a tap, never an undo.
            longPressEnabled = { !orb.downOnDot && !(orb.downOnBadge && orb.pupilsBadge) },
            onDragStart = {
                // Nothing stays open where the orb was: the ring, the colours, the palette card.
                closeRing()
                closeColors()
                hidePalette()
                orbDragging = true
                updateQuick()
                target.show(true)
            },
            onDragMove = ::onOrbDragged,
            slideEnabled = { orb.downOnDot && !paused },
            onSlide = ::slideColors,
            onDragEnd = { x, y, cancelled ->
                // A gesture the system cancels over the × must not close the app.
                if (target.armed && !cancelled) {
                    exit()
                } else {
                    target.armed = false
                    target.show(false)
                    orb.animate().scaleX(1f).scaleY(1f).setDuration(140).start()
                    prefs.savePosition("orb", x, y)
                    reserve(PanelTouch.AREA_ORB, orbF)
                    orbDragging = false
                    updateQuick()
                }
            },
        )))

        // 4b. The quick colours: the last ones used, next to the orb, one tap away.
        repeat(Prefs.QUICK_COUNT) { i ->
            val v = QuickColorView(this)
            v.setOnClickListener { onQuickColor(i) }
            v.setOnTouchListener(quiet.waking())
            // Narrower than the gap between two dots: windows that overlapped sent a tap on the
            // edge of one dot to its neighbour.
            val q = Floater(wm, v, dpi(QUICK_WINDOW_DP), core = dpi(QUICK_WINDOW_DP / 2))
            q.attach(orbF.cx, orbF.cy)
            q.park()
            quickFloaters += q
        }

        // 5. Whiteboard button, on its own (first time: bottom right).
        val white = MiniOrbView(this, R.drawable.ic_whiteboard, R.drawable.ic_scissors).apply {
            contentDescription = getString(R.string.whiteboard)
        }
        whiteView = white
        // The scissors stick out at two o'clock, so the button keeps a little further from the right edge.
        val whiteF = Floater(wm, white, dpi(84f), core = dpi(28f), coreRight = dpi(44f))
        whiteFloater = whiteF
        whiteF.attach(prefs.position("whiteboard", Point(screen.x - dpi(56f), screen.y - dpi(150f))))
        reserve(PanelTouch.AREA_WHITEBOARD, whiteF)
        white.setOnTouchListener(quiet.waking(FloatGestures(whiteF,
            onTap = { if (white.downOnBadge) startCrop() else toggleWhiteboard() },
            onDragEnd = { x, y, _ ->
                prefs.savePosition("whiteboard", x, y)
                reserve(PanelTouch.AREA_WHITEBOARD, whiteF)
            },
        )))

        // 5b. Screen lock: a full-screen shield that eats every touch (on top of everything added so
        // far) and the padlock above it, the only thing that answers. Both GONE until locked.
        val shield = object : View(this) {
            @SuppressLint("ClickableViewAccessibility")
            override fun onTouchEvent(e: MotionEvent): Boolean {
                shieldTouches = when (e.actionMasked) {
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> 0
                    MotionEvent.ACTION_POINTER_UP -> e.pointerCount - 1
                    else -> e.pointerCount
                }
                return true
            }
        }.apply { visibility = View.GONE; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        lockShield = shield
        wm.addView(shield, WLP(
            WLP.MATCH_PARENT, WLP.MATCH_PARENT, WLP.TYPE_APPLICATION_OVERLAY,
            WLP.FLAG_NOT_FOCUSABLE or WLP.FLAG_NOT_TOUCHABLE or WLP.FLAG_LAYOUT_IN_SCREEN or WLP.FLAG_LAYOUT_NO_LIMITS or WLP.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.START; title = "Marcar Pro lock" })
        val padlock = TrashView(this, R.drawable.ic_lock, accent = 0xFF3B5BDB.toInt()).apply {
            contentDescription = getString(R.string.lock_hold)
            visibility = View.GONE
        }
        val lockF = Floater(wm, padlock, dpi(52f), core = dpi(20f))
        lockFloater = lockF
        // First time: high in the top right corner, out of small children's reach.
        lockF.attach(prefs.position(LOCK_POSITION, Point(screen.x - dpi(40f), dpi(40f))))
        lockF.params.flags = lockF.params.flags or WLP.FLAG_NOT_TOUCHABLE
        runCatching { wm.updateViewLayout(padlock, lockF.params) }
        val lockGestures = FloatGestures(lockF, LOCK_HOLD_MS,
            onTap = { toast(R.string.lock_hold) },
            onLongPress = ::unlockScreen,
            onPressChanged = { pressing -> padlock.hold(pressing, LOCK_HOLD_MS) },
            onDragEnd = { x, y, _ -> prefs.savePosition(LOCK_POSITION, x, y) },
        )
        var lockIgnored = false
        padlock.setOnTouchListener { v, e ->
            // A sheet of paper or a hand on the screen (more than one touch, here or on the shield)
            // must never open it: only one clean finger held still.
            if (e.actionMasked == MotionEvent.ACTION_DOWN) lockIgnored = shieldTouches > 0
            if (!lockIgnored && e.pointerCount > 1) {
                lockIgnored = true
                val cancel = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
                lockGestures.onTouch(v, cancel)
                cancel.recycle()
            }
            if (!lockIgnored) lockGestures.onTouch(v, e)
            true
        }

        // 6. Palette card, shown on demand.
        palette = PaletteView(this, ::onPick).apply {
            onOutside = ::hidePalette
            onResized = { if (paletteShown) placePalette(paletteTool, paletteAnchor.x, paletteAnchor.y) }
        }

        updater = Updater(this)
        handler.postDelayed(updateTick, UPDATE_FIRST_CHECK_MS)
        announceUpdate()


        // It opens with the cursor ("using the screen"); the orb brings the pen, on an ink tool.
        val start = prefs.tool.takeIf { it != Tool.ERASER } ?: Tool.PEN
        ink.tool = start
        prefs.tool = start
        // The pen always starts with its fine tip.
        prefs.setSizeFor(Tool.PEN, 0)
        applyInk()
        applyCanvasWindow()
        quiet.wake()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Without the overlay permission onCreate gave up: there is nothing to act on.
        if (canvas == null) return START_NOT_STICKY
        // Opening the app never switches to writing (it starts on the cursor): the orb does that.
        when {
            intent?.getBooleanExtra(EXTRA_BOOT, false) == true -> installUpdate()
            intent?.action == ACTION_STOP -> stopSelf()
            intent?.action == ACTION_WHITEBOARD -> if (!whiteboard) toggleWhiteboard()
            intent?.action == ACTION_PANEL_CROP -> if (panelCropAsked) {
                // The images permission was just granted from the scissors: carry on cutting.
                panelCropAsked = false
                startPanelCrop()
            } else {
                refreshSetup()
            }
            intent?.action == ACTION_SETUP -> showSetup()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        textEditor?.finish(commit = true)
        TouchRelayService.onPageChanged = null
        TouchRelayService.onAppShown = null
        SaveActivity.onClosed = null
        TouchRelayService.onFrontApp = null
        TouchRelayService.onScrolled = null
        driveRun?.cancelled = true
        TouchRelayService.onConnected = null
        handler.removeCallbacksAndMessages(null)
        quiet.stop()
        panel?.onSourceChanged = null
        windowsListener?.stop()
        windowsListener = null
        stopRelay()
        panel?.stop()
        panelCrop.stop()
        canvas?.settle()
        saveNow()
        io.shutdown()
        // Let the last save reach the disk: the process may be killed soon after (panel switched off).
        runCatching { io.awaitTermination(SAVE_ON_EXIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS) }
        running = false // only now: the board is on disk
        updates.shutdown()
        closeFloater?.detach()
        cropView?.let { runCatching { wm.removeView(it) } }
        closePrompt()
        closeSetup()
        hintView?.let { runCatching { wm.removeView(it) } }
        showPaperPicker(false)
        hideBoards()
        showPagePill(false)
        textEditor?.undock()
        for (v in docked) runCatching { wm.removeView(v) }
        docked.clear()
        hidePalette()
        whiteFloater?.detach()
        for (q in quickFloaters) q.detach()
        orbFloater?.detach()
        colorFloater?.detach()
        ringFloater?.detach()
        trashFloater?.detach()
        clockFloater?.detach()
        lockFloater?.detach()
        lockShield?.let { runCatching { wm.removeView(it) } }
        canvas?.let { runCatching { wm.removeView(it) } }
        canvas = null
        super.onDestroy()
    }

    // region Closing and saving

    /** Near the × the orb snaps onto it, so letting go there closes the app. */
    private fun onOrbDragged(x: Int, y: Int) {
        // Past the middle of the screen the orb turns into its mirror image. A small margin, so a
        // finger resting right on the middle doesn't make it turn back and forth.
        val middle = screenWidth / 2
        val margin = dpi(SIDE_MARGIN_DP)
        val mirrored = x < middle + (if (orbMirrored) margin else -margin)
        if (mirrored != orbMirrored) {
            orbMirrored = mirrored
            orbButton?.setMirrored(mirrored, animate = true)
        }
        val target = closeTarget ?: return
        val t = closeFloater ?: return
        val near = hypot((x - t.cx).toFloat(), (y - t.cy).toFloat()) < dp(80f)
        if (near != target.armed) target.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        target.armed = near
        orbButton?.let { it.animate().scaleX(if (near) 0.8f else 1f).scaleY(if (near) 0.8f else 1f).setDuration(140).start() }
        if (near) orbFloater?.moveTo(t.cx, t.cy)
    }

    /** Closes Marcar Pro; the ink is saved and comes back next time. A waiting update goes in now. */
    private fun exit() {
        toast(R.string.closed_saved)
        installUpdate()
        stopSelf()
    }

    private fun installUpdate() {
        if (!::updater.isInitialized) return
        updates.execute {
            if (updater.installIfReady() == Updater.Install.NEEDS_PERMISSION) handler.post(::askToAllowUpdates)
        }
    }

    // region Version mark (the whiteboard's bottom right corner)

    /** A tap on the version mark: looks for a newer version now, or installs the one waiting. */
    private fun onVersionTap() {
        val ink = canvas ?: return
        when (ink.versionState) {
            AnnotationView.VersionMark.CHECKING -> return
            AnnotationView.VersionMark.NEW -> {
                installUpdate()
                return
            }
            else -> Unit
        }
        lastActivity = SystemClock.uptimeMillis()
        handler.removeCallbacks(versionBack)
        ink.showVersion(getString(R.string.version_checking), AnnotationView.VersionMark.CHECKING)
        updates.execute {
            val found = updater.checkAndDownload(force = true)
            val ready = updater.readyVersion
            handler.post {
                when {
                    ready != null -> showVersionReady(ready)
                    found == Updater.Check.FAILED -> showVersionFor(getString(R.string.version_offline), AnnotationView.VersionMark.OFFLINE)
                    else -> showVersionFor(getString(R.string.version_current), AnnotationView.VersionMark.CURRENT)
                }
            }
        }
    }

    /** A newer version is downloaded: the mark becomes an "Install" pill (the card may also offer it). */
    private fun showVersionReady(version: String) {
        handler.removeCallbacks(versionBack)
        canvas?.showVersion(getString(R.string.version_install, version), AnnotationView.VersionMark.NEW)
    }

    /** Shows an answer for a few seconds, then the version again. */
    private fun showVersionFor(text: String, state: AnnotationView.VersionMark) {
        canvas?.showVersion(text, state)
        handler.removeCallbacks(versionBack)
        handler.postDelayed(versionBack, VERSION_ANSWER_MS)
    }

    private val versionBack = Runnable {
        canvas?.showVersion(getString(R.string.version_mark, BuildConfig.VERSION_NAME), AnnotationView.VersionMark.IDLE)
    }

    // endregion

    /** After an update, says so once. */
    private fun announceUpdate() {
        val sp = getSharedPreferences("marcar_updates", MODE_PRIVATE)
        val last = sp.getString("announced", null)
        if (last != null && last != BuildConfig.VERSION_NAME) {
            toast(getString(R.string.updated, BuildConfig.VERSION_NAME), long = true)
        }
        if (last != BuildConfig.VERSION_NAME) sp.edit { putString("announced", BuildConfig.VERSION_NAME) }
    }

    // Pages whose ink changed since it was last written: only those are saved.
    private val changed = HashSet<String>()

    private fun saveNow() {
        val key = pageKey
        if (key !in changed) return
        // Until its saved ink is back, writing the board would overwrite that ink.
        if (key in loading) {
            handler.removeCallbacks(saveInk)
            handler.postDelayed(saveInk, SAVE_DELAY_MS)
            return
        }
        val ink = canvas ?: return
        changed.remove(key)
        val file = pageFile(key)
        if (ink.isEmpty) {
            // No file for a page without ink (visiting pages mustn't leave files behind).
            io.execute { InkStore.delete(file) }
            return
        }
        val data = ink.encodeInk()
        io.execute { InkStore.write(file, data) }
    }

    private fun pageFile(key: String) = File(filesDir, PageKeys.fileName(key))

    // Pages whose saved ink is still being read.
    private val loading = HashSet<String>()

    /**
     * The board for [key]: from memory, or a new one that fills in with the saved ink as soon as
     * it has been read and decoded on the IO thread (anything written meanwhile is kept).
     */
    private fun loadBoard(ink: AnnotationView, key: String): AnnotationView.Board {
        boards[key]?.let { return it }
        val board = ink.newBoard(paper = PageKeys.isWhiteboard(key))
        boards[key] = board
        val file = pageFile(key)
        loading.add(key)
        io.execute {
            val saved = InkStore.read(file)
            handler.post {
                loading.remove(key)
                if (saved.isNotEmpty()) canvas?.addSaved(board, saved)
            }
        }
        return board
    }

    /** Another tab or app came to the front: show its ink, keeping this page's for later. */
    private fun switchPage(key: String) {
        // Under the whiteboard the page can change; it shows again when the whiteboard closes.
        if (whiteboard) {
            underPage = key
            pendingPage = null
            return
        }
        showPage(key)
    }

    /**
     * Shows [key]'s board. A page change waits for the pen to lift; an explicit one ([now], the
     * whiteboard button) happens at once (whatever is half done is landed or dropped).
     */
    private fun showPage(key: String, now: Boolean = false, direction: Int = 0) {
        val ink = canvas ?: return
        handler.removeCallbacks(retryPage)
        if (key == pageKey) {
            pendingPage = null
            return
        }
        if (!now && !ink.isIdle) {
            // Never cut a stroke in half: switch as soon as the pen lifts.
            pendingPage = key
            handler.postDelayed(retryPage, PAGE_RETRY_MS)
            return
        }
        pendingPage = null
        textEditor?.finish(commit = true)
        handler.removeCallbacks(saveInk)
        saveNow()
        hidePalette()
        val leftInk = !ink.isEmpty
        pageKey = key
        ink.showBoard(loadBoard(ink, key), direction)
        if (!now) announceApp(key, leftInk)
    }

    private var announceLeftInk = false
    private val announce = Runnable { announceApp(pageKey, announceLeftInk) }

    /**
     * Says whose ink this is when another app comes to the front: "Ink of Chrome", or, when the
     * app left behind had ink and this one has none, "Drive · clean sheet". Nothing between two
     * empty boards, nor for browser tabs (they have always had their own ink).
     */
    private fun announceApp(key: String, leftInk: Boolean) {
        handler.removeCallbacks(announce)
        val pkg = PageKeys.appOf(key) ?: return
        if (key in loading) {
            // Its saved ink is still being read: wait to know whether it has any.
            announceLeftInk = leftInk
            handler.postDelayed(announce, ANNOUNCE_RETRY_MS)
            return
        }
        val has = canvas?.isEmpty == false
        if (!has && !leftInk) return
        val name = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }
            .getOrNull()?.takeIf { it.isNotBlank() } ?: return
        toast(getString(if (has) R.string.app_ink else R.string.app_ink_none, name))
    }

    /** Ink of pages not visited for a month goes away, so the board doesn't fill up. */
    private fun forgetOldPages() {
        val cutoff = System.currentTimeMillis() - PAGE_FILE_DAYS * 24 * 60 * 60 * 1000
        filesDir.listFiles { f -> f.name.startsWith("page_") && f.lastModified() < cutoff }?.forEach { it.delete() }
    }

    // endregion

    // region Ring and palette

    private fun toggleRing() {
        val o = orbit ?: return
        if (o.isOpen) closeRing() else openRing()
    }

    private fun openRing() {
        val o = orbit ?: return
        val f = orbFloater ?: return
        val ringF = ringFloater ?: return
        hidePalette()
        closeColors()
        // The ring window is empty while closed, so moving it under the orb is invisible.
        ringF.moveTo(f.cx, f.cy)
        ringF.setTouchable(true)
        reserve(PanelTouch.AREA_RING, ringF)
        val screen = wm.screenSize()
        o.open(f.cx, f.cy, screen.x, screen.y)
        armIdle()
        updateQuick()
    }

    private fun closeRing() {
        val o = orbit ?: return
        handler.removeCallbacks(idleClose)
        hidePalette()
        if (!o.isOpen) return
        panel?.clearArea(PanelTouch.AREA_RING)
        // The tools go in one after another: the window stays until the last is in, and the
        // quick colours come back then (they left first when the ring opened).
        val ms = (o.close() * animatorScale()).toLong()
        ringFloater?.closeAfter(ms + RING_HIDE_SLACK_MS)
        handler.removeCallbacks(quickBack)
        handler.postDelayed(quickBack, ms)
    }

    private val quickBack = Runnable { updateQuick() }

    /** The system's animation speed (developer options), which stretches every animator. */
    private fun animatorScale(): Float =
        android.provider.Settings.Global.getFloat(contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f)

    /** Whether a screen point is on the main orb (which toggles what is open itself). */
    private fun nearOrb(x: Float, y: Float): Boolean {
        val f = orbFloater ?: return false
        return hypot(x - f.cx, y - f.cy) <= dp(55f)
    }

    /** A touch outside the open ring closes it, unless it is on the orb (which toggles it) or the palette. */
    private fun onOutsideRing(x: Float, y: Float) {
        if (nearOrb(x, y)) return
        if (paletteShown) {
            val p = palette ?: return
            val px = paletteParams.x
            val py = paletteParams.y
            if (x >= px && x <= px + p.width && y >= py && y <= py + p.height) return
        }
        closeRing()
    }

    /** Like Smart Ink, the ring closes itself after a while without use. */
    private fun armIdle() {
        handler.removeCallbacks(idleClose)
        if (orbit?.editing == true) return
        handler.postDelayed(idleClose, IDLE_CLOSE_MS)
    }

    private fun onRingItem(item: RingItem, anchor: SatelliteView) {
        val ink = canvas ?: return
        armIdle()
        when (item.toggle) {
            RingToggle.HIDE -> {
                hidePalette()
                ink.inkHidden = !ink.inkHidden
                refresh()
                return
            }
            RingToggle.PUPILS -> {
                hidePalette()
                togglePupils()
                return
            }
            RingToggle.RULER -> {
                hidePalette()
                if (paused) togglePause()
                ink.toggleRuler { refresh() }
                refresh()
                return
            }
            RingToggle.COMPASS -> {
                hidePalette()
                if (paused) togglePause()
                ink.toggleCompass { refresh() }
                refresh()
                return
            }
            RingToggle.NUMBER_LINE -> {
                hidePalette()
                if (paused) togglePause()
                ink.toggleNumberLine { refresh() }
                refresh()
                return
            }
            RingToggle.PROTRACTOR -> {
                hidePalette()
                // To use it the board must take touches: writing again if the screen was in use.
                if (paused) togglePause()
                ink.toggleProtractor { refresh() }
                refresh()
                return
            }
            RingToggle.LOCK -> {
                hidePalette()
                closeRing()
                lockScreen()
                return
            }
            RingToggle.TEXT -> {
                // The next touch, with the finger or the pen, on any screen, says where it goes.
                hidePalette()
                closeRing()
                if (paused) togglePause()
                ink.textNext = true
                toast(R.string.text_hint)
                return
            }
            null -> Unit
        }
        val tool = item.tool ?: return
        val hasPalette = tool == Tool.PEN || tool == Tool.HIGHLIGHTER || tool == Tool.ERASER
        if (tool == ink.tool && hasPalette) {
            // Tapping the active tool again opens (or closes) its colour/size card.
            if (paletteShown || paletteJustClosed()) hidePalette() else showPalette(tool, anchor)
            return
        }
        hidePalette()
        ink.tool = tool
        prefs.tool = tool
        applyInk() // each tool has its own colour
    }

    // region Text

    private var textEditor: TextEditor? = null

    // The text on the board being corrected, or null for a new one.
    private var textInHand: Stroke? = null

    private fun textEditor() = textEditor ?: TextEditor(this, wm).also { ed ->
        textEditor = ed
        ed.onDone = ::onTextDone
        ed.onControls = ::onControl
        ed.onLeader = { canvas?.setTextLeader(it) }
        ed.shownColor = { canvas?.inkShown(it) ?: it }
        ed.keyboardBounds = { TouchRelayService.instance?.keyboardBounds() }
        ed.onAreas = { card, spot, keyboard ->
            panel?.setArea(PanelTouch.AREA_TEXT_CARD, card)
            panel?.setArea(PanelTouch.AREA_TEXT_SPOT, spot)
            panel?.setArea(PanelTouch.AREA_TEXT_KEYBOARD, keyboard)
        }
    }

    private fun onControl(x: Float, y: Float): Boolean =
        (listOfNotNull(orbFloater, trashFloater, whiteFloater) + quickFloaters).any { it.view.isShown && it.bounds().contains(x.toInt(), y.toInt()) }

    /** A new text where the teacher tapped: the first line's middle on the tap. */
    private fun newText(x: Float, y: Float) {
        // On a school ruling the text is in the school letter, as big as the rows, its lines on them.
        canvas?.ruling()?.let { r ->
            // The tap picks the row: the first line goes on the one nearest to it.
            val font = prefs.textFontRuled
            val size = r.letterSize(font)
            val first = TextBody(this, "x", size, r.period, font = font).firstBaseline
            startTyping(x, y - first, "", prefs.colorFor(Tool.PEN), size, -1, r.period, r::lineNear, font, r::letterSize)
            return
        }
        val i = prefs.textSize
        val size = dp(TextEditor.SIZES_DP[i])
        startTyping(x, y - size * 0.6f, "", prefs.colorFor(Tool.PEN), size, i, font = prefs.textFontPlain)
    }

    private fun editText(s: Stroke) {
        val ink = canvas ?: return
        val (x, y, size, period) = ink.textOnScreen(s)
        ink.beginTextEdit(s)
        textInHand = s
        // A text on the ruling keeps to it while the board still has those rows.
        val rows = ink.ruling()?.takeIf { period > 0f && abs(it.period - period) < 1f }
        val index = if (period > 0f) -1 else TextEditor.SIZES_DP.indexOfFirst { dp(it) == size }
        // An older text on the ruling had its wrapped lines cut by line breaks: they go, so it wraps again.
        val whole = ink.unbaked(s)
        val words = whole ?: s.text.orEmpty()
        val turned = abs(s.points[1].y - s.points[0].y) > 0.01f || s.points[1].x < s.points[0].x
        startTyping(x, y, words, s.color, size, index, period, rows?.let { it::lineNear }, s.textFont, rows?.let { it::letterSize }, s.runs, ink.textWrapOnScreen(s), turned, whole != null)
    }

    private fun startTyping(
        tapX: Float, y: Float, text: String, color: Int, size: Float, sizeIndex: Int, period: Float = 0f,
        snap: ((Float) -> Float)? = null, font: Int = -1, letterSize: ((Int) -> Float)? = null,
        runs: List<TextRun> = emptyList(), wrap: Float = 0f, turned: Boolean = false, joined: Boolean = false,
    ) {
        lastActivity = SystemClock.uptimeMillis()
        hidePalette()
        closeRing()
        closeColors()
        canvas?.typing = true
        // Over the PC the panel gives the front USB keyboard to Windows; while typing, to us.
        panel?.frontUsbToAndroid()
        // Right by the edge there would be room for a couple of letters: a new text starts a little before.
        val x = if (text.isEmpty()) kotlin.math.min(tapX, wm.screenSize().x - dp(24f) - 4 * size).coerceAtLeast(0f) else tapX
        textEditor().open(x, y, text, color, size, sizeIndex, period, snap, font, letterSize, runs, wrap, canvas?.zoomedIn == true, turned, joined)
    }

    private fun onTextDone(d: TextEditor.Draft?) {
        panel?.frontUsbBack()
        val ink = canvas ?: return
        ink.typing = false
        lastActivity = SystemClock.uptimeMillis()
        if (d != null && d.sizeIndex >= 0) prefs.textSize = d.sizeIndex
        if (d != null && d.font >= 0) if (d.period > 0f) prefs.textFontRuled = d.font else prefs.textFontPlain = d.font
        val s = textInHand
        textInHand = null
        when {
            s != null -> ink.endTextEdit(s, d?.text, d?.color ?: s.color, d?.size ?: 0f, d?.x ?: 0f, d?.y ?: 0f, d?.period ?: 0f, d?.font ?: -1, d?.runs ?: emptyList(), d?.wrap ?: 0f)
            d != null && d.text.isNotEmpty() -> ink.addText(d.text, d.color, d.size, d.x, d.y, d.period, d.font, d.runs, d.wrap)
        }
    }

    // endregion

    private fun showPalette(tool: Tool, anchor: View) {
        val loc = IntArray(2).also { anchor.getLocationOnScreen(it) }
        placePalette(tool, loc[0] + anchor.width / 2, loc[1] + dpi(32f))
    }

    /** The tool a colour is for: the ink tool in use, or the pen. */
    private fun inkTarget(): Tool = when (val t = canvas?.tool) {
        Tool.PEN, Tool.HIGHLIGHTER, Tool.SHAPE -> t
        else -> Tool.PEN
    }

    // Whose thickness a card shows: magic ink writes with the pen's, and from the eraser a thickness means "write".
    private fun sizeOwner(tool: Tool): Tool = when (tool) {
        Tool.PEN, Tool.HIGHLIGHTER, Tool.SHAPE -> tool
        else -> inkTarget()
    }

    /** Picking a colour while erasing (or with magic ink) means "write". */
    private fun toInkTool() {
        val ink = canvas ?: return
        val tool = inkTarget()
        if (ink.tool == tool) return
        ink.tool = tool
        prefs.tool = tool
    }

    /** The orb's colour dot: the colours around the orb, whatever the tool. */
    private fun openColors() {
        val f = orbFloater ?: return
        val view = colorRing ?: return
        val win = colorFloater ?: return
        if (view.isOpen) return
        closeRing()
        // The window is empty while closed, so moving it under the orb is invisible.
        win.moveTo(f.cx, f.cy)
        win.setTouchable(true)
        reserve(PanelTouch.AREA_RING, win) // never open together with the ring of tools
        val screen = wm.screenSize()
        val colors = Presets.COLORS.toList() + prefs.customColors
        view.open(f.cx, f.cy, screen.x, screen.y, colors, prefs.colorFor(inkTarget()), orbMirrored)
        updateQuick()
    }

    /** Closes the colours; [picked] flies into the orb's dot. */
    private fun closeColors(picked: ColorRingView.Item? = null) {
        val view = colorRing ?: return
        if (!view.isOpen) return
        // Closed without a colour: the quick colour being changed stays as it was.
        if (!quickToPalette) editingQuick = -1
        panel?.clearArea(PanelTouch.AREA_RING)
        // The window stays until the colours are back in the dot (as the ring of tools does).
        val ms = (view.close(picked) * animatorScale()).toLong()
        colorFloater?.closeAfter(ms + RING_HIDE_SLACK_MS)
        handler.removeCallbacks(quickBack)
        handler.postDelayed(quickBack, ms)
    }

    /** Pressing the colour dot and sliding: the colours open, follow the finger, and letting go picks. */
    private fun slideColors(x: Float, y: Float, end: Boolean) {
        textEditor?.finish(commit = true)
        val view = colorRing ?: return
        if (!view.isOpen) openColors()
        if (!end) {
            view.hover(x, y)
            return
        }
        val item = if (x.isNaN()) null else view.itemAt(x, y)
        if (item == null) closeColors() else onColorItem(item)
    }

    private fun onColorItem(item: ColorRingView.Item) {
        lastActivity = SystemClock.uptimeMillis()
        when (item) {
            is ColorRingView.Item.Ink -> {
                toInkTool()
                prefs.setColorFor(inkTarget(), item.color)
                keepQuick(item.color)
                // The dot takes the new colour when it lands there.
                orbButton?.holdInk()
                applyInk()
                closeColors(item)
            }
            ColorRingView.Item.Add -> {
                val f = orbFloater ?: return
                // A colour of one's own for a quick colour: the picker carries on with it.
                quickToPalette = true
                closeColors()
                quickToPalette = false
                toInkTool()
                val tool = inkTarget()
                palette?.startPicking(prefs.colorFor(tool))
                placePalette(tool, f.cx, f.cy)
            }
        }
    }

    /** The tap that closed the card (as a touch outside it, on its way down) shouldn't open it again. */
    private fun paletteJustClosed() = SystemClock.uptimeMillis() - paletteHiddenAt < REOPEN_GUARD_MS

    /** Shows the card for [tool] next to the point ([ax], [ay]), opening away from the orb. */
    private fun placePalette(tool: Tool, ax: Int, ay: Int) {
        val p = palette ?: return
        val orbF = orbFloater ?: return
        paletteTool = tool
        paletteAnchor.set(ax, ay)
        p.showFor(tool, prefs.colorFor(tool), prefs.sizeFor(sizeOwner(tool)), prefs.eraserIndex, prefs.customColors)
        p.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val pw = p.measuredWidth
        val ph = p.measuredHeight
        val gap = dpi(36f)
        val screen = wm.screenSize()
        // Open outwards from the ring: above a tool at the top, beside one on the side, and so on.
        // From the orb itself, towards the middle of the screen.
        val fromOrb = ax == orbF.cx && ay == orbF.cy
        val dx = if (fromOrb) screen.x / 2 - ax else ax - orbF.cx
        val dy = if (fromOrb) 0 else ay - orbF.cy
        val away = if (fromOrb) dpi(30f) else 0
        var x: Int
        var y: Int
        if (kotlin.math.abs(dy) >= kotlin.math.abs(dx)) {
            x = ax - pw / 2
            y = if (dy < 0) ay - gap - ph else ay + gap + dpi(16f)
        } else {
            x = if (dx < 0) ax - gap - away - pw else ax + gap + away
            y = ay - ph / 2
        }
        // Keep it on screen; if it would hit the top or bottom, flip to the other side.
        if (y < dpi(8f)) y = ay + gap + dpi(16f)
        if (y + ph > screen.y - dpi(8f)) y = ay - gap - ph
        x = x.coerceIn(dpi(8f), screen.x - pw - dpi(8f))
        paletteParams.x = x
        paletteParams.y = y.coerceIn(dpi(8f), screen.y - ph - dpi(8f))
        if (paletteShown) {
            wm.updateViewLayout(p, paletteParams)
        } else {
            // It grows out of what opened it: the tool, or the orb.
            p.pivotX = (ax - paletteParams.x).toFloat().coerceIn(0f, pw.toFloat())
            p.pivotY = (ay - paletteParams.y).toFloat().coerceIn(0f, ph.toFloat())
            p.scaleX = PALETTE_FROM
            p.scaleY = PALETTE_FROM
            p.alpha = 0f
            p.animate().scaleX(1f).scaleY(1f).alpha(1f).setStartDelay(0).setDuration(PALETTE_GROW_MS)
                .setInterpolator(android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)).withLayer().start()
            wm.addView(p, paletteParams)
        }
        paletteShown = true
        panel?.setArea(PanelTouch.AREA_PALETTE, Rect(paletteParams.x, paletteParams.y, paletteParams.x + pw, paletteParams.y + ph))
    }

    private fun hidePalette() {
        if (!paletteShown) return
        editingQuick = -1
        palette?.let {
            it.animate().cancel()
            runCatching { wm.removeView(it) }
            it.reset()
        }
        paletteShown = false
        paletteHiddenAt = SystemClock.uptimeMillis()
        panel?.clearArea(PanelTouch.AREA_PALETTE)
    }

    private fun onPick(pick: PaletteView.Pick) {
        if (orbit?.isOpen == true) armIdle()
        val ink = canvas ?: return
        if (pick is PaletteView.Pick.Color && pick.live) {
            // Dragging in the picker: the ink and the orb's dot follow; nothing is saved yet.
            ink.inkColor = pick.color
            orbButton?.inkColor = pick.color
            return
        }
        when (pick) {
            is PaletteView.Pick.Color -> {
                prefs.setColorFor(if (paletteTool == Tool.ERASER) inkTarget() else paletteTool, pick.color)
                if (pick.save) prefs.addCustomColor(pick.color)
                keepQuick(pick.color, done = false)
            }
            is PaletteView.Pick.Size -> prefs.setSizeFor(sizeOwner(paletteTool), pick.index)
            is PaletteView.Pick.Eraser -> prefs.eraserIndex = pick.index
        }
        // A colour or thickness from the orb's dot while erasing (or with magic ink) means "write".
        if (pick !is PaletteView.Pick.Eraser && (ink.tool == Tool.ERASER || ink.tool == Tool.MAGIC)) {
            ink.tool = Tool.PEN
            prefs.tool = Tool.PEN
        }
        applyInk()
        // While the picker is open the card stays as it is (rebuilding it would end the drag).
        if (paletteShown && palette?.isPicking != true) placePalette(paletteTool, paletteAnchor.x, paletteAnchor.y)
    }

    // endregion

    // region Modes

    /**
     * Opens or closes the endless whiteboard over whatever is on screen. A finger drags the paper,
     * two fingers zoom it; the pen writes as usual. Its ink is kept like any page's.
     */
    // Whether the screen was in use (the cursor) when the whiteboard opened: it is again after.
    private var pausedBeforeWhiteboard = false

    private fun toggleWhiteboard() {
        bringInkBack()
        textEditor?.finish(commit = true)
        if (!whiteboard) {
            // (Kept when the whiteboard comes back after a cut-out.)
            pausedBeforeWhiteboard = pausedBeforeWhiteboard || paused
            if (paused) togglePause()
            closeRing()
            underPage = pageKey
            whiteboard = true
            val binned = emptyQuickIfOld()
            applyBoardPaper()
            showPage(whiteboards.key, now = true)
            toast(if (binned) R.string.quick_to_bin else R.string.whiteboard_on, long = binned)
        } else {
            keepThumb()
            // Pupils write on the whiteboard; back on the screen the finger is for the apps or the PC again
            // (the user, 2026-12-11). Not on the way to a cut-out, which comes back to the whiteboard.
            if (!cropping && prefs.fingerMode == FingerMode.WRITE) {
                prefs.fingerMode = FingerMode.APPS
                canvas?.fingersWrite = false
            }
            whiteboard = false
            showPage(underPage, now = true)
            // Back to the cursor if that is where the teacher came from (not when a cut-out is on its way).
            if (!cropping) {
                val back = pausedBeforeWhiteboard
                pausedBeforeWhiteboard = false
                if (back && !paused) togglePause()
            }
        }
        whiteView?.on = whiteboard
        applyChrome()
        showPaperPicker(whiteboard)
        showPagePill(whiteboard)
        if (!whiteboard) hideBoards()
        refresh()
    }

    /** The background picker, at the bottom left, only while the whiteboard is open. */
    private fun showPaperPicker(show: Boolean) {
        val p = paperPicker ?: return
        if (show == paperShown) return
        paperShown = show
        if (!show) {
            p.collapse()
            park(p, paperParams)
            panel?.clearArea(PanelTouch.AREA_PAPER)
            return
        }
        paperParams.x = dpi(8f)
        paperParams.y = dpi(8f)
        unpark(p, paperParams)
        p.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        reservePaper()
    }

    private fun reservePaper() {
        val p = paperPicker ?: return
        val w = if (p.width > 0) p.width else p.measuredWidth
        val h = if (p.height > 0) p.height else p.measuredHeight
        val screen = wm.screenSize()
        panel?.setArea(PanelTouch.AREA_PAPER, Rect(paperParams.x, screen.y - paperParams.y - h, paperParams.x + w, screen.y - paperParams.y))
    }

    // region Boards and pages

    /** The paper of the board on the whiteboard (the quick board's is the last one chosen). */
    private fun applyBoardPaper() {
        val b = whiteboards.current
        val paper = b?.paper ?: prefs.paper
        val color = b?.color ?: prefs.paperColor
        canvas?.paperStyle = paper
        canvas?.paperColor = color
        applyChrome()
        paperPicker?.apply {
            this.paper = paper
            paperColor = color
            boardName = b?.name ?: getString(R.string.board_quick)
        }
    }

    private var chromeAnim: android.animation.ValueAnimator? = null

    /**
     * The controls' material follows the paper: graphite on a dark whiteboard, white everywhere
     * else, with a short fade between the two.
     */
    private fun applyChrome() {
        val target = if (whiteboard && (whiteboards.current?.color ?: prefs.paperColor).dark) 1f else 0f
        if (chromeAnim?.isRunning != true && Chrome.dark == target) return
        chromeAnim?.cancel()
        chromeAnim = android.animation.ValueAnimator.ofFloat(Chrome.dark, target).apply {
            duration = CHROME_FADE_MS
            addUpdateListener {
                Chrome.dark = it.animatedValue as Float
                for (v in listOf(trashFloater?.view, clockFloater?.view, whiteFloater?.view, pagePill, paperPicker)) v?.invalidate()
                boardList?.applyChrome()
            }
            // The list's rows take the colours when built: once, at the end.
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (boardsShown) refreshBoards()
                }
            })
            start()
        }
    }

    private fun quickKeys() = (0 until whiteboards.quickPages).map { Boards.pageKey(null, it) }

    /**
     * Gives the ink of [from] page keys to [to] (same order): in memory and on disk, after any
     * write already queued (the IO thread runs in order). The board on screen stays as it is.
     */
    private fun moveInk(from: List<String>, to: List<String>) {
        for ((a, b) in from.zip(to)) {
            boards.remove(a)?.let { boards[b] = it }
            if (changed.remove(a)) changed.add(b)
            if (pageKey == a) pageKey = b
        }
        val files = from.zip(to).map { (a, b) -> pageFile(a) to pageFile(b) }
        io.execute { for ((a, b) in files) if (a.exists()) a.renameTo(b) }
    }

    /**
     * The quick board empties itself the next day. Nothing is lost by surprise: yesterday's ink
     * goes to the bin as a board named after its day, for a week. True if it went there (the
     * caller says so: its own message would hide this one).
     */
    private fun emptyQuickIfOld(): Boolean {
        if (!whiteboards.quickExpired) return false
        val keys = quickKeys()
        if (keys.any { it in loading }) return false // being read: next time
        val written = keys.map { pageFile(it) }.filter { it.exists() }
        val hasInk = written.isNotEmpty() || keys.any { k -> boards[k]?.let { it.strokes.isNotEmpty() } == true }
        if (hasInk) {
            saveNow()
            val day = written.maxOfOrNull { it.lastModified() } ?: System.currentTimeMillis()
            val old = whiteboards.create(Boards.nameFor(day), prefs.paper, prefs.paperColor, pages = keys.size, trashed = true)
            moveInk(keys, keys.indices.map { Boards.pageKey(old.id, it) })
        }
        whiteboards.resetQuick()
        return hasInk
    }

    /**
     * Opens [board] (null: the quick board) on the whiteboard, on the page it was left at. The
     * list closes, unless [keepList] (the board in view was just thrown away from it).
     */
    private fun openBoard(board: Boards.Saved?, keepList: Boolean = false) {
        if (board === whiteboards.current) {
            hideBoards()
            return
        }
        keepThumb()
        whiteboards.open(board)
        val binned = board == null && emptyQuickIfOld()
        applyBoardPaper()
        showPage(whiteboards.key, now = true)
        updatePagePill()
        if (keepList) refreshBoards() else hideBoards()
        if (binned) toast(R.string.quick_to_bin, long = true)
        else if (!keepList) toast(board?.name ?: getString(R.string.board_quick))
    }

    /** The quick board becomes a saved board, named after now; the quick board starts again empty. */
    private fun saveQuick() {
        val keys = quickKeys()
        if (keys.any { it in loading }) return
        handler.removeCallbacks(saveInk)
        saveNow()
        val board = whiteboards.create(Boards.nameFor(System.currentTimeMillis()), prefs.paper, prefs.paperColor,
            pages = whiteboards.quickPages, page = whiteboards.quickPage)
        moveInk(keys, keys.indices.map { Boards.pageKey(board.id, it) })
        whiteboards.resetQuick()
        whiteboards.open(board)
        keepThumb()
        applyBoardPaper()
        updatePagePill()
        hideBoards()
        toast(getString(R.string.board_saved, board.name))
    }

    /** A new, empty saved board, with the paper of the one on the whiteboard. */
    private fun newBoard() {
        val c = whiteboards.current
        val board = whiteboards.create(Boards.nameFor(System.currentTimeMillis()), c?.paper ?: prefs.paper, c?.color ?: prefs.paperColor)
        openBoard(board)
    }

    /** Turns to [page] of the board on the whiteboard; a last page left empty goes away. */
    private fun goToPage(page: Int) {
        val ink = canvas ?: return
        if (page !in 0 until whiteboards.pages || page == whiteboards.page) return
        val leaving = whiteboards.page
        val dropLast = leaving == whiteboards.pages - 1 && page < leaving && ink.isEmpty && pageKey !in loading
        whiteboards.goTo(page)
        showPage(whiteboards.key, now = true, direction = if (page > leaving) 1 else -1)
        if (dropLast) {
            boards.remove(Boards.pageKey(whiteboards.current?.id, leaving))
            whiteboards.dropLastPage()
        }
        updatePagePill()
    }

    private fun addPage() {
        whiteboards.addPage()
        goToPage(whiteboards.pages - 1)
    }

    private val boardListener = object : BoardListView.Listener {
        override fun onOpenBoard(board: Boards.Saved?) = openBoard(board)
        override fun onPinBoard(board: Boards.Saved, pinned: Boolean) {
            whiteboards.setPinned(board, pinned)
            refreshBoards()
        }
        override fun onThrowBoard(board: Boards.Saved) {
            if (board === whiteboards.current) openBoard(null, keepList = true)
            whiteboards.throwAway(board)
            refreshBoards()
            toast(getString(R.string.board_thrown, board.name))
        }
        override fun onRestoreBoard(board: Boards.Saved) {
            whiteboards.restore(board)
            refreshBoards()
            toast(getString(R.string.board_restored, board.name))
        }
        override fun onSaveQuick() = saveQuick()
        override fun onNewBoard() = newBoard()
        override fun onBoardsOutside() = hideBoards()
        override fun boardThumb(board: Boards.Saved): android.graphics.Bitmap? = thumbs.getOrPut(board.id) {
            runCatching { android.graphics.BitmapFactory.decodeFile(thumbFile(board.id).path) }.getOrNull()
        }
    }

    // Pictures of the saved boards' ink, for the list: in memory once read, on disk as small PNGs.
    private val thumbs = HashMap<String, android.graphics.Bitmap?>()

    private fun thumbFile(id: String) = File(filesDir, "thumb_$id.png")

    /** Takes a new picture of the saved board on the whiteboard (the page in view). */
    private fun keepThumb() {
        val b = whiteboards.current ?: return
        val ink = canvas ?: return
        if (!whiteboard || !PageKeys.isWhiteboard(pageKey)) return
        val bmp = ink.thumbnail(dpi(BoardListView.THUMB_W_DP), dpi(BoardListView.THUMB_H_DP))
        thumbs[b.id] = bmp
        val file = thumbFile(b.id)
        io.execute {
            if (bmp == null) file.delete() else runCatching {
                file.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
    }

    /** "My boards", where the paper picker's card was. */
    private fun showBoards() {
        val v = boardList ?: return
        if (!whiteboard) return
        v.reset()
        keepThumb()
        refreshBoards()
        if (!boardsShown) {
            boardsShown = true
            boardsParams.x = dpi(8f) - dpi(10f) // the card's shadow margin lines it up with the picker
            boardsParams.y = dpi(8f) - dpi(10f)
            boardsParams.width = dpi(BoardListView.WIDTH_DP)
            unpark(v, boardsParams)
            v.addOnLayoutChangeListener(reserveBoards)
        }
    }

    private val reserveBoards = View.OnLayoutChangeListener { v, l, t, r, b, _, _, _, _ ->
        if (!boardsShown) return@OnLayoutChangeListener
        val screen = wm.screenSize()
        panel?.setArea(PanelTouch.AREA_BOARDS, Rect(boardsParams.x, screen.y - boardsParams.y - (b - t), boardsParams.x + (r - l), screen.y - boardsParams.y))
    }

    private fun refreshBoards() {
        val v = boardList ?: return
        val quickHasInk = whiteboards.current != null || canvas?.isEmpty == false || whiteboards.quickPages > 1
        v.show(whiteboards, quickHasInk)
    }

    private fun hideBoards() {
        val v = boardList ?: return
        if (!boardsShown) return
        boardsShown = false
        v.removeOnLayoutChangeListener(reserveBoards)
        park(v, boardsParams)
        panel?.clearArea(PanelTouch.AREA_BOARDS)
    }

    /** The page pill, at the bottom centre, only while the whiteboard is open. */
    private fun showPagePill(show: Boolean) {
        val v = pagePill ?: return
        if (show == pillShown) return
        pillShown = show
        showClock(show)
        if (!show) {
            hideShare()
            park(v, pillParams)
            panel?.clearArea(PanelTouch.AREA_PAGES)
            return
        }
        updatePagePill()
        v.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        unpark(v, pillParams, place = false)
        placePagePill()
    }

    /** The clock comes and goes with the whiteboard, like the page pill (hidden, never removed). */
    private fun showClock(show: Boolean) {
        val f = clockFloater ?: return
        f.params.flags = if (show) f.params.flags and WLP.FLAG_NOT_TOUCHABLE.inv() else f.params.flags or WLP.FLAG_NOT_TOUCHABLE
        f.view.visibility = if (show && !controlsHidden) View.VISIBLE else View.INVISIBLE
        runCatching { wm.updateViewLayout(f.view, f.params) }
        if (show) reserve(PanelTouch.AREA_CLOCK, f) else {
            panel?.clearArea(PanelTouch.AREA_CLOCK)
            hideTimerCard()
        }
    }

    private fun toggleTimerCard() {
        if (timerShown) hideTimerCard() else showTimerCard()
    }

    /** Under the clock's capsule (above it near the bottom), their left edges lined up. */
    private fun showTimerCard() {
        val v = timerCard ?: return
        val f = clockFloater ?: return
        if (!whiteboard) return
        hideShare()
        timerShown = true
        v.refresh()
        v.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val screen = wm.screenSize()
        val b = f.bounds()
        val shadow = dpi(10f) - dpi(8f) // the card's shadow margin is a little wider than the clock's
        timerParams.x = (b.left - shadow).coerceIn(0, (screen.x - v.measuredWidth).coerceAtLeast(0))
        val below = b.bottom - dpi(8f) - dpi(10f) + dpi(6f)
        timerParams.y = if (below + v.measuredHeight <= screen.y) below else (b.top + dpi(8f) + dpi(10f) - dpi(6f) - v.measuredHeight).coerceAtLeast(0)
        unpark(v, timerParams)
        v.enter(fromAbove = timerParams.y >= b.bottom - dpi(20f))
        panel?.setArea(PanelTouch.AREA_TIMER, Rect(timerParams.x, timerParams.y, timerParams.x + v.measuredWidth, timerParams.y + v.measuredHeight))
    }

    private fun hideTimerCard() {
        val v = timerCard ?: return
        if (!timerShown) return
        timerShown = false
        park(v, timerParams)
        panel?.clearArea(PanelTouch.AREA_TIMER)
    }

    /** A countdown reached zero: a soft chime (the capsule already says so in red). */
    private fun timerEnded() {
        runCatching {
            val uri = android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_NOTIFICATION) ?: return
            android.media.RingtoneManager.getRingtone(this, uri)?.play()
        }
    }

    /** The clock's first place: its capsule just left of the share button, on the page pill's line. */
    private fun clockHome(clock: ClockView): Point {
        val pill = pagePill ?: return Point(wm.screenSize().x / 2, dpi(PILL_EDGE_DP) + dpi(22f))
        pill.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val screen = wm.screenSize()
        val m = dpi(8f)
        val shareLeft = screen.x - dpi(PILL_EDGE_DP) - pill.measuredWidth + 2 * m
        val capsule = clock.windowWidth - 2 * m
        return Point(shareLeft - dpi(6f) - capsule / 2, dpi(PILL_EDGE_DP) + dpi(22f))
    }

    /**
     * The page pill stays in the top right corner, away from the date and heading teachers write on
     * the left; the clear-all button starts just under it and can be moved anywhere.
     */
    private fun placePagePill() {
        val v = pagePill ?: return
        if (!pillShown) return
        val screen = wm.screenSize()
        val w = v.measuredWidth
        val h = v.measuredHeight
        val m = dpi(8f) // the pill's shadow margin round its card
        val edge = dpi(PILL_EDGE_DP)
        pillParams.x = screen.x - edge - w + m
        pillParams.y = edge - m
        runCatching { wm.updateViewLayout(v, pillParams) }
        panel?.setArea(PanelTouch.AREA_PAGES, Rect(pillParams.x, pillParams.y, pillParams.x + w, pillParams.y + h))
        if (shareShown) placeShareCard()
    }

    // region Docked windows

    /**
     * Adds a window that comes and goes with the whiteboard, hidden. They are all added once,
     * before the floating buttons: a window added later covers the ones before it, and the
     * floating buttons (orb, clear-all, whiteboard) must stay on top of everything. Hiding (rather
     * than removing) also keeps the panel from showing a new window's first frame as a grey square.
     * Hidden ones stay on screen, invisible: parked far off screen (1.9.0–1.9.3) they made the
     * panel's own Crop capture the PC as a grey square on some ViewSonic panels.
     */
    private fun dock(v: View, p: WLP) {
        park(v, p, attached = false)
        wm.addView(v, p)
        docked.add(v)
    }

    /** Invisible and untouchable (no outside touches either), where it was. */
    private fun park(v: View, p: WLP, attached: Boolean = true) {
        p.flags = p.flags or WLP.FLAG_NOT_TOUCHABLE
        v.visibility = View.INVISIBLE
        if (attached) runCatching { wm.updateViewLayout(v, p) }
    }

    /** Visible and touchable; [place] = also moved to where [p] now says. */
    private fun unpark(v: View, p: WLP, place: Boolean = true) {
        p.flags = p.flags and WLP.FLAG_NOT_TOUCHABLE.inv()
        v.visibility = View.VISIBLE
        if (place) runCatching { wm.updateViewLayout(v, p) }
    }

    // endregion

    // region Share

    private fun toggleShare() {
        if (shareShown) hideShare() else showShare()
    }

    private fun showShare() {
        val v = shareCard ?: return
        if (!whiteboard || shareShown) return
        hideBoards()
        hideTimerCard()
        shareShown = true
        v.busy = null
        v.pages = whiteboards.pages
        v.boardName = boardTitle()
        v.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        unpark(v, shareParams, place = false)
        placeShareCard()
        pagePill?.shareOpen = true
    }

    /** Under the page pill, their right edges lined up. */
    private fun placeShareCard() {
        val v = shareCard ?: return
        val pill = pagePill ?: return
        val shadow = dpi(10f) - dpi(8f) // the card's shadow margin is a little wider than the pill's
        shareParams.x = pillParams.x + pill.measuredWidth - v.measuredWidth + shadow
        shareParams.y = pillParams.y + pill.measuredHeight - dpi(8f) - dpi(10f) + dpi(6f)
        runCatching { wm.updateViewLayout(v, shareParams) }
        panel?.setArea(PanelTouch.AREA_SHARE, Rect(shareParams.x, shareParams.y, shareParams.x + v.measuredWidth, shareParams.y + v.measuredHeight))
    }

    private fun hideShare() {
        val v = shareCard ?: return
        if (!shareShown || sharing) return
        shareShown = false
        park(v, shareParams)
        panel?.clearArea(PanelTouch.AREA_SHARE)
        pagePill?.shareOpen = false
    }

    /** The board's name for the card and the file: a saved board's own, else "Board" and the day. */
    private fun boardTitle(): String {
        val name = whiteboards.current?.name ?: "${getString(R.string.share_quick_name)} ${Boards.nameFor(System.currentTimeMillis())}"
        return name.replaceFirstChar { it.titlecase() }
    }

    /**
     * Shares the whiteboard as one PDF of every page. The pages are drawn here (main thread: the
     * board's paints), the file is written on the IO thread into Downloads › Marcar Pro, and then
     * it goes to the teacher's Drive or to a USB stick (see [shared]).
     */
    private fun share(kind: ShareKind) {
        val ink = canvas ?: return
        val card = shareCard ?: return
        if (sharing) return
        if (!ShareFiles.supported) {
            hideShare()
            toast(R.string.share_old_android)
            return
        }
        // Pages not seen yet this session are read first (all of them, for the PDF).
        val keys = (0 until whiteboards.pages).map { Boards.pageKey(whiteboards.current?.id, it) }
        val pages = keys.map { if (it == pageKey) null else loadBoard(ink, it) }
        if (keys.any { it in loading }) {
            card.busy = kind
            handler.postDelayed({ if (shareShown && !sharing) share(kind) }, SHARE_WAIT_MS)
            return
        }
        val lists = pages.map { b -> (b ?: ink.currentBoard).strokes.toList() }.filter { it.isNotEmpty() }
        if (lists.isEmpty()) {
            hideShare()
            toast(R.string.share_empty)
            return
        }
        sharing = true
        card.busy = kind
        val title = boardTitle()
        // Let the card show "Preparing…" before the drawing takes the main thread.
        // One page per turn of the main thread: the ink and the orb keep answering in between.
        val pdf = android.graphics.pdf.PdfDocument()
        val name = ShareFiles.fileName(title, "pdf")
        fun page(i: Int) {
            if (i == lists.size) {
                io.execute {
                    val uri = runCatching {
                        ShareFiles.save(this, name, PDF_MIME) { out -> try { pdf.writeTo(out) } finally { pdf.close() } }
                    }.getOrNull()
                    handler.post { shared(kind, uri, name) }
                }
                return
            }
            val ok = runCatching {
                val list = lists[i]
                ink.exportArea(list)?.let { area ->
                    // One point per screen pixel (the page fits any screen or sheet); huge boards are scaled down.
                    val scale = minOf(1f, PDF_MAX_POINTS / maxOf(area.width(), area.height()))
                    val info = android.graphics.pdf.PdfDocument.PageInfo.Builder(
                        (area.width() * scale).toInt().coerceAtLeast(1), (area.height() * scale).toInt().coerceAtLeast(1), i + 1,
                    ).create()
                    val p = pdf.startPage(info)
                    ink.drawExport(p.canvas, list, area, scale)
                    pdf.finishPage(p)
                }
            }.onFailure { android.util.Log.w("MarcarShare", "PDF page ${i + 1} failed", it) }.isSuccess
            if (ok) {
                handler.post { page(i + 1) }
            } else {
                pdf.close()
                shared(kind, null, name)
            }
        }
        // Let the card show "Preparing…" before the drawing takes the main thread.
        handler.post { page(0) }
    }

    /** The PDF is in Downloads: on to the teacher's Drive or to the USB stick. */
    private fun shared(kind: ShareKind, uri: android.net.Uri?, name: String) {
        sharing = false
        hideShare()
        if (uri == null) {
            toast(R.string.share_failed)
            return
        }
        when (kind) {
            ShareKind.USB -> {
                // Android reports the screens behind "Save as" late: the ink waits for it to close.
                stepAside()
                inkHeld = true
                SaveActivity.onClosed = { inkHeld = false; bringInkBack() }
                if (runCatching { startActivity(SaveActivity.intent(this, uri, name, PDF_MIME)) }.isFailure) bringInkBack()
            }
            ShareKind.DRIVE -> showDrive(uri, name)
        }
    }

    /**
     * Android's own screens are activities: they show under our windows, so the whiteboard closes
     * and the screen is the teacher's (the cursor), and the ink over the apps steps aside until
     * another app comes up (the screen closed), the teacher uses our controls, or after a while.
     * The whiteboard button brings everything back.
     */
    private fun stepAside() {
        if (!paused) togglePause() else if (whiteboard) toggleWhiteboard()
        canvas?.visibility = View.INVISIBLE
        inkAway = true
        inkAwayAt = SystemClock.uptimeMillis()
        handler.postDelayed(inkBack, SHARE_MENU_MAX_MS)
    }

    /**
     * «A mi Drive»: the card with the QR code, in the middle of the screen, while a thread asks
     * the web whether the teacher tapped «Guardar» and then sends the PDF to their Drive (see [DriveLink]).
     */
    private fun showDrive(uri: android.net.Uri, name: String) {
        val v = driveCard ?: return
        if (!DriveLink.configured) {
            toast(R.string.drive_not_set, long = true)
            return
        }
        driveRun?.cancelled = true
        v.reset()
        v.fileName = name
        v.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val screen = wm.screenSize()
        driveParams.x = (screen.x - v.measuredWidth) / 2
        driveParams.y = (screen.y - v.measuredHeight) / 2
        unpark(v, driveParams)
        driveShown = true
        panel?.setArea(PanelTouch.AREA_DRIVE, Rect(driveParams.x, driveParams.y, driveParams.x + v.measuredWidth, driveParams.y + v.measuredHeight))
        val run = DriveRun(uri, name)
        driveRun = run
        Thread(run, "marcar-drive").start()
    }

    private fun closeDrive() {
        val v = driveCard ?: return
        driveRun?.cancelled = true
        driveRun = null
        if (!driveShown) return
        driveShown = false
        park(v, driveParams)
        v.reset()
        panel?.clearArea(PanelTouch.AREA_DRIVE)
    }

    private var driveRun: DriveRun? = null

    private inner class DriveRun(val uri: android.net.Uri, val name: String) : Runnable {
        @Volatile var cancelled = false

        private fun show(state: DriveCardView.State) = handler.post { if (!cancelled) driveCard?.state = state }

        override fun run() {
            try {
                val session = DriveLink.Session(name, SystemClock.uptimeMillis() + DRIVE_QR_MS)
                handler.post { if (!cancelled) driveCard?.show(session) }
                var upload: String? = null
                while (!cancelled && upload == null) {
                    Thread.sleep(DRIVE_ASK_MS)
                    if (cancelled) return
                    if (SystemClock.uptimeMillis() > session.expiresAt) return show(DriveCardView.State.EXPIRED).let { }
                    // A moment without internet: ask again.
                    val a = runCatching { DriveLink.ask(session) }.getOrNull() ?: continue
                    if (a.ready) upload = a.upload ?: error("no upload address")
                }
                if (cancelled) return
                show(DriveCardView.State.SAVING)
                DriveLink.send(this@OverlayService, session, upload!!, uri, { cancelled }) { p ->
                    handler.post { if (!cancelled) driveCard?.progress = p }
                }
                show(DriveCardView.State.DONE)
                handler.postDelayed({ if (driveRun === this && driveCard?.state == DriveCardView.State.DONE) closeDrive() }, DRIVE_DONE_MS)
            } catch (_: InterruptedException) {
            } catch (e: Exception) {
                android.util.Log.w("MarcarPro", "drive: $e")
                show(DriveCardView.State.FAILED)
            }
        }
    }

    /**
     * Over a panel's own whiteboard (SMART's) Marcar Pro gets out of the way altogether: its ink
     * and floating buttons hide while that app is in front and come back as they were after.
     */
    private var asideForWhiteboard = false

    /**
     * Takes the teacher to Settings › SMART › Annotation (see [SmartInk]) and says which switch
     * to turn off; without the accessibility service, or if the way isn't found, Settings open
     * and the message gives the whole path.
     */
    private fun openSmartInk() {
        if (!paused) togglePause()
        val relay = TouchRelayService.instance
        val byHand = {
            runCatching { startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            toast(R.string.setup_smart_ink_path, long = true)
        }
        if (relay == null) return byHand()
        SmartInk(this, relay).open { there -> if (there) toast(R.string.smart_ink_there, long = true) else toast(R.string.setup_smart_ink_path, long = true) }
    }

    private fun frontAppChanged(pkg: String) = stepAsideFor(pkg in OWN_WHITEBOARDS)

    private fun stepAsideFor(whiteboardApp: Boolean) {
        if (whiteboardApp == asideForWhiteboard) return
        asideForWhiteboard = whiteboardApp
        applyAside()
    }

    /** Hidden for either reason: SMART's whiteboard in front, or the PC's own Windows Marcar Pro. */
    private var asideApplied = false

    /** Hides or brings back the ink and the controls according to both reasons together. */
    private fun applyAside() {
        val wanted = asideForWhiteboard || asideForWindows
        if (wanted == asideApplied) return
        asideApplied = wanted
        if (wanted) {
            textEditor?.finish(commit = true)
            if (whiteboard) toggleWhiteboard()
            closeRing()
            closeColors()
            canvas?.visibility = View.INVISIBLE
            showControls(false)
            // The PC is what is touched now: nothing of ours may keep its touches.
            if (asideForWindows) releaseAreas()
        } else {
            if (!inkAway) canvas?.visibility = View.VISIBLE
            showControls(true)
            reserveControls()
        }
        applyReservation()
    }

    // region The PC's Windows Marcar Pro

    private var windowsListener: WindowsBeacon? = null
    private var asideForWindows = false
    private val askedWindows = HashMap<String, Int>()
    private var lastWindowsAsk = -WINDOWS_ASK_GAP_MS
    private val windowsTick = Runnable { checkWindows() }

    /**
     * Looks at what the PC has announced: pairs with it when this panel has none yet, and steps
     * aside while the paired PC shows its own Marcar Pro on the screen. Runs on every packet, when
     * the source changes and every 3 s while paired and on the PC (silence = it died without `off`).
     */
    private fun checkWindows() {
        val beacon = windowsListener ?: return
        val now = SystemClock.elapsedRealtime()
        if (external && prefs.windowsPairedId == null) pairWindows(beacon, now)
        val id = prefs.windowsPairedId
        val active = external && id != null && beacon.isActive(id, now)
        if (active) beacon.addressOf(id!!)?.hostAddress?.let { if (it != prefs.windowsPairedAddr) prefs.windowsPairedAddr = it }
        beacon.seek(external, active, id, prefs.windowsPairedAddr)
        handler.removeCallbacks(windowsTick)
        if (external && id != null) handler.postDelayed(windowsTick, WINDOWS_TICK_MS)
        if (active != asideForWindows) {
            asideForWindows = active
            applyAside()
            if (!active && external) toast(if (paused) R.string.mode_use_pc else R.string.mode_write_pc)
        }
        val state = "external=$external paired=$id active=$active pupils=${id != null && beacon.isPupils(id, now)}"
        if (state != lastWindowsState) {
            lastWindowsState = state
            android.util.Log.i("MarcarBeacon", state)
        }
        syncRelay(beacon, id, active, now)
    }

    private var lastWindowsState = ""

    private var pupilsRelay: PupilsRelay? = null

    /**
     * The PC is in pupils mode: Android catches the touches (the whole screen reserved) and sends
     * them over. Every way out lands here (pupils off, source changed, PC not active, silence for
     * longer than the beacon's validity), and [checkWindows] runs every second meanwhile.
     */
    private fun syncRelay(beacon: WindowsBeacon, id: String?, active: Boolean, now: Long) {
        val addr = if (id != null) beacon.addressOf(id) else null
        val wanted = active && external && id != null && addr != null && beacon.isPupils(id, now)
        val relay = pupilsRelay
        if (wanted) {
            if (relay != null) {
                relay.retarget(addr!!)
                handler.removeCallbacks(windowsTick)
                handler.postDelayed(windowsTick, RELAY_WATCH_MS)
                return
            }
            val screen = wm.screenSize()
            val r = PupilsRelay(this, wm, screen.x, screen.y)
            pupilsRelay = r
            r.start(addr!!, id!!)
            panel?.setArea(PanelTouch.AREA_RELAY, Rect(0, 0, screen.x, screen.y))
            handler.removeCallbacks(windowsTick)
            handler.postDelayed(windowsTick, RELAY_WATCH_MS)
        } else if (relay != null) {
            stopRelay()
        }
    }

    /** Releases the screen at once: catcher gone, area freed. Safe to call when not relaying. */
    private fun stopRelay() {
        pupilsRelay?.stop()
        pupilsRelay = null
        panel?.clearArea(PanelTouch.AREA_RELAY)
    }

    private fun pairWindows(beacon: WindowsBeacon, now: Long) {
        val near = beacon.recent(now)
        if (near.isEmpty()) return
        // The network may carry other classrooms' PCs, and the touches of this panel will go to the
        // paired one: ask, once and for all, whether its number is on this very screen.
        if (now - lastWindowsAsk < WINDOWS_ASK_GAP_MS) return
        val (id, name) = near.firstOrNull { (askedWindows[it.first] ?: 0) < WINDOWS_ASKS } ?: return
        askedWindows[id] = (askedWindows[id] ?: 0) + 1 // a few times per run; «Sí» is the only way in
        lastWindowsAsk = now
        toast(getString(R.string.windows_ask, WindowsBeacon.code(id)), action = getString(R.string.windows_yes)) {
            pairWith(id, name)
            toast(getString(R.string.windows_paired, name), long = true)
            checkWindows()
        }
    }

    private fun pairWith(id: String, name: String) {
        prefs.windowsPairedId = id
        prefs.windowsPairedName = name
    }

    /** From the setup card: forgets the PC; this panel shows its own Marcar Pro again. */
    private fun forgetWindows() {
        prefs.forgetWindows()
        askedWindows.clear()
        checkWindows()
        setupView?.refresh()
    }

    /** While aside for the PC, none of our controls may hold back touches meant for it. */
    private fun releaseAreas() {
        val ids = listOf(
            PanelTouch.AREA_INK, PanelTouch.AREA_ORB, PanelTouch.AREA_RING, PanelTouch.AREA_WHITEBOARD,
            PanelTouch.AREA_TRASH, PanelTouch.AREA_CLOCK, PanelTouch.AREA_PAGES,
        ) + (0 until Prefs.QUICK_COUNT).map { PanelTouch.AREA_QUICK + it }
        for (id in ids) panel?.clearArea(id)
    }

    private fun reserveControls() {
        orbFloater?.let { reserve(PanelTouch.AREA_ORB, it) }
        whiteFloater?.let { reserve(PanelTouch.AREA_WHITEBOARD, it) }
        trashFloater?.let { reserve(PanelTouch.AREA_TRASH, it) }
        if (pillShown) clockFloater?.let { reserve(PanelTouch.AREA_CLOCK, it) }
        updateQuick()
    }

    // endregion

    private var inkAway = false
    private var inkAwayAt = 0L
    private var inkHeld = false
    private val inkBack = Runnable { bringInkBack() }

    private fun bringInkBack() {
        if (!inkAway) return
        inkAway = false
        inkHeld = false
        SaveActivity.onClosed = null
        handler.removeCallbacks(inkBack)
        if (!asideApplied) canvas?.visibility = View.VISIBLE
    }

    // endregion

    private fun updatePagePill() {
        pagePill?.set(whiteboards.page, whiteboards.pages)
    }

    // endregion

    // region Cut out to the whiteboard

    /**
     * The scissors: the screen is captured (without our controls), frozen, and a box drawn on it
     * goes to the whiteboard, under the cutouts already there, with room below to write.
     */
    private fun startCrop(sourceAsked: Boolean = false) {
        textEditor?.finish(commit = true)
        if (cropping) return
        // The source is asked again right now: the last answer (every 2 s) may be late or missing,
        // and Android's own capture of the PC comes out grey.
        val touch = panel
        if (!sourceAsked && !external && touch?.available == true) {
            touch.querySource { reply ->
                handler.post {
                    if (PanelTouch.sourceOf(reply)?.let { it != "ANDROID" } == true) cropExternal() else startCrop(sourceAsked = true)
                }
            }
            return
        }
        if (external) {
            cropExternal()
            return
        }
        val relay = TouchRelayService.instance
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return // no screenshots before Android 11
        if (relay == null) {
            // Every time it's needed: a button takes the teacher to the switch.
            askForRelay(crop = true)
            return
        }
        cropping = true
        cropWasPaused = paused
        if (paused) togglePause()
        closeRing()
        closeColors()
        // What gets cut out is the page under the whiteboard.
        val wasWhiteboard = whiteboard
        cropFromWhiteboard = wasWhiteboard
        if (whiteboard) toggleWhiteboard()
        showControls(false)
        handler.postDelayed({ shoot(relay, wasWhiteboard) }, if (wasWhiteboard) CROP_AFTER_WHITEBOARD_MS else CROP_SETTLE_MS)
    }

    /** The panel gives apps no picture of the PC or HDMI (it refuses VIDEO_AND_OSD shots): its own Crop can. */
    private fun cropExternal() {
        if (panelCrop.available) startPanelCrop() else toast(R.string.crop_external, long = true)
    }

    // On the PC or HDMI: the panel's own Crop cuts out, then its saved pictures come to the whiteboard.
    private val panelCrop by lazy { PanelCrop(this) }
    private var panelCropping = false

    private fun startPanelCrop(fromWhiteboard: Boolean = whiteboard) {
        if (cropping) return
        if (!panelCrop.canRead) {
            showPrompt(getString(R.string.panel_crop_title), getString(R.string.panel_crop_why), getString(R.string.panel_crop_allow)) {
                panelCropAsked = true
                askForImages()
            }
            return
        }
        val since = System.currentTimeMillis()
        cropping = true
        panelCropping = true
        closeRing()
        closeColors()
        // What gets cut out is what is under the whiteboard; our ink stays (it is part of the picture).
        cropFromWhiteboard = fromWhiteboard
        if (whiteboard) toggleWhiteboard()
        showControls(false)
        // The panel's Crop takes the touches meanwhile.
        applyCanvasWindow()
        panelCropSince = since
        panelCropRead = null
        panelCropClosed = false
        panelCropSizes.clear()
        if (!panelCrop.start { endPanelCrop(since) }) {
            finishPanelCrop(emptyList())
            toast(R.string.crop_external, long = true)
            return
        }
        // Should it never say it closed, the controls come back anyway.
        handler.postDelayed(panelCropTimeout, PANEL_CROP_TIMEOUT_MS)
        handler.postDelayed(watchPanelCrop, PANEL_CROP_WATCH_MS)
    }

    private var panelCropSince = 0L
    private var panelCropAsked = false

    private fun askForImages() {
        runCatching {
            startActivity(
                Intent(this, MainActivity::class.java)
                    .setAction(MainActivity.ACTION_ASK_IMAGES)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    // The saved cut-out, read as soon as the panel has written it (while its dialogs still close).
    private var panelCropRead: List<Pair<android.net.Uri, android.graphics.Bitmap>>? = null
    private var panelCropReading = false

    /**
     * After saving, the panel's Crop shows a "Saved" dialog and then stays open for more cut-outs
     * until its Exit is pressed. As soon as a cut-out is saved it is read, both are pressed for
     * the teacher, and the cut-out goes to the whiteboard without waiting for the Crop to close.
     */
    private val watchPanelCrop: Runnable = Runnable {
        if (!panelCropping) return@Runnable
        val since = panelCropSince
        val read = panelCropRead
        if (read == null) {
            if (!panelCropReading && panelCropSaved()) {
                panelCropReading = true
                io.execute {
                    val saved = panelCrop.savedSince(since)
                    // Only settled files (see readSettled): read too soon, a cut-out comes out grey.
                    val images = saved.mapNotNull { uri -> runCatching { readSettled(uri) }.getOrNull()?.let { uri to it } }
                    handler.post {
                        panelCropReading = false
                        if (since == panelCropSince && images.isNotEmpty() && images.size == saved.size) panelCropRead = images
                    }
                }
            }
            handler.postDelayed(watchPanelCrop, PANEL_CROP_WATCH_MS)
            return@Runnable
        }
        val relay = TouchRelayService.instance
        if (relay != null) {
            // "Finish" closes the dialog, then Exit closes the Crop (right away, or at the next look).
            panelCrop.label(PanelCrop.SAVED_TITLE)?.let { title ->
                if (relay.shows(PanelCrop.PACKAGE, title)) relay.press(PanelCrop.PACKAGE, null, panelCrop.label(PanelCrop.SAVED_CLOSE))
            }
            if (!relay.press(PanelCrop.PACKAGE, PanelCrop.EXIT_BUTTON, panelCrop.label(PanelCrop.EXIT_LABEL))) {
                handler.postDelayed(watchPanelCrop, PANEL_CROP_WATCH_MS)
                return@Runnable
            }
        }
        // Without the accessibility service the teacher closes the Crop; the cut-out comes now anyway.
        panelCrop.stop()
        finishPanelCrop(read)
    }

    /**
     * Whether the panel's Crop has finished saving: it says so with its "Saved" dialog, or it has
     * closed. Without the accessibility service (or its texts) there's no telling: the file decides.
     */
    private fun panelCropSaved(): Boolean {
        if (panelCropClosed) return true
        val relay = TouchRelayService.instance ?: return true
        val title = panelCrop.label(PanelCrop.SAVED_TITLE) ?: return true
        return relay.shows(PanelCrop.PACKAGE, title)
    }

    private var panelCropClosed = false
    private val panelCropSizes = java.util.concurrent.ConcurrentHashMap<android.net.Uri, Int>()

    /**
     * The panel's cut-out once it has settled: whole (see [wholeImage]) and the same size as at
     * the previous look. Null = look again. IO thread.
     */
    private fun readSettled(uri: android.net.Uri): android.graphics.Bitmap? {
        val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
        if (!wholeImage(bytes)) return null
        if (panelCropSizes.put(uri, bytes.size) != bytes.size) return null
        return decodeBytes(bytes)
    }

    private val panelCropTimeout = Runnable {
        panelCrop.stop()
        finishPanelCrop(emptyList())
    }

    /** The panel's Crop closed by itself (the teacher pressed Exit): what it saved goes to the whiteboard. */
    private fun endPanelCrop(since: Long, attempt: Int = 0) {
        if (canvas == null || !panelCropping) return
        panelCropClosed = true
        panelCropRead?.let {
            finishPanelCrop(it)
            return
        }
        // Still being read, or saved a moment ago: look again shortly.
        if (attempt < PANEL_CROP_RETRIES) {
            handler.removeCallbacks(watchPanelCrop)
            watchPanelCrop.run()
            handler.postDelayed({ endPanelCrop(since, attempt + 1) }, PANEL_CROP_RETRY_MS)
        } else {
            finishPanelCrop(emptyList())
        }
    }

    private fun finishPanelCrop(read: List<Pair<android.net.Uri, android.graphics.Bitmap>>) {
        if (!panelCropping) return
        handler.removeCallbacks(watchPanelCrop)
        handler.removeCallbacks(panelCropTimeout)
        panelCropping = false
        panelCropRead = null
        cropping = false
        showControls(true)
        applyCanvasWindow()
        if (read.isEmpty()) {
            // Cancelled: back to where the teacher was.
            if (cropFromWhiteboard && !whiteboard) toggleWhiteboard()
            return
        }
        if (!whiteboard) toggleWhiteboard()
        read.forEach { (_, image) -> placePicture(image) }
        // The whiteboard keeps its own copy: the panel's file isn't needed any more.
        deletePanelCrops(read.map { it.first })
    }

    // Asked once per run of the layer.
    private var askedForFiles = false

    /**
     * Deletes the panel's cut-out files once they are on the whiteboard. They belong to the
     * panel's Crop: Android lets Marcar Pro delete them only with "All files access", which the
     * teacher turns on once (a card offers it); without it the files stay.
     */
    private fun deletePanelCrops(uris: List<android.net.Uri>) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !android.os.Environment.isExternalStorageManager()) {
            if (!askedForFiles) {
                askedForFiles = true
                showPrompt(getString(R.string.files_title), getString(R.string.files_why), getString(R.string.relay_open)) {
                    runCatching {
                        startActivity(
                            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, android.net.Uri.parse("package:$packageName"))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                }
            }
            return
        }
        io.execute { for (uri in uris) runCatching { contentResolver.delete(uri, null, null) } }
    }

    private fun shoot(relay: TouchRelayService, wasWhiteboard: Boolean) {
        relay.screenshot { shot ->
            if (canvas == null) return@screenshot // the layer closed meanwhile
            showControls(true)
            if (shot == null || isBlank(shot)) {
                cropping = false
                if (panelCrop.available) {
                    // A video input Android can't see (the panel didn't say it was on the PC): the
                    // panel's own Crop can, so it does the cutting.
                    if (cropWasPaused && !paused) togglePause()
                    startPanelCrop(fromWhiteboard = wasWhiteboard)
                    return@screenshot
                }
                if (wasWhiteboard) toggleWhiteboard()
                toast(R.string.crop_failed, long = true)
            } else {
                showCrop(shot)
            }
        }
    }

    private fun showControls(visible: Boolean) {
        val v = if (visible) View.VISIBLE else View.INVISIBLE
        // The rings are closed by now; their windows stay GONE until they open.
        for (f in listOf(orbFloater, trashFloater, whiteFloater)) f?.view?.visibility = v
        clockFloater?.view?.visibility = if (visible && pillShown) View.VISIBLE else View.INVISIBLE
        controlsHidden = !visible
        updateQuick()
    }

    /**
     * A screen the capture can't see (a video input) comes back as one flat colour: black on
     * some panels, grey on others, maybe with our own ink on top. Blank = almost every sample of
     * a grid is the same colour.
     */
    private fun isBlank(shot: android.graphics.Bitmap): Boolean = isFlat(shot, canvas?.takeIf { it.visibility == View.VISIBLE })

    private fun isFlat(shot: android.graphics.Bitmap, ink: AnnotationView? = null): Boolean {
        val n = BLANK_GRID
        // Our own ink is in the capture: the points under it don't count (however much is written).
        val clear = dp(BLANK_INK_DP)
        val all = (0 until n * n).map { k -> shot.width * (k % n + 1) / (n + 1) to shot.height * (k / n + 1) / (n + 1) }
        val free = all.filter { (x, y) -> ink?.inkAt(x.toFloat(), y.toFloat(), clear) != true }
        val samples = (if (free.size >= all.size / 4) free else all).map { (x, y) -> shot[x, y] }.toIntArray()
        val first = samples.asList().groupingBy { it and 0xF0F0F0 }.eachCount().maxByOrNull { it.value }?.key ?: return true
        val same = samples.count { c ->
            val d = c and 0xFFFFFF
            abs(android.graphics.Color.red(d) - android.graphics.Color.red(first)) <= BLANK_TOLERANCE &&
                abs(android.graphics.Color.green(d) - android.graphics.Color.green(first)) <= BLANK_TOLERANCE &&
                abs(android.graphics.Color.blue(d) - android.graphics.Color.blue(first)) <= BLANK_TOLERANCE
        }
        return same >= samples.size * BLANK_SHARE
    }

    private fun showCrop(shot: android.graphics.Bitmap) {
        val view = CropView(this, shot) { r -> endCrop(shot, r) }
        cropView = view
        val params = WLP(
            WLP.MATCH_PARENT, WLP.MATCH_PARENT, WLP.TYPE_APPLICATION_OVERLAY, CANVAS_FLAGS, PixelFormat.OPAQUE,
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WLP.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            title = "Marcar Pro cut out"
        }
        wm.addView(view, params)
        // On the PC the box is drawn on our window, not on the PC.
        if (external) panel?.setArea(PanelTouch.AREA_INK, screenRect)
    }

    private fun endCrop(shot: android.graphics.Bitmap, box: Rect?) {
        cropView?.let { runCatching { wm.removeView(it) } }
        cropView = null
        cropping = false
        applyReservation()
        if (box == null || box.isEmpty) {
            // Cancelled: back to where the teacher was.
            if (cropFromWhiteboard && !whiteboard) toggleWhiteboard()
            if (cropWasPaused && !paused) togglePause()
            return
        }
        val piece = android.graphics.Bitmap.createBitmap(shot, box.left, box.top, box.width(), box.height())
        if (!whiteboard) toggleWhiteboard()
        placePicture(piece)
    }

    /** Onto the whiteboard, once its saved ink is back (the cutouts already there count). */
    /** Puts [piece] on the whiteboard: under what is there, or centred on [at] (board coordinates). */
    private fun placePicture(piece: android.graphics.Bitmap, at: android.graphics.PointF? = null) {
        if (pageKey in loading) {
            handler.postDelayed({ placePicture(piece, at) }, CROP_LOADING_RETRY_MS)
            return
        }
        val ink = canvas ?: return
        val stroke = (if (at == null) ink.addPicture(piece, null) else ink.addPictureAt(piece, null, at.x, at.y)) ?: return
        // The PNG for saving is made off the main thread (a save before it's ready makes it then).
        io.execute {
            val png = InkStore.png(piece)
            handler.post { if (stroke.imageData == null) stroke.imageData = png }
        }
    }

    // endregion

    // region Paste from Android's clipboard

    private var pasteWait: Runnable? = null

    /**
     * A long press on an empty spot of the whiteboard. Android only lets the focused window read
     * the clipboard, and the ink window never takes the focus (it would steal the keyboard from
     * the app below): it takes it for a moment, reads, and gives it back.
     */
    private fun pasteFromClipboard(x: Float, y: Float, copiedAt: Long) {
        val ink = canvas ?: return
        pasteWait?.let(handler::removeCallbacks)
        val read = object : Runnable {
            override fun run() {
                if (pasteWait !== this) return
                handler.removeCallbacks(this)
                pasteWait = null
                ink.onFocus = null
                readClipboard(x, y, copiedAt)
                applyCanvasWindow()
            }
        }
        pasteWait = read
        if (ink.hasWindowFocus()) {
            read.run()
            return
        }
        ink.onFocus = { has -> if (has) read.run() }
        // Should the focus never come (another window keeps it), read anyway: the clip just comes back empty.
        handler.postDelayed(read, PASTE_FOCUS_MS)
        canvasParams.flags = canvasParams.flags and WLP.FLAG_NOT_FOCUSABLE.inv()
        wm.updateViewLayout(ink, canvasParams)
    }

    /** An image copied in Android (newer than our own Copy) goes on the board; else our own Copy. */
    private fun readClipboard(x: Float, y: Float, copiedAt: Long) {
        val ink = canvas ?: return
        val clip = runCatching { getSystemService(android.content.ClipboardManager::class.java)?.primaryClip }.getOrNull()
        val uri = clip?.takeIf { it.description.timestamp > copiedAt }?.let { c ->
            (0 until c.itemCount).firstNotNullOfOrNull { i ->
                c.getItemAt(i).uri?.takeIf { u ->
                    c.description.hasMimeType("image/*") ||
                        runCatching { contentResolver.getType(u) }.getOrNull()?.startsWith("image/") == true
                }
            }
        }
        if (uri == null) {
            if (copiedAt > 0) ink.pasteCopied(x, y) else toast(R.string.paste_nothing, long = true)
            return
        }
        io.execute {
            val image = runCatching { decodeImage(uri) }.getOrNull()
            handler.post {
                if (canvas == null) return@post
                if (image == null) toast(R.string.paste_failed) else placePicture(image, android.graphics.PointF(x, y))
            }
        }
    }

    /** [bytes] as a picture, scaled down by halves until its longer side is at most [PASTE_MAX_PX]. */
    private fun decodeBytes(bytes: ByteArray): android.graphics.Bitmap? {
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > PASTE_MAX_PX) sample *= 2
        val options = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
        return android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }

    /** Reads an image, scaled down by halves until its longer side is at most [PASTE_MAX_PX]. */
    private fun decodeImage(uri: android.net.Uri): android.graphics.Bitmap? {
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > PASTE_MAX_PX) sample *= 2
        val options = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
        return contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, options) }
    }

    // endregion

    /** Straight to "Pupils" from the cursor badge: writing again if the screen was in use. */
    private fun pupilsNow() {
        if (paused) togglePause()
        if (prefs.fingerMode != FingerMode.WRITE) togglePupils()
    }

    /** Finger moves the ink ↔ finger writes too (several pupils at once). */
    private fun togglePupils() {
        val next = if (prefs.fingerMode == FingerMode.APPS) FingerMode.WRITE else FingerMode.APPS
        prefs.fingerMode = next
        canvas?.fingersWrite = next == FingerMode.WRITE
        refresh()
        toast(if (next == FingerMode.WRITE) R.string.mode_write else R.string.mode_select)
        if (next == FingerMode.APPS && !external) remindRelay()
    }

    /**
     * Writing ↔ using the screen (the apps or the PC), the same on every source: while in use the
     * ink window takes no touch at all, so the finger scrolls natively and nothing lags.
     */
    private fun togglePause() {
        bringInkBack()
        textEditor?.finish(commit = true)
        // Using the screen means seeing it: the whiteboard closes first (already going to the cursor).
        if (!paused && whiteboard) {
            pausedBeforeWhiteboard = false
            toggleWhiteboard()
        }
        paused = !paused
        if (paused) {
            closeRing()
            closeColors()
        }
        applyCanvasWindow()
        applyReservation()
        refresh()
        toast(modeLabel())
    }

    private fun modeLabel() = when {
        paused && external -> R.string.mode_use_pc
        paused -> R.string.mode_use_apps
        prefs.fingerMode == FingerMode.WRITE -> R.string.mode_write
        external -> R.string.mode_write_pc
        else -> R.string.mode_write_apps
    }

    private fun applyCanvasWindow() {
        val ink = canvas ?: return
        ink.annotating = !paused
        ink.fingersWrite = prefs.fingerMode == FingerMode.WRITE
        // Using the screen, the ruler and the protractor would only be in the way: they hide, and
        // come back where they were when writing again.
        ink.toolsHidden = paused
        val touchable = !paused && !relaying && !panelCropping
        val flags = if (touchable) CANVAS_FLAGS else CANVAS_FLAGS or WLP.FLAG_NOT_TOUCHABLE
        // Android 12+ only lets touches pass through another app's overlay if it is ≤ 80% opaque.
        val alpha = if (paused) PASS_THROUGH_ALPHA else 1f
        if (flags == canvasParams.flags && alpha == canvasParams.alpha) return
        canvasParams.flags = flags
        canvasParams.alpha = alpha
        wm.updateViewLayout(ink, canvasParams)
    }

    /**
     * On the PC the board must already be reserved when the pen lands, so it is reserved for as
     * long as we are writing; pausing ("using the PC") gives every touch back to the PC.
     */
    private fun applyReservation() {
        if (external && !paused && !asideForWindows) panel?.setArea(PanelTouch.AREA_INK, screenRect) else panel?.clearArea(PanelTouch.AREA_INK)
    }

    /**
     * Replays a finger tap on the app underneath: the ink window stops catching touches for a
     * moment, the relay service taps, and the window catches touches again.
     */
    private fun relayTap(x: Float, y: Float) {
        // On the PC there is no app under the ink to tap (that is what "using the PC" is for).
        if (external) return
        val relay = TouchRelayService.instance
        if (relay == null) {
            remindRelay()
            return
        }
        val ink = canvas ?: return
        val origin = IntArray(2).also { ink.getLocationOnScreen(it) }
        relaying = true
        applyCanvasWindow()
        // Never stay untouchable: if the gesture's callback is lost (the service died), give up.
        handler.postDelayed(endRelay, RELAY_TIMEOUT_MS)
        handler.postDelayed({
            relay.tap(x + origin[0], y + origin[1]) {
                handler.removeCallbacks(endRelay)
                handler.postDelayed(endRelay, RELAY_SETTLE_MS)
            }
        }, RELAY_SETTLE_MS)
    }

    /** Replays a finger drag (a scroll) on the app underneath, the same way as [relayTap]. */
    private fun relayDrag(xs: FloatArray, ys: FloatArray, durationMs: Long) {
        if (external) return
        val relay = TouchRelayService.instance
        if (relay == null) {
            remindRelay()
            return
        }
        val ink = canvas ?: return
        val origin = IntArray(2).also { ink.getLocationOnScreen(it) }
        for (k in xs.indices) {
            xs[k] += origin[0]
            ys[k] += origin[1]
        }
        relaying = true
        applyCanvasWindow()
        handler.postDelayed(endRelay, RELAY_TIMEOUT_MS + durationMs)
        handler.postDelayed({
            relay.drag(xs, ys, durationMs) {
                handler.removeCallbacks(endRelay)
                handler.postDelayed(endRelay, RELAY_SETTLE_MS)
            }
        }, RELAY_SETTLE_MS)
    }

    private val endRelay = Runnable {
        relaying = false
        applyCanvasWindow()
    }

    /**
     * Explains that a feature needs Marcar Pro's accessibility service, with a button to the
     * switch. Settings must then be usable with the finger, so the layer goes to "using the screen".
     */
    private fun askForRelay(crop: Boolean) {
        val blocked = RelaySetup.blocked(this)
        val message = getString(if (crop) R.string.relay_why_crop else R.string.relay_why_apps) + "\n\n" +
            getString(if (blocked) R.string.relay_how_restricted else R.string.relay_how)
        showPrompt(getString(R.string.relay_title), message, getString(if (blocked) R.string.relay_open_app_info else R.string.relay_open)) {
            // Once it's on, writing comes back by itself.
            TouchRelayService.onConnected = {
                TouchRelayService.onConnected = null
                if (paused) togglePause()
                toast(R.string.relay_ready, long = true)
            }
            RelaySetup.open(this, blocked)
        }
    }

    // Asked once per run of the layer: at the next start (the panel switched on) it asks again.
    private var askedForUpdates = false

    // The version already offered in this run ("Later" means: not again until the next start).
    private var offeredVersion: String? = null

    /**
     * A new version is downloaded while the board is in use: a card offers it now or later. Later,
     * it still goes in by itself after a long pause or at the next start.
     */
    private fun offerUpdate(version: String) {
        if (canvas == null || offeredVersion == version || cropping || prompt != null || setupView != null) return
        if (!packageManager.canRequestPackageInstalls()) {
            askToAllowUpdates()
            return
        }
        offeredVersion = version
        showPrompt(
            getString(R.string.update_offer_title, version),
            getString(R.string.update_offer_message),
            getString(R.string.update_offer_now),
            no = getString(R.string.update_offer_later),
        ) { installUpdate() }
    }

    /** An update is waiting but the panel doesn't let Marcar Pro install it: a card asks, once. */
    private fun askToAllowUpdates() {
        if (askedForUpdates || canvas == null) return
        askedForUpdates = true
        showPrompt(getString(R.string.update_ready), getString(R.string.update_allow), getString(R.string.relay_open)) {
            runCatching { startActivity(updater.permissionScreen()) }
        }
    }

    /**
     * A card with a message and two buttons, in the layer's own window. "Yes" first puts the layer
     * on "using the screen", as what it opens (Settings) must be usable with the finger.
     */
    private fun showPrompt(title: String, message: String, yes: String, no: String = getString(R.string.relay_later), onYes: () -> Unit) {
        if (prompt != null) return
        val view = PromptView(this, title, message, yes = yes, no = no) { accepted ->
            closePrompt()
            if (accepted) {
                if (!paused) togglePause()
                onYes()
            }
        }
        prompt = view
        val params = WLP(WLP.MATCH_PARENT, WLP.MATCH_PARENT, WLP.TYPE_APPLICATION_OVERLAY, CANVAS_FLAGS, PixelFormat.TRANSLUCENT)
        params.title = "Marcar Pro prompt"
        wm.addView(view, params)
        if (external) panel?.setArea(PanelTouch.AREA_INK, screenRect)
    }

    private fun closePrompt() {
        prompt?.let { runCatching { wm.removeView(it) } }
        prompt = null
        applyReservation()
    }

    private fun remindRelay() {
        if (TouchRelayService.instance != null || relayHintShown) return
        relayHintShown = true
        askForRelay(crop = false)
    }

    // endregion

    // region Setup

    private var setupView: SetupView? = null

    // While the teacher is in Settings for one item, the card waits and comes back once it's done.
    private var setupWaitFor: (() -> Boolean)? = null
    private var setupWaitUntil = 0L
    private val setupWait = object : Runnable {
        override fun run() {
            val check = setupWaitFor ?: return
            when {
                check() -> {
                    setupWaitFor = null
                    showSetup(evenIfReady = true)
                }
                SystemClock.uptimeMillis() < setupWaitUntil -> handler.postDelayed(this, SETUP_POLL_MS)
                else -> setupWaitFor = null
            }
        }
    }

    /** Everything the layer can use, with its state and the screen that turns it on. */
    private fun setupItems(): List<Setup.Item> {
        val list = ArrayList<Setup.Item>()
        // Always granted by now (without it there is no layer to show this card), listed so the
        // teacher sees everything the app uses.
        list += Setup.Item(getString(R.string.setup_overlay), getString(R.string.setup_overlay_why), done = true, optional = false) {}
        val blocked = RelaySetup.blocked(this)
        list += Setup.Item(
            getString(R.string.setup_relay),
            getString(if (blocked) R.string.setup_relay_why_restricted else R.string.setup_relay_why),
            done = TouchRelayService.instance != null,
            optional = false,
        ) { openForSetup({ TouchRelayService.instance != null }) { RelaySetup.open(this, blocked) } }
        if (panelCrop.available) {
            list += Setup.Item(
                getString(R.string.setup_images),
                getString(R.string.setup_images_why),
                done = panelCrop.canRead,
                optional = false,
            ) { openForSetup({ panelCrop.canRead }) { askForImages() } }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                list += Setup.Item(
                    getString(R.string.setup_files),
                    getString(R.string.setup_files_why),
                    done = android.os.Environment.isExternalStorageManager(),
                    optional = true,
                ) {
                    openForSetup({ android.os.Environment.isExternalStorageManager() }) {
                        startActivity(
                            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, android.net.Uri.parse("package:$packageName"))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                }
            }
        }
        val notifications = { androidx.core.app.NotificationManagerCompat.from(this).areNotificationsEnabled() }
        list += Setup.Item(
            getString(R.string.setup_notifications),
            getString(R.string.setup_notifications_why),
            done = notifications(),
            optional = true,
        ) {
            openForSetup(notifications) {
                startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        }
        if (runCatching { packageManager.getPackageInfo(SmartInk.SMART_INK, 0) }.isSuccess) {
            // SMART's own annotation pops up over the apps: no app can pause it, its settings
            // (Settings › SMART › Annotation) can't be opened by another app and can't be read
            // by accessibility, so the teacher is taken there. Opened once = done.
            val smart = getSharedPreferences("marcar_smart", MODE_PRIVATE)
            list += Setup.Item(
                getString(R.string.setup_smart_ink),
                getString(R.string.setup_smart_ink_why),
                // Not optional: the card comes back (from the icon) until it has been opened once.
                done = smart.getBoolean("ink_settings_opened", false),
                optional = false,
                button = getString(R.string.smart_ink_go),
            ) {
                closeSetup()
                smart.edit().putBoolean("ink_settings_opened", true).apply()
                openSmartInk()
            }
        }
        prefs.windowsPairedId?.let {
            list += Setup.Item(
                getString(R.string.setup_windows, prefs.windowsPairedName ?: "PC"),
                getString(R.string.setup_windows_why),
                done = true,
                optional = true,
                button = getString(R.string.windows_forget),
            ) { forgetWindows() }
        }
        list += Setup.Item(
            getString(R.string.setup_updates),
            getString(R.string.setup_updates_why),
            done = packageManager.canRequestPackageInstalls(),
            optional = false,
        ) { openForSetup({ packageManager.canRequestPackageInstalls() }) { startActivity(updater.permissionScreen()) } }
        return list
    }

    /**
     * Shows the setup card: when the app is opened from its icon with something still missing
     * (or, with [evenIfReady], to show the last tick after coming back from Settings).
     */
    private fun showSetup(evenIfReady: Boolean = false) {
        if (canvas == null || cropping) return
        if (!evenIfReady && setupItems().all { it.done || it.optional }) return
        setupView?.let {
            it.refresh()
            return
        }
        closePrompt()
        // Settings will open over the ink: the ink must let touches through meanwhile.
        if (!paused) togglePause()
        val view = SetupView(this, ::setupItems) { closeSetup() }
        setupView = view
        val params = WLP(WLP.MATCH_PARENT, WLP.MATCH_PARENT, WLP.TYPE_APPLICATION_OVERLAY, CANVAS_FLAGS, PixelFormat.TRANSLUCENT)
        params.title = "Marcar Pro setup"
        wm.addView(view, params)
        if (external) panel?.setArea(PanelTouch.AREA_INK, screenRect)
    }

    private fun refreshSetup() = setupView?.refresh()

    private fun closeSetup() {
        setupView?.let { runCatching { wm.removeView(it) } }
        setupView = null
        applyReservation()
    }

    /** The card steps aside for Settings ([open]) and comes back once [done] is true. */
    private fun openForSetup(done: () -> Boolean, open: () -> Unit) {
        closeSetup()
        runCatching(open)
        setupWaitFor = done
        setupWaitUntil = SystemClock.uptimeMillis() + SETUP_WAIT_MS
        handler.removeCallbacks(setupWait)
        handler.postDelayed(setupWait, SETUP_POLL_MS)
    }

    // endregion

    // region Actions

    private fun undo() {
        val ink = canvas ?: return
        toast(if (ink.undo()) R.string.undo_done else R.string.nothing_to_undo)
    }

    private fun clearAll() {
        textEditor?.finish(commit = true)
        val ink = canvas ?: return
        if (!ink.clearAll()) {
            toast(R.string.nothing_to_clear)
            return
        }
        // A whole board gone with one hold: for a few seconds it comes back with one tap.
        val cleared = pageKey
        toast(getString(R.string.board_cleared), action = getString(R.string.undo)) {
            if (pageKey == cleared) canvas?.undo()
        }
    }

    private fun applyInk() {
        val ink = canvas ?: return
        ink.inkColor = prefs.colorFor(ink.tool)
        ink.inkSize = dp(Presets.SIZES_DP[prefs.sizeFor(inkTarget())])
        ink.eraserSize = dp(Presets.ERASER_DP[prefs.eraserIndex])
        refresh()
    }

    /**
     * The orb takes the active tool's colour from the ring, a little deeper so its white icon
     * reads well (the highlighter's orange needs more).
     */
    private fun orbTint(tool: Tool): Int {
        val tint = ringItems.flatMap { listOf(it) + it.children }.firstOrNull { it.tool == tool }?.tint ?: return OrbStyle.TEAL
        return androidx.core.graphics.ColorUtils.blendARGB(tint, android.graphics.Color.BLACK, if (tool == Tool.HIGHLIGHTER) 0.18f else 0.05f)
    }

    /** Brings every floating control in line with the current state. */
    private fun refresh() {
        val ink = canvas ?: return
        orbit?.let { o ->
            val (icon, label) = when (ink.tool) {
                Tool.PEN -> R.drawable.ic_pen to R.string.tool_pen
                Tool.HIGHLIGHTER -> R.drawable.ic_highlighter to R.string.tool_highlighter
                Tool.ERASER -> R.drawable.ic_eraser to R.string.tool_eraser
                Tool.MAGIC -> R.drawable.ic_magic to R.string.tool_magic
                Tool.SHAPE -> R.drawable.ic_shape to R.string.tool_shape
            }
            orbButton?.apply {
                setIcon(icon, "${getString(label)} · ${getString(modeLabel())}")
                inkColor = if (ink.tool == Tool.MAGIC) Presets.MAGIC_COLOR else prefs.colorFor(ink.tool)
                sizeLevel = prefs.sizeFor(inkTarget())
                using = paused
                pupilsBadge = !paused && (whiteboard || prefs.fingerMode == FingerMode.WRITE)
                pupilsOn = prefs.fingerMode == FingerMode.WRITE
                tint = orbTint(ink.tool)
            }
            o.setActive(ink.tool, ink.inkHidden, prefs.fingerMode == FingerMode.WRITE, ink.protractorShown, ink.rulerShown, ink.compassShown, ink.numberLineShown)
            o.away = if (whiteboard && !paused) setOf(RingToggle.PUPILS.name) else emptySet()
        }
        updateQuick()
        quiet.sync()
    }

    /** The orb is drawn paler already in use of the screen: it goes down less, to end as faint. */
    private fun quietViews(): List<Pair<View, Float>> = buildList {
        orbButton?.let { add(it to if (paused) QuietControls.FAINT / OrbButton.USING_ALPHA else QuietControls.FAINT) }
        trashFloater?.let { add(it.view to QuietControls.FAINT) }
        whiteFloater?.let { add(it.view to QuietControls.FAINT) }
        for (q in quickFloaters) add(q.view to QuietControls.FAINT)
    }

    private fun quietHeld(): Boolean =
        whiteboard || (!paused && prefs.fingerMode == FingerMode.WRITE) || locked || cropping || panelCropping ||
            orbDragging || paletteShown || orbit?.isOpen == true || colorRing?.isOpen == true ||
            textEditor?.isOpen == true || canvas?.working == true

    // region Screen lock

    /**
     * Nothing answers to touch but the padlock (held [LOCK_HOLD_MS]): for tracing on a sheet of
     * paper held to the screen, or so that small children can't touch what is on it. What is under
     * keeps playing (video, music, the PC with its mouse), and the screen doesn't sleep meanwhile.
     */
    private fun lockScreen() {
        val shield = lockShield ?: return
        val f = lockFloater ?: return
        if (locked) return
        locked = true
        hideTimerCard()
        hideShare()
        hideBoards()
        showControls(false)
        shieldTouches = 0
        val sp = shield.layoutParams as WLP
        sp.flags = sp.flags and WLP.FLAG_NOT_TOUCHABLE.inv()
        shield.visibility = View.VISIBLE
        runCatching { wm.updateViewLayout(shield, sp) }
        f.params.flags = f.params.flags and WLP.FLAG_NOT_TOUCHABLE.inv()
        f.view.visibility = View.VISIBLE
        runCatching { wm.updateViewLayout(f.view, f.params) }
        val screen = wm.screenSize()
        panel?.setArea(PanelTouch.AREA_LOCK, Rect(0, 0, screen.x, screen.y))
        toast(R.string.lock_on, long = true)
    }

    private fun unlockScreen() {
        val shield = lockShield ?: return
        val f = lockFloater ?: return
        if (!locked) return
        locked = false
        (f.view as? TrashView)?.hold(false, 0)
        val sp = shield.layoutParams as WLP
        sp.flags = sp.flags or WLP.FLAG_NOT_TOUCHABLE
        // GONE, not just transparent: Android 12+ blocks touches through another app's visible window.
        shield.visibility = View.GONE
        runCatching { wm.updateViewLayout(shield, sp) }
        f.params.flags = f.params.flags or WLP.FLAG_NOT_TOUCHABLE
        f.view.visibility = View.GONE
        runCatching { wm.updateViewLayout(f.view, f.params) }
        panel?.clearArea(PanelTouch.AREA_LOCK)
        // Over SMART's own whiteboard the controls stay aside, as they were before the lock.
        showControls(!asideApplied)
        toast(R.string.lock_off)
    }

    // endregion

    // region Quick colours

    private val quickFloaters = ArrayList<Floater>()
    private var orbDragging = false
    private var controlsHidden = false

    // The orb is in the left half of the screen: it shows its mirror image.
    private var orbMirrored = false
    private var screenWidth = 0

    /**
     * The quick colours sit in a small arc beside the orb, towards the middle of the screen, only
     * while writing and with nothing else open. While the orb is dragged, the orb draws them itself.
     */
    private fun updateQuick() {
        val f = orbFloater ?: return
        val wanted = !paused && !controlsHidden && !cropping &&
            orbit?.isOpen != true && colorRing?.isOpen != true
        val show = wanted && !orbDragging
        val colors = prefs.quickColors
        val current = prefs.colorFor(inkTarget())
        val active = colors.indexOf(current)
        orbButton?.setGhosts(if (wanted && orbDragging) colors.toIntArray() else null, active)
        val d = dp(QUICK_DISTANCE_DP)
        val angles = if (orbMirrored) OrbStyle.QUICK_ANGLES_RIGHT else OrbStyle.QUICK_ANGLES_LEFT
        var popped = 0
        quickFloaters.forEachIndexed { i, q ->
            val v = q.view as QuickColorView
            if (show && i < colors.size) {
                v.color = colors[i]
                v.active = i == active
                val a = Math.toRadians(angles[i])
                q.moveTo(f.cx + (kotlin.math.cos(a) * d).toInt(), f.cy + (kotlin.math.sin(a) * d).toInt())
                reserve(PanelTouch.AREA_QUICK + i, q)
                // Coming back: they pop out one after another.
                if (!quickShown[i]) v.pop(popped++ * QUICK_POP_STAGGER_MS)
                quickShown[i] = true
            } else {
                // Off screen, not GONE: see Floater.park.
                q.park()
                quickShown[i] = false
                panel?.clearArea(PanelTouch.AREA_QUICK + i)
            }
        }
    }

    // Which quick colours are on screen (the others are parked).
    private val quickShown = BooleanArray(3)

    // The quick colour being changed (its second tap opened the colours), or -1.
    private var editingQuick = -1
    private var quickToPalette = false

    /**
     * A tap takes that colour (it stays where it is: the three are fixed). A second tap on the
     * colour in use opens the colours around the orb to keep a different one there.
     */
    private fun onQuickColor(i: Int) {
        textEditor?.finish(commit = true)
        val color = prefs.quickColors.getOrNull(i) ?: return
        lastActivity = SystemClock.uptimeMillis()
        hidePalette()
        toInkTool()
        if (prefs.colorFor(inkTarget()) == color) {
            editingQuick = i
            openColors()
            toast(R.string.quick_edit_hint)
            return
        }
        prefs.setColorFor(inkTarget(), color)
        applyInk()
        orbButton?.pulse()
    }

    /**
     * A colour chosen while changing a quick colour is kept there too. From the colour card the
     * teacher may try several: the last one stays, and the change ends when the card closes.
     */
    private fun keepQuick(color: Int, done: Boolean = true) {
        if (editingQuick < 0) return
        prefs.setQuickColor(editingQuick, color)
        if (done) editingQuick = -1
    }

    // endregion

    private fun toast(res: Int, long: Boolean = false) = toast(getString(res), long)

    /** A short message in our own pill (Android's toasts are hidden when notifications are off). */
    private fun toast(message: String, long: Boolean = false, action: String? = null, onAction: (() -> Unit)? = null) {
        val view = hintView ?: HintView(this).also { v ->
            hintView = v
            val params = WLP(
                WLP.WRAP_CONTENT, WLP.WRAP_CONTENT, WLP.TYPE_APPLICATION_OVERLAY,
                WLP.FLAG_NOT_TOUCHABLE or WLP.FLAG_NOT_FOCUSABLE or WLP.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = dpi(72f)
                title = "Marcar Pro hint"
            }
            wm.addView(v, params)
            // With an action the pill takes touches (and the panel routes them to it) while it shows.
            v.onActionShown = { on ->
                params.flags = if (on) params.flags and WLP.FLAG_NOT_TOUCHABLE.inv() else params.flags or WLP.FLAG_NOT_TOUCHABLE
                runCatching { wm.updateViewLayout(v, params) }
                if (on) v.post { reserveHint(v) } else panel?.clearArea(PanelTouch.AREA_HINT)
            }
            v.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> if (v.isClickable) reserveHint(v) }
        }
        view.show(message, long, action, onAction)
    }

    private fun reserveHint(v: View) {
        val at = IntArray(2)
        v.getLocationOnScreen(at)
        panel?.setArea(PanelTouch.AREA_HINT, Rect(at[0], at[1], at[0] + v.width, at[1] + v.height))
    }

    // endregion

    /**
     * A context tied to the screen, for the ink view: a service's own context has no display, and
     * what reads it (motion prediction) would fail on recent Android.
     */
    private fun windowContext(): android.content.Context =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val display = getSystemService(android.hardware.display.DisplayManager::class.java)
                .getDisplay(android.view.Display.DEFAULT_DISPLAY)
            createDisplayContext(display).createWindowContext(WLP.TYPE_APPLICATION_OVERLAY, null)
        } else {
            this
        }

    private fun Floater.attach(p: Point) = attach(p.x, p.y)

    /** Keeps touches on a floating control from also reaching the PC underneath. */
    private fun reserve(id: Int, f: Floater) {
        if (asideForWindows) return
        panel?.setArea(id, f.bounds())
    }

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.notification_channel), NotificationManager.IMPORTANCE_LOW)
                .apply { setShowBadge(false) },
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, OverlayService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_marcar)
            .setColor(OrbStyle.TEAL)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(open)
            .addAction(R.drawable.ic_close, getString(R.string.action_stop), stop)
            .build()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
    }
}
