package com.pocaille.mediaplayer.settings

import com.pocaille.mediaplayer.core.Log
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Single source of truth for the settings (PLAN.md 4.6).
 *
 * - Reading: settings.json, else settings.bak, else defaults; each field validated on its own (SettingsJson).
 * - Writing: on the `io` thread only, 500 ms after the first unsaved change (later changes ride along),
 *   atomically: settings.json.tmp is written and synced, then renamed over settings.json.
 *   Before that, the previous settings.json (if valid) is copied to settings.bak = last valid file.
 * - Listeners get (old, new) on the thread that made the change (the io thread for the first load).
 * loadOrDefaults() and flush() do file I/O: never call them on the UI thread.
 */
class SettingsStore(
    private val dir: File,
    private val io: ScheduledExecutorService,
    private val saveDelayMs: Long = 500,
) {
    enum class LoadResult { OK, FROM_BACKUP, DEFAULTS }

    val file = File(dir, "settings.json")
    val backup = File(dir, "settings.bak")
    private val tmp = File(dir, "settings.json.tmp")
    private val backupTmp = File(dir, "settings.bak.tmp")

    private val lock = Any()
    private val listeners = CopyOnWriteArrayList<(Settings, Settings) -> Unit>()
    private var pending: ScheduledFuture<*>? = null

    @Volatile
    var current: Settings = Defaults.settings
        private set

    fun addListener(l: (old: Settings, new: Settings) -> Unit) { listeners += l }
    fun removeListener(l: (old: Settings, new: Settings) -> Unit) { listeners -= l }

    fun loadOrDefaults(): LoadResult {
        val (loaded, result) = readValid(file)?.let { it to LoadResult.OK }
            ?: readValid(backup)?.let { it to LoadResult.FROM_BACKUP }
            ?: (Defaults.settings to LoadResult.DEFAULTS)
        Log.i(TAG, "settings: $result" + if (result == LoadResult.FROM_BACKUP) " (settings.json missing or unreadable)" else "")
        replace("load", loaded)
        // First start: write the defaults so the file can be edited by hand. A broken settings.json is
        // left as it is (it may be fixed by hand); the next change overwrites it.
        if (result == LoadResult.DEFAULTS && !file.exists() && !backup.exists()) synchronized(lock) { scheduleSave() }
        return result
    }

    /** Applies a change: validated and clamped, listeners notified, saved 500 ms later. */
    fun update(source: String, change: (Settings) -> Settings) {
        val old: Settings
        val new: Settings
        synchronized(lock) {
            old = current
            val decoded = SettingsJson.normalize(change(old))
            decoded.problems.forEach { Log.w(TAG, "$source: $it") }
            new = decoded.settings
            if (new == old) return
            current = new
            scheduleSave()
        }
        Log.i(TAG, "settings changed by $source")
        notify(old, new)
    }

    /** Writes now if a save is pending. Blocking. */
    fun flush() {
        val due = synchronized(lock) { pending?.cancel(false) == true }
        if (due) saveLatest()
    }

    private fun replace(source: String, new: Settings) {
        val old = synchronized(lock) { current.also { current = new } }
        if (old != new) notify(old, new)
        Log.i(TAG, "settings set by $source")
    }

    private fun notify(old: Settings, new: Settings) {
        for (l in listeners) {
            try { l(old, new) } catch (e: Exception) { Log.e(TAG, "settings listener failed", e) }
        }
    }

    private fun scheduleSave() {
        if (pending?.isDone == false) return
        pending = io.schedule({ saveLatest() }, saveDelayMs, TimeUnit.MILLISECONDS)
    }

    private fun saveLatest() {
        val s = synchronized(lock) { pending = null; current }
        try {
            write(s)
        } catch (e: Exception) {
            Log.e(TAG, "settings not saved", e)
        }
    }

    private fun write(s: Settings) {
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("cannot create $dir")
        writeSynced(tmp, SettingsJson.encode(s).toByteArray())
        val previous = readBytesIfValid(file)
        if (previous != null) {
            writeSynced(backupTmp, previous)
            if (!backupTmp.renameTo(backup)) throw IOException("cannot rename $backupTmp")
        }
        if (!tmp.renameTo(file)) throw IOException("cannot rename $tmp")
        Log.i(TAG, "settings saved")
    }

    private fun writeSynced(f: File, bytes: ByteArray) {
        FileOutputStream(f).use { it.write(bytes); it.fd.sync() }
    }

    private fun readBytesIfValid(f: File): ByteArray? = try {
        if (!f.isFile || f.length() > MAX_BYTES) null
        else f.readBytes().takeIf { SettingsJson.parse(String(it)) is Map<*, *> }
    } catch (e: Exception) {
        null
    }

    /** The settings of a file, or null if absent, empty, too big or not a JSON object. */
    private fun readValid(f: File): Settings? {
        if (!f.exists()) return null
        return try {
            if (f.length() > MAX_BYTES) throw IOException("bigger than $MAX_BYTES bytes")
            val decoded = SettingsJson.decode(f.readText())
            decoded.problems.forEach { Log.w(TAG, "${f.name}: $it") }
            decoded.settings
        } catch (e: Exception) {
            Log.w(TAG, "${f.name} rejected: ${e.message}")
            null
        }
    }

    companion object {
        private const val TAG = "Settings"
        const val MAX_BYTES = 256 * 1024L
    }
}
