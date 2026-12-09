package com.pocaille.mediaplayer.admin

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.VolumeProvider
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.wifi.WifiManager
import android.os.PowerManager
import android.os.SystemClock
import com.pocaille.mediaplayer.core.Log
import java.net.InetAddress
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Runtime part of the lock-down (task T16), active only while the app is the device owner:
 *  - Power: Android handles the key before any app. Measured on the HK1 Max: the screen goes off and, with no
 *    partial wake lock, the box suspends at once (Wi-Fi and ADB gone until the remote wakes it, P6537).
 *    A partial wake lock is held for good, and the screen is turned back on as soon as it goes off.
 *  - Firmware key-mouse mode (P6454): the mouse key of the remote sets `sys.KeyMouse.mKeyMouseState` to on, and OK
 *    no longer reaches the app. The property is writable by the app (measured): it is put back to off.
 *  - Wi-Fi power save (P6453): `iw ... set power_save off` needs root, so the chip is kept awake by traffic
 *    instead: RadioKeepAwake sends to the gateway (`keepAwakeTarget`) when no panel client is there.
 */
class Kiosk(private val ctx: Context) {
    private val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
    private val worker = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "mp-kiosk").apply { isDaemon = true } }
    private val keyMouse = KeyMouseGuard(::readProp) { v -> exec("setprop", KeyMouseGuard.PROP, v) }
    private var cpu: PowerManager.WakeLock? = null
    private var poll: ScheduledFuture<*>? = null
    private var receiverOn = false
    private var session: MediaSession? = null
    @Volatile var active = false
        private set
    @Volatile private var gateway: InetAddress? = null
    @Volatile private var gatewayAt = 0L

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            Log.w(TAG, "screen off (Power or sleep key): turning it back on")
            wakeScreen()
        }
    }

    /** Main thread. Idempotent; does nothing if the app is not the device owner. */
    @SuppressLint("WakelockTimeout")
    fun start() {
        if (active || !DeviceOwner.isOwner(ctx)) return
        active = true
        cpu = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mp:kiosk-cpu").apply { setReferenceCounted(false); acquire() }
        ctx.registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF)); receiverOn = true
        if (!pm.isInteractive) wakeScreen()
        // Volume / mute keys: Android handles them before any app. An active media session with a FIXED volume
        // takes them instead, so nothing changes and no volume panel shows (the volume is the app's own setting).
        try {
            session = MediaSession(ctx, "mp-kiosk-volume").apply {
                setPlaybackToRemote(object : VolumeProvider(VOLUME_CONTROL_FIXED, 100, 50) {})
                setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 0, 1f).build())
                isActive = true
            }
        } catch (e: Exception) { Log.w(TAG, "volume guard failed: $e") }
        // Key-mouse mode: put back to off ONCE at start only. Resetting it while on (every 100 ms before 2026-11-11) leaves
        // the firmware pointer drawn for good (rbox KeyMouseInputMapper::fadePointer is empty): the mouse key now
        // toggles it like the firmware intends (press again to leave), and our window's pointer icon is TYPE_NULL.
        worker.execute { keyMouse.check() }
        Log.i(TAG, "kiosk guards on (power, key-mouse mode, Wi-Fi keep-awake)")
    }

    /** Main thread (unlock). */
    fun stop() {
        if (!active) return
        active = false
        poll?.cancel(false); poll = null
        if (receiverOn) { ctx.unregisterReceiver(screenOff); receiverOn = false }
        cpu?.release(); cpu = null
        try { session?.release() } catch (e: Exception) { }
        session = null
        Log.i(TAG, "kiosk guards off")
    }

    /** RadioKeepAwake target when no panel client is there: the gateway, only while locked (cached 10 s). */
    fun keepAwakeTarget(): InetAddress? {
        if (!active) return null
        val now = SystemClock.uptimeMillis()
        if (now - gatewayAt > GATEWAY_REFRESH_MS) {
            gatewayAt = now
            gateway = try {
                @Suppress("DEPRECATION")
                val g = (ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).dhcpInfo?.gateway ?: 0
                if (g == 0) null else InetAddress.getByAddress(byteArrayOf(g.toByte(), (g shr 8).toByte(), (g shr 16).toByte(), (g shr 24).toByte()))
            } catch (e: Exception) { null }
        }
        return gateway
    }

    @Suppress("DEPRECATION")
    private fun wakeScreen() {
        pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
            "mp:kiosk-wake").acquire(WAKE_HOLD_MS)
    }

    private fun readProp(name: String): String? = try {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, name) as String
    } catch (e: Exception) { null }

    private fun exec(vararg cmd: String) {
        try {
            val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
            p.inputStream.use { it.readBytes() }
            if (p.waitFor() != 0) Log.w(TAG, "${cmd.joinToString(" ")} failed (${p.exitValue()})")
        } catch (e: Exception) {
            Log.w(TAG, "${cmd[0]} failed: ${e.javaClass.simpleName}")
        }
    }

    companion object {
        private const val TAG = "Kiosk"
        const val KEY_MOUSE_POLL_MS = 100L
        const val WAKE_HOLD_MS = 3_000L
        const val GATEWAY_REFRESH_MS = 10_000L
    }
}

/** Puts the firmware key-mouse mode back to off (P6454). Pure: read and write are given. */
class KeyMouseGuard(private val read: (String) -> String?, private val write: (String) -> Unit) {
    var resets = 0
        private set

    /** Returns true when the mode was on and has been switched off. */
    fun check(): Boolean {
        if (read(PROP) != "on") return false
        write("off")
        resets++
        Log.w("Kiosk", "firmware key-mouse mode was on: set back to off ($resets)")
        return true
    }

    companion object { const val PROP = "sys.KeyMouse.mKeyMouseState" }
}
