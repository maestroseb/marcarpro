package com.maestroseb.marcarpro

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.SystemClock
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface

/**
 * Hears the Windows Marcar Pro that runs on the panel's PC (OPS). It announces itself with a tiny
 * UDP broadcast every 2.5 s: `MARCARPRO1|<id>|<computer name>|on` (and `off` when it closes). While
 * the PC's pupils mode is on, a 5th field follows: `...|on|pupils` (then Android relays the touches);
 * while it has no panel yet and shows its [code] on the screen, `...|on|new`.
 * Android cannot see the PC's picture, so this is how it knows it should step aside.
 *
 * School networks often drop the PC's broadcasts on their way to the Wi-Fi, so while the PC is the
 * source we also greet it (`MARCARPRO1|hello|<paired id or ->`) by broadcast, by multicast and at its
 * last address; a PC that hears the greeting answers straight to us from then on.
 *
 * One thread blocks in `receive` (1 s timeout so it can stop): no polling, no wake-ups of its
 * own. What is heard is handed to the main thread, where [heard] lives; call [isActive] and
 * [recent] from there only.
 */
internal class WindowsBeacon(
    context: Context,
    private val handler: Handler,
    /** Main thread: a packet arrived (the state may have changed). */
    private val onChange: () -> Unit,
) {
    class Packet(val id: String, val name: String, val on: Boolean, val pupils: Boolean = false, val fresh: Boolean = false)

    class Seen(val name: String, val at: Long, val on: Boolean, val pupils: Boolean, val fresh: Boolean, val addr: InetAddress?)

    private val app = context.applicationContext
    private val heard = HashMap<String, Seen>()

    @Volatile private var running = false
    private var socket: DatagramSocket? = null
    private var thread: Thread? = null
    private var lock: WifiManager.MulticastLock? = null

    /** Main thread. */
    fun start() {
        if (running) return
        running = true
        // Some Wi-Fi chips drop broadcasts unless asked; on Ethernet (the usual panel) it is harmless.
        lock = runCatching {
            app.getSystemService(WifiManager::class.java)?.createMulticastLock("marcarpro-beacon")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()
        thread = Thread(::listen, "windows-beacon").apply {
            isDaemon = true
            start()
        }
    }

    private class Seek(val connected: Boolean, val pairedId: String?, val known: String?)

    @Volatile private var seeking: Seek? = null

    /** Main thread: greet the PC while it is the source ([on]); seldom once it is heard ([connected]). */
    fun seek(on: Boolean, connected: Boolean, pairedId: String?, known: String?) {
        seeking = if (on) Seek(connected, pairedId, known) else null
    }

    private fun greet(sock: DatagramSocket, s: Seek) {
        val to = LinkedHashSet<InetAddress>()
        runCatching { s.known?.let { to.add(InetAddress.getByName(it)) } }
        if (!s.connected) {
            runCatching { to.add(InetAddress.getByName("255.255.255.255")) }
            runCatching {
                for (net in NetworkInterface.getNetworkInterfaces()) {
                    if (net.isUp && !net.isLoopback) net.interfaceAddresses.forEach { a -> a.broadcast?.let(to::add) }
                }
            }
            runCatching { to.add(InetAddress.getByName(GROUP)) }
        }
        to.forEach { hello(sock, s, it) }
    }

    private fun hello(sock: DatagramSocket, s: Seek, to: InetAddress) {
        val msg = "MARCARPRO1|hello|${s.pairedId ?: "-"}".toByteArray(Charsets.ISO_8859_1)
        runCatching { sock.send(DatagramPacket(msg, msg.size, to, PORT)) }
    }

    /** Main thread. */
    fun stop() {
        running = false
        runCatching { socket?.close() } // wakes the blocked receive
        runCatching { lock?.takeIf { it.isHeld }?.release() }
        lock = null
        thread = null
    }

    private fun listen() {
        val sock = runCatching {
            MulticastSocket(null).apply {
                reuseAddress = true
                broadcast = true
                soTimeout = RECEIVE_TIMEOUT_MS
                bind(InetSocketAddress(PORT))
            }
        }.onFailure { android.util.Log.w("MarcarBeacon", "cannot listen on $PORT: $it") }.getOrNull() ?: return // port taken or no network: nothing to listen to
        android.util.Log.i("MarcarBeacon", "listening on $PORT")
        socket = sock
        if (!running) {
            sock.close()
            return
        }
        @Suppress("DEPRECATION")
        runCatching { sock.joinGroup(InetAddress.getByName(GROUP)) }
        var logged = 0
        var nextGreet = 0L
        var greets = 0
        var pairedWas: String? = null
        val answered = HashMap<InetAddress, Long>()
        val buf = ByteArray(MAX_BYTES + 1)
        val dgram = DatagramPacket(buf, buf.size)
        while (running) {
            val s = seeking
            val t = SystemClock.elapsedRealtime()
            if (s != null && s.pairedId != pairedWas) nextGreet = 0L // just paired (or told to forget): it must know now
            pairedWas = s?.pairedId
            if (s == null) {
                nextGreet = 0L
                greets = 0
            } else if (t >= nextGreet) {
                greet(sock, s)
                greets++
                nextGreet = t + if (s.connected) GREET_KEEP_MS else if (greets < 12) GREET_MS else GREET_SLOW_MS
            }
            try {
                dgram.length = buf.size
                sock.receive(dgram)
                val text = String(dgram.data, 0, dgram.length, Charsets.ISO_8859_1)
                val p = parse(text)
                if (logged < 20 && !text.startsWith("MARCARPRO1|hello|")) {
                    logged++
                    android.util.Log.i("MarcarBeacon", "heard from ${dgram.address?.hostAddress}: ${if (p == null) "(not ours) " + text.take(40) else text}")
                }
                p ?: continue
                val at = SystemClock.elapsedRealtime()
                val from = dgram.address
                // Our PC (or any, while we have none) spoke: tell it where we are, so it talks to us directly.
                if (s != null && from != null && (s.pairedId == null || s.pairedId == p.id) &&
                    at - (answered[from] ?: -GREET_KEEP_MS) >= GREET_KEEP_MS
                ) {
                    if (answered.size > MAX_KNOWN) answered.clear()
                    answered[from] = at
                    hello(sock, s, from)
                }
                handler.post { if (running) hear(p, at, from) }
            } catch (_: java.net.SocketTimeoutException) {
                // just the chance to look at `running`
            } catch (_: Exception) {
                if (running) runCatching { Thread.sleep(RECEIVE_TIMEOUT_MS.toLong()) } // never spin on an error
            }
        }
        runCatching { sock.close() }
    }

    private fun hear(p: Packet, at: Long, from: InetAddress?) {
        heard[p.id] = Seen(p.name, at, p.on, p.pupils, p.fresh, from)
        // A handful of PCs at most; forget the long silent ones.
        if (heard.size > MAX_KNOWN) heard.entries.removeAll { at - it.value.at > FORGET_MS }
        onChange()
    }

    /** True when [id] has said `on` within [ACTIVE_MS] and has not said `off` since. */
    fun isActive(id: String, now: Long): Boolean = heard[id]?.let { it.on && now - it.at <= ACTIVE_MS } == true

    /** True when [id] is active (see [isActive]) and its last packet said its pupils mode is on. */
    fun isPupils(id: String, now: Long): Boolean =
        heard[id]?.let { it.on && it.pupils && now - it.at <= ACTIVE_MS } == true

    /** Where the last packet of [id] came from (the PC's own address, for the touch relay). */
    fun addressOf(id: String): InetAddress? = heard[id]?.addr

    /** Name of [id] if heard, else null. */
    fun nameOf(id: String): String? = heard[id]?.name

    /** Ids of PCs showing their [code] within [within] ms, most recently heard first, with their names. */
    fun recent(now: Long, within: Long = PAIR_WINDOW_MS): List<Pair<String, String>> =
        heard.entries.filter { it.value.on && it.value.fresh && now - it.value.at <= within }
            .sortedByDescending { it.value.at }
            .map { it.key to it.value.name }

    companion object {
        /** Shared with the Windows app (native/marcar/src/beacon.rs). */
        const val PORT = 47811
        private const val GROUP = "239.77.80.49"
        private const val GREET_MS = 5000L
        private const val GREET_KEEP_MS = 15_000L
        private const val GREET_SLOW_MS = 30_000L
        const val ACTIVE_MS = 7000L
        const val PAIR_WINDOW_MS = 8000L
        private const val RECEIVE_TIMEOUT_MS = 1000
        private const val MAX_BYTES = 200
        private const val MAX_KNOWN = 32
        private const val FORGET_MS = 60_000L

        /**
         * The three-digit number the PC [id] shows until it has a panel (same sum in beacon.rs): the
         * schools' PCs are clones with the same name, so this is what tells one classroom from another.
         */
        fun code(id: String): String =
            (java.lang.Long.remainderUnsigned(java.lang.Long.parseUnsignedLong(id, 16), 900L) + 100L).toString()

        /** Only exact `MARCARPRO1|<16 hex>|<name>|on/off` packets; anything else is null. */
        fun parse(text: String?): Packet? {
            if (text == null || text.length > MAX_BYTES) return null
            val parts = text.split('|')
            if ((parts.size != 4 && parts.size != 5) || parts[0] != "MARCARPRO1") return null
            val id = parts[1]
            if (id.length != 16 || !id.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
            val name = parts[2]
            if (name.isEmpty() || name.length > 40 || name.any { it < ' ' || it > '~' }) return null
            val on = when (parts[3]) {
                "on" -> true
                "off" -> false
                else -> return null
            }
            // The optional 5th field is only ever `pupils` or `new`, and only while on.
            val extra = parts.getOrNull(4)
            if (extra != null && (!on || (extra != "pupils" && extra != "new"))) return null
            return Packet(id.lowercase(), name, on, pupils = extra == "pupils", fresh = extra == "new")
        }
    }
}
