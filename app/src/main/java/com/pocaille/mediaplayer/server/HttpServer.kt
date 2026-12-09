package com.pocaille.mediaplayer.server

import android.os.Process
import android.os.SystemClock
import com.pocaille.mediaplayer.core.Log
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Application lifetime, self-retrying accept loop. No socket is ever opened by the JVM tests.
 * Four low priority workers, bounded queue, read idle timeout and absolute request deadline.
 * Uploads has a separate one-transfer gate, leaving workers available for polling/settings. */
class HttpServer(private val routes: ApiRoutes, private val port: Int = 8080, private val onClient: (java.net.InetAddress?) -> Unit = {}) {
    @Volatile private var running = false
    @Volatile private var listener: ServerSocket? = null
    private val clients = ConcurrentHashMap.newKeySet<Socket>()
    private val deadlines = Executors.newSingleThreadScheduledExecutor { r -> thread("mp-http-timeouts", r) }
    private val workers = ThreadPoolExecutor(4, 4, 30, TimeUnit.SECONDS, ArrayBlockingQueue(8),
        { r -> thread("mp-http-worker", r) }, ThreadPoolExecutor.AbortPolicy())

    @Synchronized fun start() {
        if (running) return
        running = true
        thread("mp-http-listener", Runnable { supervise() }).start()
    }

    private fun supervise() {
        while (running) {
            try {
                ServerSocket().use { server ->
                    listener = server
                    server.reuseAddress = true
                    // Accepted sockets inherit it: an upload keeps at most 256 KiB in flight, so the Wi-Fi
                    // queue stays short and /api/state polls are not stuck behind megabytes of video.
                    server.receiveBufferSize = 256 * 1024
                    server.bind(InetSocketAddress(port), 16)
                    Log.i("Http", "listening on port $port")
                    while (running) {
                        val client = server.accept()
                        client.soTimeout = 15_000
                        client.tcpNoDelay = true
                        clients.add(client)
                        onClient(client.inetAddress)   // panel in use: the Wi-Fi chip is kept awake (RadioKeepAwake)
                        val deadline = deadlines.schedule({ close(client) }, 5, TimeUnit.MINUTES)
                        val accepted = SystemClock.uptimeMillis()
                        try {
                            workers.execute {
                                val started = SystemClock.uptimeMillis()
                                var parsed = started; var handled = started; var what = ""
                                try {
                                    client.use {
                                        Http.exchange(it.getInputStream().buffered(64 * 1024), it.getOutputStream(),
                                            { r -> parsed = SystemClock.uptimeMillis(); handled = parsed; what = "${r.method} ${r.path.split('/').take(3).joinToString("/")}"; routes.preflight(r) },
                                            { r -> routes.route(r).also { handled = SystemClock.uptimeMillis() } })
                                    }
                                } catch (e: Exception) {
                                    // Never log request bodies, URLs, headers, PINs, tokens or Wi-Fi credentials.
                                    Log.w("Http", "request closed (${e.javaClass.simpleName})")
                                } finally {
                                    deadline.cancel(false); close(client)
                                    // Where a slow answer spent its time (route family only: no file name, no query).
                                    val end = SystemClock.uptimeMillis()
                                    if (end - accepted >= SLOW_MS && what.isNotEmpty()) Log.i("Http", "slow request: $what queued ${started - accepted} ms, " +
                                        "read ${parsed - started} ms, handled ${handled - parsed} ms, written ${end - handled} ms")
                                }
                            }
                        } catch (e: RejectedExecutionException) {
                            deadline.cancel(false)
                            // Do not block accept() writing to a stalled client. Close the overloaded connection.
                            close(client)
                        }
                    }
                }
            } catch (e: Exception) {
                if (running) Log.w("Http", "listener unavailable (${e.javaClass.simpleName}); retrying")
            } finally { listener = null }
            if (running) try { Thread.sleep(1000) } catch (e: InterruptedException) { return }
        }
    }

    fun stop() {
        running = false
        try { listener?.close() } catch (_: Exception) { }
        clients.forEach(::close)
        workers.shutdownNow(); deadlines.shutdownNow()
    }

    private companion object { const val SLOW_MS = 100L }

    private fun close(socket: Socket) { clients.remove(socket); try { socket.close() } catch (_: Exception) { } }
    private fun thread(name: String, runnable: Runnable) = Thread({
        // Set Linux/Android scheduling priority on the actual listener, worker (including uploads)
        // or deadline thread. Java's MIN_PRIORITY alone does not select Android's background group.
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        runnable.run()
    }, name).apply {
        isDaemon = true
    }
}
