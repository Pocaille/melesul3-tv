package com.pocaille.mediaplayer.admin

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.pocaille.mediaplayer.App
import com.pocaille.mediaplayer.core.Log

/**
 * Lock-down commands from scripts/lockdown.sh and scripts/unlock.sh over ADB Wi-Fi:
 *   am broadcast -a com.pocaille.mediaplayer.ADMIN -p com.pocaille.mediaplayer --es cmd lock|unlock|status
 * The sender must hold android.permission.DUMP (manifest): the adb shell has it, other apps do not.
 * The status line comes back as the broadcast result data.
 */
class AdminCommandReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val app = c.applicationContext as App
        val line = try {
            when (val cmd = i.getStringExtra("cmd")) {
                "lock" -> DeviceOwner.apply(c).also { app.kiosk.start() }
                "unlock" -> { app.kiosk.stop(); DeviceOwner.release(c) }
                "status", null -> DeviceOwner.status(c) + " kiosk=${app.kiosk.active}"
                else -> "unknown-cmd $cmd"
            }
        } catch (e: Exception) {
            "error ${e.javaClass.simpleName}: ${e.message}"
        }
        Log.i("Admin", "${i.getStringExtra("cmd")}: $line")
        resultData = line
    }
}
