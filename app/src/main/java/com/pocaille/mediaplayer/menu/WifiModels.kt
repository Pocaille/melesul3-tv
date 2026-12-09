package com.pocaille.mediaplayer.menu

data class WifiNetwork(val ssid: String, val security: String, val id: Int? = null, val levelDbm: Int? = null) {
    val supported get() = security == "open" || security == "WPA2"
}
data class WifiSnapshot(val currentId: Int? = null, val currentSsid: String? = null, val ip: String? = null,
                        val saved: List<WifiNetwork> = emptyList(), val visible: List<WifiNetwork> = emptyList(),
                        val scanStatus: String = "Not scanned", val status: String = "", val scanRevision: Int = 0)

/** Connection completion is asynchronous; a different currently connected network is never success. */
class WifiAttempt(val id: Int, val ssid: String, private val startedMs: Long) {
    enum class Result(val label: String) { PENDING("Connecting…"), CONNECTED("Connected"), WRONG_PASSWORD("Wrong password"), TIMEOUT("Timeout") }
    fun result(currentId: Int?, currentSsid: String?, completed: Boolean, wrongPassword: Boolean, nowMs: Long): Result = when {
        wrongPassword -> Result.WRONG_PASSWORD
        currentId == id && currentSsid == ssid && completed -> Result.CONNECTED
        nowMs - startedMs >= TIMEOUT_MS -> Result.TIMEOUT
        else -> Result.PENDING
    }
    companion object { const val TIMEOUT_MS = 20_000L }
}
