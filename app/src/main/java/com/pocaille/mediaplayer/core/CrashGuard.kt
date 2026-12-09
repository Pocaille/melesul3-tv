package com.pocaille.mediaplayer.core

import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Anti boot-loop guard (PLAN.md 4.6). The app is the launcher: a crash at start would loop forever.
 *
 * A crash counts as "early" if it happens less than `windowMs` after the process started. After `limit`
 * early crashes in a row, the next launches of this boot are in safe mode (built-in shader only).
 * A launch that lives `windowMs` resets the count (markStable). A new boot resets everything.
 *
 * Time is the time since boot (elapsedRealtime), never the date: the box starts in 2018 until the
 * network sets the clock (PLAN.md 12). `bootId` changes at every boot ("" if unknown: then a record
 * newer than the current uptime proves a reboot).
 *
 * A GPU driver (native) crash kills the process without reaching the Java handler: each launch is written as
 * "open" until it is stable; a launch that finds the previous one still open (same boot, same APK, no
 * Java crash recorded, no clean exit) counts it as one more early crash ("silent death", T8b). An APK
 * update (install, deploy) is not a crash.
 *
 * State (one small file, internal storage): "boot <id>", "crashes <n>", "last <ms since boot>",
 * "open <launch ms since boot, 0 = none>", "apk <install stamp>".
 * Journal: logs/crash.log (human readable, rotated at 256 KB).
 */
class CrashGuard(
    private val stateFile: File,
    private val crashLog: File,
    private val now: () -> Long,
    private val bootId: String,
    private val windowMs: Long = 60_000,
    val limit: Int = 3,
    private val wallClock: () -> Long = System::currentTimeMillis,
    /** Install stamp of the APK (lastUpdateTime): a launch after an install is not a silent death. */
    private val apk: String = "",
) {
    private data class State(val boot: String, val crashes: Int, val last: Long, val open: Long = 0L, val apk: String = "")

    /** Process start, in ms since boot. */
    val launchAt: Long = now()

    @Volatile
    var safeMode = false
        private set

    /** Reads the state at launch and decides the mode. Call once, off the UI thread. */
    fun onLaunch(): Boolean {
        val s = readState()
        var n = if (s != null && s.apk != apk) 0 else currentCount()   // new APK: fresh start
        if (s != null && sameBoot(s) && s.open in 1..launchAt && s.apk == apk) {
            n += 1
            journal("SILENT DEATH: the launch at ${fmtSec(s.open)} ended without a Java crash and before " +
                "${windowMs / 1000} s (GPU driver or native crash, or killed): early crash $n/$limit" +
                (if (n >= limit) "; this launch is in SAFE MODE" else ""))
            Log.w(TAG, "previous launch died silently ($n/$limit)")
        }
        writeState(State(bootId, n, now(), open = launchAt, apk = apk))
        safeMode = n >= limit
        if (safeMode) {
            journal("SAFE MODE launch: $n crashes within ${windowMs / 1000} s of launch in a row; " +
                "built-in default shader only until the next boot (or debug_clear_crashes).")
            Log.w(TAG, "safe mode: $n early crashes")
        } else if (n > 0) {
            Log.i(TAG, "$n early crash(es) before this launch")
        }
        return safeMode
    }

    /** Called from the uncaught exception handler. Returns the number of early crashes in a row. */
    fun onCrash(thread: String, e: Throwable): Int {
        val t = now()
        val early = t - launchAt < windowMs
        val n = when {
            early -> currentCount() + 1
            safeMode -> currentCount() // safe mode lasts until the next boot
            else -> 0
        }
        writeState(State(bootId, n, t, open = 0L, apk = apk))   // counted here, not again as a silent death
        val sw = StringWriter()
        e.printStackTrace(PrintWriter(sw))
        journal("CRASH thread=$thread, ${fmtSec(t - launchAt)} after launch, " +
            (if (early) "early crash $n/$limit" else "late crash (not counted)") +
            (if (early && n >= limit && !safeMode) "; next launch in SAFE MODE" else "") + "\n" + sw.toString().trimEnd())
        return n
    }

    /** The launch lived `windowMs`: the start is sound, forget the early crashes (not in safe mode). */
    fun markStable() {
        if (safeMode) { writeState(State(bootId, currentCount(), now(), open = 0L, apk = apk)); return }
        if (currentCount() > 0) Log.i(TAG, "launch stable for ${windowMs / 1000} s, crash count reset")
        writeState(State(bootId, 0, now(), open = 0L, apk = apk))
    }

    /** Deliberate exit (API restart): the next launch must not count this one as a silent death. */
    fun cleanExit() = writeState(State(bootId, currentCount(), now(), open = 0L, apk = apk))

    /** Debug action: back to normal mode at the next launch. */
    fun clear() {
        writeState(State(bootId, 0, now(), open = 0L, apk = apk))
        journal("crash count cleared (debug action)")
    }

    /** Early crashes in a row recorded during this boot. */
    fun currentCount(): Int {
        val s = readState() ?: return 0
        return if (sameBoot(s)) s.crashes else 0
    }

    private fun sameBoot(s: State) =
        (if (bootId.isNotEmpty() && s.boot.isNotEmpty()) s.boot == bootId else true) && s.last <= now()

    private fun readState(): State? = try {
        if (!stateFile.isFile) null
        else {
            val m = stateFile.readLines().mapNotNull { l -> l.split(' ', limit = 2).takeIf { it.size == 2 } }
                .associate { it[0] to it[1].trim() }
            State(m["boot"] ?: "", m["crashes"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0, m["last"]?.toLongOrNull() ?: 0L,
                m["open"]?.toLongOrNull() ?: 0L, m["apk"] ?: "")
        }
    } catch (e: Exception) {
        null
    }

    private fun writeState(s: State) {
        try {
            stateFile.parentFile?.mkdirs()
            val tmp = File(stateFile.path + ".tmp")
            tmp.writeText("boot ${s.boot}\ncrashes ${s.crashes}\nlast ${s.last}\nopen ${s.open}\napk ${s.apk}\n")
            if (!tmp.renameTo(stateFile)) stateFile.writeText(tmp.readText())
        } catch (e: Exception) {
            Log.e(TAG, "cannot write $stateFile", e)
        }
    }

    /** One entry in logs/crash.log; never throws (the storage may be missing). */
    fun journal(msg: String) {
        try {
            crashLog.parentFile?.mkdirs()
            if (crashLog.length() > MAX_LOG_BYTES) crashLog.renameTo(File(crashLog.path + ".1"))
            val wall = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(wallClock()))
            crashLog.appendText("=== uptime ${fmtSec(now())} | boot $bootId | clock $wall (may be wrong before network sync)\n$msg\n")
        } catch (e: Exception) {
            Log.e(TAG, "cannot write $crashLog", e)
        }
    }

    private fun fmtSec(ms: Long) = String.format(Locale.US, "%.1f s", ms / 1000.0)

    companion object {
        private const val TAG = "CrashGuard"
        const val MAX_LOG_BYTES = 256 * 1024L
    }
}
