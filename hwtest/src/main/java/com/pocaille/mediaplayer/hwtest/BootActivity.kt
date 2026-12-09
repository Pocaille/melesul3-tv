package com.pocaille.mediaplayer.hwtest

import android.app.Activity
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.widget.TextView
import org.json.JSONObject
import java.io.File

/** Test 8: HOME candidate. Records how long after boot (kernel start) the first frame is drawn. */
class BootActivity : Activity() {
    private var logged = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val created = SystemClock.elapsedRealtime()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val tv = TextView(this).apply {
            text = "MP HWTEST - HOME test\nThis box booted straight into the test app."
            textSize = 40f; gravity = Gravity.CENTER
            setTextColor(0xFFFFFFFF.toInt()); setBackgroundColor(0xFF203060.toInt())
        }
        setContentView(tv)
        tv.viewTreeObserver.addOnDrawListener(object : ViewTreeObserver.OnDrawListener {
            override fun onDraw() {
                if (logged) return
                logged = true
                val drawn = SystemClock.elapsedRealtime()
                val j = JSONObject()
                    .put("wall", Out.now())
                    .put("elapsed_since_boot_at_create_ms", created)
                    .put("elapsed_since_boot_at_first_draw_ms", drawn)
                    .put("note", "elapsedRealtime counts from kernel start; bootloader time before it is not included")
                Thread {
                    Out.json("boot", j)
                    Out.append(File(Out.dir, "boot.log"), j.toString())
                }.start()
            }
        })
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean =
        if (keyCode == KeyEvent.KEYCODE_BACK) true else super.onKeyDown(keyCode, event)
}
