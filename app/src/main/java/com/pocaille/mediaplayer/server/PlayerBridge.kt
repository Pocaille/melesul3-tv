package com.pocaille.mediaplayer.server

import android.os.Handler
import android.os.Looper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** UI publishes small snapshots; GET state/stats never posts to UI or GL. Commands alone cross over. */
class PlayerBridge {
    interface Endpoint {
        fun action(name: String, args: Map<*, *>): Boolean
        fun capture(done: (ScreenCapture.Scene?) -> Unit)
    }
    private val main = Handler(Looper.getMainLooper())
    @Volatile var endpoint: Endpoint? = null
    @Volatile var state: Map<String, Any?> = mapOf("ready" to false, "background" to null, "fps" to null, "step" to null, "class" to null)
    @Volatile var stats: Map<String, Any?> = emptyMap()
    private val capturing = Semaphore(1)

    fun action(name: String, args: Map<*, *>) {
        val done = CountDownLatch(1)
        val result = AtomicReference<Boolean>()
        val failure = AtomicReference<Exception>()
        val cancelled = AtomicBoolean(false)
        main.post {
            try { if (!cancelled.get()) result.set(endpoint?.action(name, args) ?: throw HttpError(503, "Player is not ready")) }
            catch (e: Exception) { failure.set(e) }
            finally { done.countDown() }
        }
        if (!done.await(3, TimeUnit.SECONDS)) { cancelled.set(true); throw HttpError(503, "Player did not respond") }
        failure.get()?.let { throw it }
        if (result.get() != true) throw HttpError(409, "Player is busy; try again later")
    }

    fun screenshot(): Response {
        if (!capturing.tryAcquire()) throw HttpError(409, "Screenshot already in progress")
        try {
            val done = CountDownLatch(1)
            val frame = AtomicReference<ScreenCapture.Scene>()
            val cancelled = AtomicBoolean(false)
            main.post {
                val ep = endpoint
                if (ep == null) done.countDown()
                else try {
                    ep.capture { scene ->
                        if (cancelled.get()) {
                            scene?.overlay?.recycle(); scene?.background?.bitmap?.recycle()
                        } else frame.set(scene)
                        done.countDown()
                    }
                } catch (_: Exception) { done.countDown() }
            }
            if (!done.await(5, TimeUnit.SECONDS)) { cancelled.set(true); throw HttpError(503, "Screenshot timed out (player paused or no surface)") }
            return ScreenCapture.response(frame.get() ?: throw HttpError(503, "Screenshot unavailable without a live background surface"))
        } finally { capturing.release() }
    }
}
