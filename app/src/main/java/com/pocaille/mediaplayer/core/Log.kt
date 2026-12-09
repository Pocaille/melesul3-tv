package com.pocaille.mediaplayer.core

/**
 * Logging usable from JVM unit tests: App plugs android.util.Log in at start,
 * tests keep the default (stdout).
 */
object Log {
    const val TAG = "MediaPlayer"

    @Volatile
    var sink: (level: Char, tag: String, msg: String, e: Throwable?) -> Unit = { level, tag, msg, e ->
        println("$level/$tag: $msg")
        e?.printStackTrace(System.out)
    }

    fun i(tag: String, msg: String) = sink('I', tag, msg, null)
    fun w(tag: String, msg: String, e: Throwable? = null) = sink('W', tag, msg, e)
    fun e(tag: String, msg: String, e: Throwable? = null) = sink('E', tag, msg, e)
}
