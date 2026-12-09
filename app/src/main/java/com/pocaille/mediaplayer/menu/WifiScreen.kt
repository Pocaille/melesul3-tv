package com.pocaille.mediaplayer.menu

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.SupplicantState
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.pocaille.mediaplayer.server.HttpError
import com.pocaille.mediaplayer.server.Wifi
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Android 9 Wi-Fi adapter. Every WifiManager/NetInfo call runs on its own worker, never on UI.
 * Scan broadcasts fetch fresh results without requesting another scan (Android scan throttling).
 * Add/forget use the existing HTTP service implementation without making any HTTP request.
 * No credential is logged, copied into a snapshot, or sent to SettingsStore. */
@Suppress("DEPRECATION")
class WifiScreen(context: Context, private val wifi: Wifi, private val changed: (WifiSnapshot) -> Unit) {
    private val context = context.applicationContext
    private val ui = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "mp-menu-wifi").apply { isDaemon = true } }
    private val manager = this.context.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private var snapshot = WifiSnapshot()
    private var attempt: WifiAttempt? = null
    @Volatile private var live = true
    @Volatile private var watching = false
    private var registered = false
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            val wrong = intent.action == WifiManager.SUPPLICANT_STATE_CHANGED_ACTION &&
                intent.getIntExtra(WifiManager.EXTRA_SUPPLICANT_ERROR, -1) == WifiManager.ERROR_AUTHENTICATING
            val scan = intent.action == WifiManager.SCAN_RESULTS_AVAILABLE_ACTION
            val fresh = intent.getBooleanExtra(WifiManager.EXTRA_RESULTS_UPDATED, false)
            execute {
                if (scan) snapshot = snapshot.copy(visible = visible(), scanStatus = if (fresh) "Scan complete" else "Cached results (scan unavailable)")
                sample(wrong)
            }
        }
    }

    fun start() {
        if (registered) return
        context.registerReceiver(receiver, IntentFilter().apply {
            addAction(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)
            addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION)
            addAction(WifiManager.SUPPLICANT_STATE_CHANGED_ACTION)
        })
        registered = true
        worker.scheduleWithFixedDelay({ if (live && (watching || attempt != null)) safely { sample() } }, 0, 1, TimeUnit.SECONDS)
    }

    fun watch(on: Boolean) { watching = on; if (on) execute { sample() } }

    fun stop() {
        live = false; watching = false
        if (registered) { context.unregisterReceiver(receiver); registered = false }
        worker.shutdownNow()
        ui.removeCallbacksAndMessages(null)
    }

    fun refresh() = execute {
        val data = wifi.request("GET", emptyMap<String, Any>())
        snapshot = snapshot.copy(saved = saved(data), visible = visible(), scanRevision = snapshot.scanRevision + 1, scanStatus = when (data["scanStatus"]) {
            "requested" -> "Scanning… (cached results below)"
            "permission-denied" -> "Scan permission unavailable"
            else -> "Cached results (scan not started)"
        })
        if (data["savedStatus"] == "permission-denied") snapshot = snapshot.copy(status = "Saved networks permission unavailable")
        sample()
    }

    fun connect(network: WifiNetwork) = execute {
        if (attempt != null) return@execute
        val current = wifi.current()
        if (network.id == current["networkId"] && network.id != null) {
            snapshot = snapshot.copy(status = "Connected"); sample(); return@execute
        }
        val id = network.id ?: throw HttpError(400, "Save the network first")
        if (!manager.enableNetwork(id, true) || !manager.reconnect()) throw HttpError(503, "Connection request refused")
        attempt = WifiAttempt(id, network.ssid, SystemClock.uptimeMillis())
        snapshot = snapshot.copy(status = "Connecting…"); sample()
    }

    fun add(ssid: String, password: String, security: String, connect: Boolean) = execute {
        if (attempt != null) return@execute
        // The only closure containing the password ends after this operation. Never retain its args.
        val result = wifi.request("POST", mapOf("ssid" to ssid, "password" to password, "security" to security, "connect" to connect))
        val id = (result["networkId"] as Number).toInt()
        snapshot = snapshot.copy(saved = snapshot.saved + WifiNetwork(ssid, security, id),
            status = if (connect) "Connecting…" else "Saved (not connected)")
        if (connect) {
            if (result["enabled"] != true || result["reconnectAccepted"] != true) snapshot = snapshot.copy(status = "Saved; connection request refused")
            else attempt = WifiAttempt(id, ssid, SystemClock.uptimeMillis())
        }
        sample()
    }

    fun forget(network: WifiNetwork) = execute {
        val id = network.id ?: throw HttpError(400, "Saved network required")
        wifi.request("DELETE", mapOf("networkId" to id)) // Rechecks the live current ID immediately before removing.
        snapshot = snapshot.copy(saved = snapshot.saved.filter { it.id != id }, status = "Forgotten")
        sample()
    }

    private fun sample(wrongPassword: Boolean = false) {
        val current = wifi.current()
        val info = manager.connectionInfo
        snapshot = snapshot.copy(currentId = (current["networkId"] as? Number)?.toInt()?.takeIf { it >= 0 },
            currentSsid = current["ssid"] as? String, ip = current["ip"] as? String)
        attempt?.let {
            val targetError = wrongPassword && (info == null || info.networkId < 0 || info.networkId == it.id)
            val result = it.result(snapshot.currentId, snapshot.currentSsid, info?.supplicantState == SupplicantState.COMPLETED && info.ipAddress != 0,
                targetError, SystemClock.uptimeMillis())
            snapshot = snapshot.copy(status = result.label)
            if (result != WifiAttempt.Result.PENDING) attempt = null
        }
        publish()
    }

    private fun saved(data: Map<String, Any?>): List<WifiNetwork> = (data["saved"] as? List<*>)?.mapNotNull { item ->
        val m = item as? Map<*, *> ?: return@mapNotNull null
        val id = (m["networkId"] as? Number)?.toInt() ?: return@mapNotNull null
        val ssid = m["ssid"] as? String ?: return@mapNotNull null
        WifiNetwork(ssid, m["security"] as? String ?: "unsupported", id)
    }.orEmpty().sortedBy { it.ssid.lowercase() }

    private fun visible(): List<WifiNetwork> = manager.scanResults.orEmpty().filter { it.SSID.isNotEmpty() }.map { r ->
        val caps = r.capabilities.orEmpty()
        val security = when {
            "EAP" in caps || "WEP" in caps -> "unsupported"
            "PSK" in caps -> "WPA2"
            "SAE" in caps || "OWE" in caps -> "unsupported"
            else -> "open"
        }
        WifiNetwork(r.SSID, security, levelDbm = r.level)
    }.sortedByDescending { it.levelDbm }.distinctBy { it.ssid to it.security }

    private fun execute(block: () -> Unit) { if (live) worker.execute { if (live) safely(block) } }
    private fun safely(block: () -> Unit) {
        try { block() }
        catch (e: Exception) {
            // Known service errors contain no arguments; Android exception text might contain a secret.
            snapshot = snapshot.copy(status = when (e) {
                is HttpError -> e.message
                is SecurityException -> "Wi-Fi permission unavailable"
                else -> "Wi-Fi unavailable"
            })
            publish()
        }
    }
    private fun publish() { val value = snapshot; ui.post { if (live) changed(value) } }
}
