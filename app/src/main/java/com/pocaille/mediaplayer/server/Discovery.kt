package com.pocaille.mediaplayer.server

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import com.pocaille.mediaplayer.core.Log

/** Best effort DNS-SD. Android owns the host name; clients must retain the numeric address fallback. */
class Discovery(context: Context) {
    private val manager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val callback = object : NsdManager.RegistrationListener {
        override fun onServiceRegistered(info: NsdServiceInfo) { Log.i("Http", "mDNS HTTP service registered: ${info.serviceName}") }
        override fun onRegistrationFailed(info: NsdServiceInfo, code: Int) { Log.w("Http", "mDNS registration failed ($code); use the IP address") }
        override fun onServiceUnregistered(info: NsdServiceInfo) { }
        override fun onUnregistrationFailed(info: NsdServiceInfo, code: Int) { }
    }
    fun start() {
        try {
            val nsd = manager ?: return Log.w("Http", "mDNS unavailable; use the IP address")
            nsd.registerService(NsdServiceInfo().apply { serviceName = "melesul3"; serviceType = "_http._tcp."; port = 8080 }, NsdManager.PROTOCOL_DNS_SD, callback)
        } catch (_: Exception) { Log.w("Http", "mDNS unavailable; use the IP address") }
    }
    fun stop() { try { manager?.unregisterService(callback) } catch (_: Exception) { } }
}
