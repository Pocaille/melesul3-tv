package com.pocaille.mediaplayer.admin

import android.app.Activity
import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import com.pocaille.mediaplayer.core.Log

/**
 * Device owner side of the lock-down (PLAN.md 13.2, task T16). Does nothing unless scripts/lockdown.sh made
 * the app the device owner (`dpm set-device-owner`). Then, at every start and on `lockdown.sh`:
 *  - lock task allowed for this package only, with no system feature (no Home, Recents, notifications,
 *    status bar, power menu): Home and Recents do nothing, a long Power press shows nothing;
 *  - the HOME alias is the persistent preferred launcher (more reliable than set-home-activity);
 *  - no keyguard, no status bar, screen kept on while plugged in.
 * `release` undoes all of it and gives up the device owner role (scripts/unlock.sh).
 */
object DeviceOwner {
    private const val TAG = "DeviceOwner"
    const val HOME_ALIAS = "com.pocaille.mediaplayer.Home"

    private fun dpm(c: Context) = c.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
    private fun admin(c: Context) = ComponentName(c, AdminReceiver::class.java)

    fun isOwner(c: Context): Boolean = try { dpm(c).isDeviceOwnerApp(c.packageName) } catch (e: Exception) { false }

    /** Idempotent. Returns a status line (also the result data of the adb broadcast). */
    fun apply(c: Context): String {
        if (!isOwner(c)) return "not-device-owner"
        val d = dpm(c); val a = admin(c)
        c.packageManager.setComponentEnabledSetting(ComponentName(c.packageName, HOME_ALIAS),
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
        d.setLockTaskPackages(a, arrayOf(c.packageName))
        if (Build.VERSION.SDK_INT >= 28) d.setLockTaskFeatures(a, DevicePolicyManager.LOCK_TASK_FEATURE_NONE)
        d.clearPackagePersistentPreferredActivities(a, c.packageName)
        d.addPersistentPreferredActivity(a, homeFilter(), ComponentName(c.packageName, HOME_ALIAS))
        if (Build.VERSION.SDK_INT >= 23) {
            d.setKeyguardDisabled(a, true)
            d.setStatusBarDisabled(a, true)
        }
        d.setGlobalSetting(a, Settings.Global.STAY_ON_WHILE_PLUGGED_IN, "7")
        return status(c)
    }

    /** Back to a normal app: no lock task, no preferred HOME, keyguard and status bar back, owner role given up. */
    @Suppress("DEPRECATION")
    fun release(c: Context): String {
        if (!isOwner(c)) return "not-device-owner"
        val d = dpm(c); val a = admin(c)
        d.clearPackagePersistentPreferredActivities(a, c.packageName)
        d.setLockTaskPackages(a, arrayOf())   // also ends the current lock task
        if (Build.VERSION.SDK_INT >= 23) {
            d.setKeyguardDisabled(a, false)
            d.setStatusBarDisabled(a, false)
        }
        d.clearDeviceOwnerApp(c.packageName)
        Log.i(TAG, "device owner released")
        return status(c)
    }

    /** Enters lock task when allowed and not in it yet (also done by lockTaskMode=if_whitelisted at launch). */
    fun enterLockTask(a: Activity) {
        if (Build.VERSION.SDK_INT < 23 || !isOwner(a)) return
        try {
            val am = a.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            if (dpm(a).isLockTaskPermitted(a.packageName) && am.lockTaskModeState == ActivityManager.LOCK_TASK_MODE_NONE) a.startLockTask()
        } catch (e: Exception) {
            Log.w(TAG, "startLockTask failed: ${e.javaClass.simpleName}")
        }
    }

    fun status(c: Context): String {
        val owner = isOwner(c)
        val mode = if (Build.VERSION.SDK_INT >= 23)
            when ((c.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).lockTaskModeState) {
                ActivityManager.LOCK_TASK_MODE_LOCKED -> "locked"; ActivityManager.LOCK_TASK_MODE_PINNED -> "pinned"; else -> "none"
            } else "unknown"
        val permitted = owner && Build.VERSION.SDK_INT >= 23 && dpm(c).isLockTaskPermitted(c.packageName)
        val home = c.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
            ?.activityInfo?.let { "${it.packageName}/${it.name}" } ?: "none"
        return "owner=$owner lockTaskPermitted=$permitted lockTask=$mode home=$home"
    }

    private fun homeFilter() = IntentFilter(Intent.ACTION_MAIN).apply {
        addCategory(Intent.CATEGORY_HOME); addCategory(Intent.CATEGORY_DEFAULT)
    }
}
