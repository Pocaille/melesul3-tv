package com.pocaille.mediaplayer

import android.app.AlarmManager
import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings as AndroidSettings
import com.pocaille.mediaplayer.background.ShaderLibrary
import com.pocaille.mediaplayer.core.CrashGuard
import com.pocaille.mediaplayer.core.Log
import com.pocaille.mediaplayer.core.NetInfo
import com.pocaille.mediaplayer.core.Storage
import com.pocaille.mediaplayer.render.PerfCache
import com.pocaille.mediaplayer.settings.SettingsStore
import com.pocaille.mediaplayer.server.*
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Process lifetime: crash guard, settings, library, HTTP server and DNS-SD discovery.
 * Player file I/O uses `io`; HTTP transfers and diagnostics have their own bounded workers.
 */
class App : Application() {

    data class Boot(val safeMode: Boolean, val load: SettingsStore.LoadResult)

    val io: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "mp-io").apply { isDaemon = true }
    }
    private val main = Handler(Looper.getMainLooper())
    lateinit var storage: Storage
        private set
    lateinit var settings: SettingsStore
        private set
    lateinit var crashGuard: CrashGuard
        private set
    lateinit var library: ShaderLibrary
        private set
    lateinit var perf: PerfCache
        private set
    val debuggable get() = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    val player = PlayerBridge()
    // One service/lock for menu and HTTP mutations; Android remains the credential store.
    val wifi: Wifi by lazy { Wifi(this) }
    /** Lock-down guards (Power, key-mouse mode, Wi-Fi keep-awake), on only while device owner (T16). */
    val kiosk: com.pocaille.mediaplayer.admin.Kiosk by lazy { com.pocaille.mediaplayer.admin.Kiosk(this) }
    private var diagnostics: Diagnostics? = null
    private var http: HttpServer? = null
    private var discovery: Discovery? = null
    private val restarting = java.util.concurrent.atomic.AtomicBoolean(false)
    private val networkIo = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "mp-network").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }

    private var boot: Boot? = null
    private val waiting = mutableListOf<(Boot) -> Unit>()

    override fun onCreate() {
        super.onCreate()
        Log.sink = { level, tag, msg, e ->
            val t = "${Log.TAG}.$tag"
            when (level) {
                'E' -> android.util.Log.e(t, msg, e)
                'W' -> android.util.Log.w(t, msg, e)
                else -> android.util.Log.i(t, msg, e)
            }
            diagnostics?.append(level, tag, msg, e)
        }
        @Suppress("DEPRECATION")
        storage = Storage(File(Environment.getExternalStorageDirectory(), "MediaPlayer")) { path ->
            try { assets.open(path) } catch (e: java.io.IOException) { null }
        }
        diagnostics = Diagnostics(storage.logsDir, SystemClock::elapsedRealtime)
        crashGuard = CrashGuard(
            stateFile = File(filesDir, "crashguard.txt"),
            crashLog = File(storage.logsDir, "crash.log"),
            now = SystemClock::elapsedRealtime,
            bootId = bootId(),
            apk = try { packageManager.getPackageInfo(packageName, 0).lastUpdateTime.toString() } catch (e: Exception) { "" },
        )
        installCrashHandler()
        kiosk.start()
        settings = SettingsStore(storage.root, io)
        library = ShaderLibrary(storage, { assets.list("shaders")?.toList().orEmpty() }, io, SystemClock::elapsedRealtime)
        perf = PerfCache(File(storage.root, "perf.json"), SystemClock::elapsedRealtime) { ms, task -> io.schedule(task, ms, TimeUnit.MILLISECONDS) }

        io.execute {
            val dirsOk = storage.ensureDirs()
            val safe = crashGuard.onLaunch()
            val load = settings.loadOrDefaults()
            perf.load()
            // The first image first: the player only needs the settings and perf.json. The HTTP server (full
            // library scan, video metadata, mDNS: 0.5 s measured on the box) starts on its own thread, so the
            // io thread is free to read the first shader.
            main.post { ready(Boot(safe, load)) }
            Thread({
                startHttp()
                Log.i(TAG, "ready: safeMode=$safe settings=$load dirs=${if (dirsOk) "ok" else "MISSING"} ip=${NetInfo.ipv4()}")
            }, "mp-http-start").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
        }
        io.schedule({ crashGuard.markStable() }, 60, TimeUnit.SECONDS)
    }

    /** Own thread at boot (mp-http-start), io thread on a retry. Server failures never prevent playback; bind failures retry in HttpServer. */
    @Synchronized private fun startHttp() {
        if (http != null) return
        try {
            val uploads = Uploads(storage.root)
            val files = FileLibrary(uploads, library, perf, { assets.list(it)?.toList().orEmpty() },
                { try { assets.open(it) } catch (_: java.io.IOException) { null } }, VideoMetadata::read)
            files.refresh()
            val wifi = this.wifi
            val runtime = AndroidRuntime(this, wifi, diagnostics!!, files)
            runtime.network = wifi.current()
            val auth = Auth(File(filesDir, "http-tokens.txt"), { settings.current.menuCode }, SystemClock::elapsedRealtime)
            val routes = ApiRoutes(settings, auth, uploads, files, runtime) { path ->
                try { assets.open("web/$path") } catch (_: java.io.IOException) { null }
            }
            val awake = RadioKeepAwake(SystemClock::uptimeMillis, kiosk::keepAwakeTarget).also { it.start() }
            http = HttpServer(routes, onClient = awake::touch).also { it.start() }
            networkIo.scheduleWithFixedDelay({ runtime.network = wifi.current() }, 5, 5, TimeUnit.SECONDS)
            discovery = Discovery(this).also { it.start() }
        } catch (e: Exception) {
            Log.e(TAG, "HTTP initialization failed (${e.javaClass.simpleName}); retrying in 5 s")
            if (http == null) io.schedule({ startHttp() }, 5, TimeUnit.SECONDS)
        }
    }

    /** API restart means this app only, never the box. Sessions stay in private storage. */
    fun restartFromApi(clearSafeMode: Boolean) {
        if (!restarting.compareAndSet(false, true)) throw HttpError(409, "App restart already pending")
        io.schedule({
            settings.flush()
            if (clearSafeMode) crashGuard.clear() else crashGuard.cleanExit()
            main.postDelayed({
                restartIn(1_000L)
                android.os.Process.killProcess(android.os.Process.myPid())
            }, 500)
        }, 250, TimeUnit.MILLISECONDS)
    }

    /** Runs `cb` on the UI thread once settings and crash guard are loaded. */
    fun whenReady(cb: (Boot) -> Unit) {
        boot?.let { cb(it); return }
        waiting += cb
    }

    private fun ready(b: Boot) {
        boot = b
        waiting.toList().also { waiting.clear() }.forEach { it(b) }
    }

    /** Boot counter of Android (API 24+): changes at every boot. "" if unknown. */
    private fun bootId(): String =
        if (Build.VERSION.SDK_INT >= 24) {
            AndroidSettings.Global.getInt(contentResolver, AndroidSettings.Global.BOOT_COUNT, -1).takeIf { it >= 0 }?.toString() ?: ""
        } else ""

    /**
     * Any uncaught exception: journal + crash count, then a restart of the activity planned by
     * AlarmManager (1.5 s, 10 s once in safe mode), and the process ends without Android's crash dialog
     * (nobody could close it in kiosk mode).
     */
    private fun installCrashHandler() {
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                android.util.Log.e("${Log.TAG}.Crash", "uncaught exception on ${t.name}", e)
                val n = crashGuard.onCrash(t.name, e)
                restartIn(if (n >= crashGuard.limit) 10_000L else 1_500L)
            } catch (ignored: Throwable) {
            }
            android.os.Process.killProcess(android.os.Process.myPid())
            exitProcess(10)
        }
    }

    private fun restartIn(ms: Long) {
        val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val flags = PendingIntent.FLAG_CANCEL_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
        val pi = PendingIntent.getActivity(this, 1, intent, flags)
        val am = getSystemService(ALARM_SERVICE) as AlarmManager
        // set() is inexact since API 19 (can be late by most of the delay): exact alarm.
        am.setExact(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + ms, pi)
    }

    companion object {
        private const val TAG = "App"
    }
}
