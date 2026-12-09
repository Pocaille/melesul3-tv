package com.pocaille.mediaplayer.hwtest

import android.util.Log
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Results go to /sdcard/MediaPlayer/hwtest/ ; scripts/hwtest.sh pulls them. */
object Out {
    const val TAG = "HwTest"
    val base = File("/sdcard/MediaPlayer")
    val dir = File(base, "hwtest")

    fun now(): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS", Locale.US).format(Date())

    /** Written to a temp file then renamed: the script polls for the final name. */
    fun json(name: String, j: JSONObject) {
        try {
            dir.mkdirs()
            val tmp = File(dir, "$name.json.tmp")
            tmp.writeText(j.toString(2))
            tmp.renameTo(File(dir, "$name.json"))
            Log.i(TAG, "wrote $name.json")
        } catch (e: Exception) {
            Log.e(TAG, "cannot write $name.json", e)
        }
    }

    fun append(file: File, line: String) {
        try {
            file.parentFile?.mkdirs()
            file.appendText(line + "\n")
        } catch (e: Exception) {
            Log.e(TAG, "cannot append to $file", e)
        }
    }
}
