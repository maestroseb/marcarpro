package com.maestroseb.marcarpro

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.net.wifi.WifiManager
import android.os.Build
import android.view.Gravity
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * "Pupils" mode of the PC's Windows Marcar Pro. The panel's infrared frame gives Android every finger
 * and fist separately (with its contact size), but gives the PC only a merged summary. So while the
 * PC is in pupils mode, Android catches the touches (a transparent full-screen window; the caller
 * reserves the screen through [PanelTouch]) and relays them to the PC over UDP, which draws them.
 *
 * Datagram (ASCII), port [PORT], to the PC's own address (taken from its beacon):
 * `MPTOUCH1|<windows id>|<seq>|` + contacts `id,kind,act,x,y;` where kind = `w` write | `e` erase,
 * act = `d` down | `m` move | `u` up and x,y are 0..1 of the screen with 5 decimals. A bare
 * `MPTOUCH1|<id>|<seq>|` is a keep-alive, sent when nothing else went out for [KEEP_ALIVE_MS].
 *
 * The main thread only formats a few bytes into a pooled buffer; a background thread sends.
 */
internal class PupilsRelay(
    context: Context,
    private val wm: WindowManager,
    private val screenW: Int,
    private val screenH: Int,
) {
    private class Buf {
        val bytes = ByteArray(MAX_BODY + 64)
        var len = 0
    }

    private val app = context.applicationContext
    private val free = ArrayBlockingQueue<Buf>(POOL)
    private val queue = ArrayBlockingQueue<Buf>(QUEUE)

    @Volatile private var running = false
    @Volatile private var target: InetAddress? = null
    private var windowsId = ""
    private var view: View? = null
    private var sender: Thread? = null
    private var locks: List<WifiManager.WifiLock> = emptyList()

    // Main thread only: what each pointer id was classified as when it went down (0 none, 1 write, 2 erase).
    private val kinds = IntArray(MAX_POINTERS)
    private var cur: Buf? = null
    private var irDeviceId = Int.MIN_VALUE
    private var irDevice = false
    private val invW = 1f / screenW.coerceAtLeast(1)
    private val invH = 1f / screenH.coerceAtLeast(1)

    val isRunning: Boolean get() = running

    /** Main thread. Adds the (invisible) touch catcher and starts sending. */
    @SuppressLint("ClickableViewAccessibility")
    fun start(address: InetAddress, id: String) {
        if (running) {
            target = address
            return
        }
        target = address
        windowsId = id
        kinds.fill(0)
        running = true
        val catcher = object : View(app) {
            override fun onTouchEvent(e: MotionEvent): Boolean {
                handle(e)
                return true
            }
        }.apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSPARENT,
        ).apply { gravity = Gravity.TOP or Gravity.START; title = "Marcar Pro relay" }
        if (runCatching { wm.addView(catcher, lp) }.isSuccess) view = catcher
        holdWifi()
        sender = Thread(::send, "pupils-relay").apply {
            isDaemon = true
            start()
        }
    }

    /** The Wi-Fi's power saving delivers in bursts (lines that jump): off while the pupils write. */
    @Suppress("DEPRECATION")
    private fun holdWifi() {
        val wifi = app.getSystemService(WifiManager::class.java) ?: return
        val modes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            listOf(WifiManager.WIFI_MODE_FULL_HIGH_PERF, WifiManager.WIFI_MODE_FULL_LOW_LATENCY)
        } else {
            listOf(WifiManager.WIFI_MODE_FULL_HIGH_PERF)
        }
        locks = modes.mapNotNull { mode ->
            runCatching {
                wifi.createWifiLock(mode, "marcarpro-relay-$mode").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }.getOrNull()
        }
    }

    /** Main thread: the PC may change address (DHCP); the next datagrams go to the new one. */
    fun retarget(address: InetAddress) {
        target = address
    }

    /** Main thread. Removes the catcher and stops the sender; safe to call twice. */
    fun stop() {
        running = false
        locks.forEach { l -> runCatching { if (l.isHeld) l.release() } }
        locks = emptyList()
        view?.let { runCatching { wm.removeView(it) } }
        view = null
        runCatching { queue.offer(Buf()) } // wakes the sender at once
        sender = null
        cur = null
    }

    // region Touches (main thread)

    private fun handle(e: MotionEvent) {
        if (!running) return
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                // Each report as it comes, not gathered until the next screen frame.
                view?.requestUnbufferedDispatch(e)
                val i = e.actionIndex
                kinds[slot(e.getPointerId(i))] = classify(e, i)
                add(e, i, 'd', -1)
            }
            MotionEvent.ACTION_MOVE -> {
                // Historical samples first (oldest to newest) so the lines stay smooth.
                for (h in 0 until e.historySize) {
                    for (i in 0 until e.pointerCount) add(e, i, 'm', h)
                }
                for (i in 0 until e.pointerCount) {
                    val id = slot(e.getPointerId(i))
                    if (kinds[id] == 0) {
                        kinds[id] = classify(e, i)
                        add(e, i, 'd', -1)
                    } else {
                        add(e, i, 'm', -1)
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val i = e.actionIndex
                add(e, i, 'u', -1)
                kinds[slot(e.getPointerId(i))] = 0
            }
            MotionEvent.ACTION_CANCEL -> {
                for (i in 0 until e.pointerCount) {
                    add(e, i, 'u', -1)
                    kinds[slot(e.getPointerId(i))] = 0
                }
            }
            else -> return
        }
        flush()
    }

    private fun slot(id: Int) = id and (MAX_POINTERS - 1)

    /** Same rule as AnnotationView.classify with "several pupils" on: finger and pen write, fist/palm/eraser erase. */
    private fun classify(e: MotionEvent, i: Int): Int {
        when (e.getToolType(i)) {
            MotionEvent.TOOL_TYPE_ERASER -> return ERASE
            MotionEvent.TOOL_TYPE_STYLUS, MotionEvent.TOOL_TYPE_MOUSE -> {
                val side = e.buttonState and (MotionEvent.BUTTON_STYLUS_PRIMARY or MotionEvent.BUTTON_SECONDARY) != 0
                return if (side) ERASE else WRITE
            }
        }
        if (isIrDigitizer(e.deviceId) && e.getTouchMajor(i) >= IR_PALM_MIN) return ERASE
        return WRITE
    }

    private fun isIrDigitizer(deviceId: Int): Boolean {
        if (deviceId != irDeviceId) {
            irDeviceId = deviceId
            irDevice = InputDevice.getDevice(deviceId)?.name?.contains(IR_DIGITIZER, ignoreCase = true) == true
        }
        return irDevice
    }

    /** Appends one contact (the historical sample [h], or the current one when [h] < 0) to the datagram being built. */
    private fun add(e: MotionEvent, i: Int, act: Char, h: Int) {
        var b = cur ?: (free.poll() ?: Buf()).also { it.len = 0; cur = it }
        if (b.len > MAX_BODY) { // full: send it and start another, never one big fragmented datagram
            flush()
            b = (free.poll() ?: Buf()).also { it.len = 0; cur = it }
        }
        val x = if (h < 0) e.getX(i) else e.getHistoricalX(i, h)
        val y = if (h < 0) e.getY(i) else e.getHistoricalY(i, h)
        val id = e.getPointerId(i)
        val d = b.bytes
        var n = b.len
        if (id >= 10) d[n++] = ('0'.code + id / 10).toByte()
        d[n++] = ('0'.code + id % 10).toByte()
        d[n++] = ','.code.toByte()
        d[n++] = (if (kinds[slot(id)] == ERASE) 'e' else 'w').code.toByte()
        d[n++] = ','.code.toByte()
        d[n++] = act.code.toByte()
        d[n++] = ','.code.toByte()
        n = unit(d, n, x * invW)
        d[n++] = ','.code.toByte()
        n = unit(d, n, y * invH)
        d[n++] = ';'.code.toByte()
        b.len = n
    }

    /** Writes [v] clamped to 0..1 as `0.xxxxx` / `1.00000`, with no allocation. */
    private fun unit(d: ByteArray, at: Int, v: Float): Int {
        var q = (v * 100000f + 0.5f).toInt().coerceIn(0, 100000)
        var n = at
        d[n++] = if (q >= 100000) '1'.code.toByte() else '0'.code.toByte()
        d[n++] = '.'.code.toByte()
        q %= 100000
        var div = 10000
        while (div > 0) {
            d[n++] = ('0'.code + q / div % 10).toByte()
            div /= 10
        }
        return n
    }

    private fun flush() {
        val b = cur ?: return
        cur = null
        if (b.len == 0) {
            free.offer(b)
            return
        }
        if (!queue.offer(b)) { // the network is far behind: drop the oldest, keep the newest (ups matter most)
            queue.poll()?.let { it.len = 0; free.offer(it) }
            queue.offer(b)
        }
    }

    // endregion

    // region Sender thread

    private fun send() {
        val sock = try { DatagramSocket() } catch (_: Exception) { return }
        runCatching { sock.trafficClass = 0xB8 } // real-time traffic: Wi-Fi sends it ahead of the rest
        runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY) }
        val out = ByteArray(MAX_BODY + 128)
        var seq = 0
        try {
            while (running) {
                val b = queue.poll(KEEP_ALIVE_MS, TimeUnit.MILLISECONDS)
                if (!running) break
                val to = target ?: continue
                if (b != null && b.len == 0) continue // the wake-up of stop()
                seq++
                var n = 0
                n = put(out, n, "MPTOUCH1|")
                n = put(out, n, windowsId)
                out[n++] = '|'.code.toByte()
                n = put(out, n, seq.toString())
                out[n++] = '|'.code.toByte()
                if (b != null) {
                    System.arraycopy(b.bytes, 0, out, n, b.len)
                    n += b.len
                    b.len = 0
                    free.offer(b)
                }
                try {
                    sock.send(DatagramPacket(out, n, to, PORT))
                } catch (_: IOException) {
                    // no network for a moment: the next one tries again
                }
            }
        } finally {
            sock.close()
        }
    }

    private fun put(d: ByteArray, at: Int, s: String): Int {
        for (k in s.indices) d[at + k] = s[k].code.toByte()
        return at + s.length
    }

    // endregion

    companion object {
        /** Shared with the Windows app (native/marcar/src/relay.rs). */
        const val PORT = 47812
        const val KEEP_ALIVE_MS = 100L
        private const val MAX_BODY = 1200
        private const val MAX_POINTERS = 32
        private const val POOL = 16
        private const val QUEUE = 64
        // Same calibration as AnnotationView (private there): the IR frame's name and the fist's touch-major.
        private const val IR_DIGITIZER = "IRtouch"
        private const val IR_PALM_MIN = 15f
        private const val WRITE = 1
        private const val ERASE = 2
    }
}
