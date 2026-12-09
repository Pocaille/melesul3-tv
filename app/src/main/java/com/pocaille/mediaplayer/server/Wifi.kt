package com.pocaille.mediaplayer.server

import android.content.Context
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import com.pocaille.mediaplayer.core.NetInfo

/** Android keeps credentials. Never serializes WifiConfiguration or logs request arguments. */
@Suppress("DEPRECATION")
class Wifi(context: Context) {
    private val manager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager

    fun current(): Map<String, Any?> = try {
        val info = manager.connectionInfo
        mapOf("networkId" to info?.networkId, "ssid" to unquote(info?.ssid), "ip" to NetInfo.ipv4())
    } catch (_: SecurityException) { mapOf("networkId" to null, "ssid" to null, "ip" to NetInfo.ipv4()) }

    @Synchronized fun request(method: String, args: Map<*, *>): Map<String, Any?> = try {
        when (method) {
            "GET" -> scan()
            "POST" -> add(args)
            "DELETE" -> forget(args)
            else -> throw HttpError(405, "Method not allowed")
        }
    } catch (_: SecurityException) { throw HttpError(403, "Wi-Fi permission is unavailable") }

    private fun scan(): Map<String, Any?> {
        var savedStatus = "available"
        val saved = try {
            manager.configuredNetworks.orEmpty().map { c ->
                mapOf("networkId" to c.networkId, "ssid" to unquote(c.SSID),
                    "security" to when {
                        c.allowedKeyManagement.get(WifiConfiguration.KeyMgmt.WPA_PSK) -> "WPA2"
                        c.wepKeys?.any { !it.isNullOrEmpty() } == true -> "WEP"
                        c.allowedKeyManagement.get(WifiConfiguration.KeyMgmt.NONE) -> "open"
                        else -> "enterprise"
                    })
            }
        } catch (_: SecurityException) { savedStatus = "permission-denied"; emptyList() }
        var scanStatus = "requested"
        val requested = try { manager.startScan() } catch (_: SecurityException) { scanStatus = "permission-denied"; false }
        if (!requested && scanStatus != "permission-denied") scanStatus = "not-started"
        val visible = try {
            manager.scanResults.orEmpty().map { r -> mapOf("ssid" to r.SSID, "bssid" to r.BSSID, "levelDbm" to r.level,
                "frequencyMhz" to r.frequency, "capabilities" to r.capabilities, "timestampUs" to r.timestamp) }
        } catch (_: SecurityException) { scanStatus = "permission-denied"; emptyList() }
        return mapOf("current" to current(), "saved" to saved, "savedStatus" to savedStatus, "visible" to visible,
            "scanStatus" to scanStatus, "scanRequested" to requested, "visibleIsCached" to true)
    }

    private fun add(args: Map<*, *>): Map<String, Any?> {
        val ssid = args["ssid"] as? String ?: throw HttpError(400, "ssid is required")
        if (ssid.toByteArray().size !in 1..32 || ssid.any { it.code < 32 || it.code == 127 }) throw HttpError(400, "Invalid SSID")
        val security = args["security"] as? String ?: "WPA2"
        if (security !in listOf("WPA2", "open")) throw HttpError(400, "Use WPA2 or open security")
        val password = args["password"] as? String ?: ""
        if (security == "WPA2" && !(password.length in 8..63 && password.all { it.code in 32..126 }) && !password.matches(Regex("[a-fA-F0-9]{64}")))
            throw HttpError(400, "WPA2 requires 8-63 ASCII characters or 64 hexadecimal digits")
        if (args.containsKey("connect") && args["connect"] !is Boolean) throw HttpError(400, "connect must be a boolean")
        // addNetwork must not silently replace an existing or the current configuration.
        if (manager.configuredNetworks.orEmpty().any { unquote(it.SSID) == ssid } || current()["ssid"] == ssid)
            throw HttpError(409, "Network is already saved; no configuration changed")
        val config = WifiConfiguration().apply {
            SSID = quote(ssid)
            if (security == "open") allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE)
            else {
                allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA_PSK)
                preSharedKey = if (password.length == 64) password else quote(password)
            }
        }
        val id = manager.addNetwork(config)
        if (id < 0) throw HttpError(503, "Android refused to add the network")
        val saved = manager.saveConfiguration()
        val connect = args["connect"] == true
        // Enable without disabling the other saved networks. A forced switch is only by explicit request.
        val enabled = manager.enableNetwork(id, connect)
        val reconnect = if (connect && enabled) manager.reconnect() else false
        return mapOf("networkId" to id, "ssid" to ssid, "security" to security, "saved" to saved, "enabled" to enabled,
            "connectRequested" to connect, "reconnectAccepted" to reconnect)
    }

    private fun forget(args: Map<*, *>): Map<String, Any?> {
        val n = args["networkId"] as? Number ?: throw HttpError(400, "networkId is required")
        val id = n.toInt()
        if (id < 0 || n.toDouble() != id.toDouble()) throw HttpError(400, "Invalid networkId")
        if (current()["networkId"] == id) throw HttpError(409, "The current network cannot be forgotten")
        if (manager.configuredNetworks.orEmpty().none { it.networkId == id }) throw HttpError(404, "Saved network not found")
        if (!manager.removeNetwork(id)) throw HttpError(503, "Android refused to forget the network")
        return mapOf("forgotten" to true, "networkId" to id, "saved" to manager.saveConfiguration())
    }

    private fun quote(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    private fun unquote(s: String?): String? = s?.removeSurrounding("\"")?.takeUnless { it == "<unknown ssid>" || it.isEmpty() }
}
