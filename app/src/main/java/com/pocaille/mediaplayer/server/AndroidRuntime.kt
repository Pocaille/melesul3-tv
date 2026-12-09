package com.pocaille.mediaplayer.server

import com.pocaille.mediaplayer.App
import com.pocaille.mediaplayer.BuildConfig

class AndroidRuntime(private val app: App, private val wifi: Wifi, private val diagnostics: Diagnostics,
                     private val library: FileLibrary) : ApiRoutes.Runtime {
    @Volatile var network: Map<String, Any?> = emptyMap()
    override fun settingsRequested() {
        com.pocaille.mediaplayer.core.Log.i("Http", "HTTP settings request: uptimeMs=${android.os.SystemClock.uptimeMillis()}")
    }

    override fun state(): Map<String, Any?> = app.player.state + mapOf(
        "ip" to network["ip"], "wifi" to network["ssid"], "safeMode" to app.crashGuard.safeMode,
        "version" to BuildConfig.VERSION_NAME, "versionCode" to BuildConfig.VERSION_CODE,
        "httpPort" to 8080, "mdnsService" to "melesul3._http._tcp.local.")
    override fun stats() = app.player.stats
    override fun screenshot() = app.player.screenshot()
    override fun logs(tail: Int) = diagnostics.tail(tail)
    override fun wifi(method: String, args: Map<*, *>) = wifi.request(method, args).also { network = wifi.current() }
    override fun action(name: String, args: Map<*, *>): Map<String, Any?> {
        when (name) {
            "restart", "safe-mode-off" -> app.restartFromApi(name == "safe-mode-off")
            else -> {
                if (name == "reload") library.refresh()
                if (name == "identify") app.player.action(name, mapOf("address" to "http://${network["ip"] ?: "unavailable"}:8080"))
                else app.player.action(name, args)
            }
        }
        return if (name == "restart" || name == "safe-mode-off") mapOf("restart" to "app-only") else emptyMap()
    }
}
