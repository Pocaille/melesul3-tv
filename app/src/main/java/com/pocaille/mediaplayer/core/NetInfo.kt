package com.pocaille.mediaplayer.core

import java.net.Inet4Address
import java.net.NetworkInterface

/** Network facts shown in logs now, in the remote menu later (T7). */
object NetInfo {
    /** First IPv4 address that is not loopback (Wi-Fi or Ethernet), or null. */
    fun ipv4(): String? = try {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address }?.hostAddress
    } catch (e: Exception) {
        null
    }
}
