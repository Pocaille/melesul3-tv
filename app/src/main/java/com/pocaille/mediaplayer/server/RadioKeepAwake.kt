package com.pocaille.mediaplayer.server

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/**
 * Keeps the Wi-Fi chip of the box awake while somebody uses the panel. Measured on the HK1 Max: after
 * about 0.3 s without traffic the chip sleeps (power save) and the next request waits for a beacon, 100 ms
 * on average and up to 380 ms, on every poll (2 s apart) and every click. A high performance WifiLock
 * changes nothing on this Android 9. So for HOLD_MS after each request, one 1-byte datagram goes to the
 * client (discard port) every PERIOD_MS: requests then come back in 20 to 40 ms. Once the panel is closed,
 * nothing is sent, except on a locked box (T16): `idleTarget` (the gateway) then gets one datagram every
 * IDLE_PERIOD_MS for good, so the chip never falls into power save (`iw ... power_save off` needs root).
 * One daemon thread, normal priority (a background thread sleeps up to 40 ms too long).
 */
class RadioKeepAwake(private val uptimeMs: () -> Long, private val idleTarget: () -> InetAddress? = { null }) {
    private val lock = Object()
    @Volatile private var target: InetAddress? = null
    @Volatile private var until = 0L
    private var started = false

    /** Any thread: a client just talked to the server. */
    fun touch(client: InetAddress?) {
        if (client == null || client.isLoopbackAddress) return
        target = client
        until = uptimeMs() + HOLD_MS
        synchronized(lock) { lock.notifyAll() }
    }

    @Synchronized fun start() {
        if (started) return
        started = true
        Thread({ run() }, "mp-wifi-awake").apply { isDaemon = true }.start()
    }

    private fun run() {
        val payload = ByteArray(1)
        var socket: DatagramSocket? = null
        while (true) {
            try {
                val client = target?.takeIf { uptimeMs() < until }
                val to = client ?: idleTarget()
                if (to == null) {
                    synchronized(lock) { if (target == null || uptimeMs() >= until) lock.wait(IDLE_CHECK_MS) }
                    continue
                }
                val s = socket ?: DatagramSocket().also { socket = it }
                s.send(DatagramPacket(payload, payload.size, to, DISCARD_PORT))
                Thread.sleep(if (client != null) PERIOD_MS else IDLE_PERIOD_MS)
            } catch (e: InterruptedException) {
                return
            } catch (e: Exception) {
                // No route, Wi-Fi gone: forget the socket, try again at the next request.
                try { socket?.close() } catch (_: Exception) { }
                socket = null; until = 0L
            }
        }
    }

    companion object {
        const val HOLD_MS = 10_000L
        const val PERIOD_MS = 100L
        /** Locked box: below the 0.3 s after which the chip sleeps. */
        const val IDLE_PERIOD_MS = 200L
        /** No client and no idle target: look again (the box may get locked or find its gateway). */
        const val IDLE_CHECK_MS = 10_000L
        const val DISCARD_PORT = 9
    }
}
