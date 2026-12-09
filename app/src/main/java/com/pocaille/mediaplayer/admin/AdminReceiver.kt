package com.pocaille.mediaplayer.admin

import android.app.admin.DeviceAdminReceiver

/** Admin component given to `dpm set-device-owner` by scripts/lockdown.sh (PLAN.md 13.2). No callback needed. */
class AdminReceiver : DeviceAdminReceiver()
