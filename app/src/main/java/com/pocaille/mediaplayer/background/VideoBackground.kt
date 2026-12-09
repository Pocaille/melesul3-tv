package com.pocaille.mediaplayer.background

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.pocaille.mediaplayer.core.Log
import com.pocaille.mediaplayer.render.FrameStats
import com.pocaille.mediaplayer.settings.Settings
import java.io.File

/**
 * Looping video of videos/ (PLAN.md T8): ExoPlayer, hardware decoding, SurfaceView under the overlay layer.
 * Loop: the same file twice in REPEAT_MODE_ALL, so the next round is buffered before the seam (no seek).
 * Every frame goes through VideoFrameCounter: frames lost anywhere and at each seam (logged, /api/stats).
 * Sound: media usage (HDMI output of the box), no audio focus, volume from background.video.volume.
 * onReady: first frame on screen; onError: the controller falls back to the default shader.
 */
class VideoBackground(
    private val ctx: Context,
    private val file: File,
    private var volume: Float,
    private val onReady: () -> Unit,
    private val onError: (PlaybackException) -> Unit,
) : Background {

    private var view: PlayerView? = null
    private var player: ExoPlayer? = null
    private var playing = true
    private val counter = VideoFrameCounter()
    @Volatile private var firstFrame = false
    @Volatile private var counting = false
    private var gapLogs = 0

    override val stats: FrameStats? get() = null

    /** A frame reached the screen: false after the ready timeout means no playable video track. */
    val rendered get() = firstFrame

    val volumeNow get() = volume

    /** Background visible (fade-in done): counting starts here, the pre-roll before playback is not a loss. */
    fun startCounting() { counter.reset(); counting = true }

    fun counters(): Map<String, Any?> {
        val s = counter.snapshot
        val dc = player?.videoDecoderCounters?.also { it.ensureUpdated() }
        return linkedMapOf("file" to file.name, "volume" to volume, "fps" to s.fps, "periodMs" to s.periodMs,
            "frames" to s.frames, "lost" to s.lost, "maxGapMs" to s.maxGapMs, "seams" to s.seams, "seamLost" to s.seamLost,
            "decoderDropped" to dc?.droppedBufferCount, "decoderSkipped" to dc?.skippedOutputBufferCount,
            "decoderRendered" to dc?.renderedOutputBufferCount)
    }

    /** Surface pixels only: MainActivity supplies the native overlay separately. */
    fun capture(done: (com.pocaille.mediaplayer.server.ScreenCapture.Background?) -> Unit) {
        val surface = view?.videoSurfaceView as? android.view.SurfaceView
        if (android.os.Build.VERSION.SDK_INT < 24 || surface == null || surface.width <= 0 || surface.height <= 0) { done(null); return }
        val bitmap = android.graphics.Bitmap.createBitmap(surface.width, surface.height, android.graphics.Bitmap.Config.ARGB_8888)
        val location = IntArray(2); surface.getLocationInWindow(location)
        try {
            android.view.PixelCopy.request(surface, bitmap, { result ->
                if (result == android.view.PixelCopy.SUCCESS) done(com.pocaille.mediaplayer.server.ScreenCapture.Background(
                    bitmap.width, bitmap.height, bitmap = bitmap,
                    destination = android.graphics.Rect(location[0], location[1], location[0] + surface.width, location[1] + surface.height), mode = "PixelCopy"))
                else { bitmap.recycle(); done(null) }
            }, android.os.Handler(android.os.Looper.getMainLooper()))
        } catch (_: Exception) { bitmap.recycle(); done(null) }
    }

    override fun attach(host: ViewGroup) {
        val v = PlayerView(ctx).apply {
            useController = false
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            setShutterBackgroundColor(0xFF000000.toInt())
        }
        host.addView(v, 0, FrameLayout.LayoutParams(-1, -1))
        val pl = ExoPlayer.Builder(ctx).build()
        pl.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), false)
        v.player = pl
        // Playback thread, once per shown frame: cheap counting only, the log line is rare (one per seam).
        pl.setVideoFrameMetadataListener { pts, releaseNs, _, _ ->
            if (counting) counter.onFrame(pts, releaseNs)?.let {
                if (it.seam) Log.i(TAG, "video seam ${it.index} on ${file.name}: gap %.1f ms, lost ${it.lost} frames".format(java.util.Locale.ROOT, it.gapMs))
                else if (gapLogs++ < MAX_GAP_LOGS) Log.w(TAG, "video gap on ${file.name} at %.3f s: %.1f ms, lost ${it.lost} frames".format(java.util.Locale.ROOT, pts / 1e6, it.gapMs))
            }
        }
        // Same file twice: the item change is cleaner than REPEAT_MODE_ONE (no re-seek).
        val item = MediaItem.fromUri(Uri.fromFile(file))
        pl.setMediaItems(listOf(item, item))
        pl.repeatMode = Player.REPEAT_MODE_ALL
        pl.volume = volume
        pl.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() { firstFrame = true; onReady() }
            override fun onPlayerError(error: PlaybackException) {
                Log.e(TAG, "video error on ${file.name}", error)
                onError(error)
            }
        })
        Log.i(TAG, "video ${file.name}: volume %.2f".format(java.util.Locale.ROOT, volume))
        pl.prepare()
        pl.playWhenReady = playing
        view = v; player = pl
    }

    /**
     * release() alone blocked the UI thread 173 to 190 ms on the box (decoder freed while waiting), enough to
     * delay a menu key. So: surface handed back (short round trip), stop() (the playback thread frees the
     * decoder and the audio track on its own), view removed, release() later when nothing is left to wait for.
     */
    override fun detach() {
        val pl = player
        player = null
        if (pl != null) {
            val t0 = SystemClock.uptimeMillis()
            view?.player = null
            val t1 = SystemClock.uptimeMillis()
            pl.stop()
            view?.let { (it.parent as? ViewGroup)?.removeView(it) }
            val t2 = SystemClock.uptimeMillis()
            val s = counter.snapshot
            Log.i(TAG, "video ${file.name} stopped: surface ${t1 - t0} ms, stop + view ${t2 - t1} ms; frames ${s.frames}, lost ${s.lost}, seams ${s.seams}, lost at seams ${s.seamLost}")
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                val t3 = SystemClock.uptimeMillis()
                pl.release()
                Log.i(TAG, "video ${file.name} released in ${SystemClock.uptimeMillis() - t3} ms (deferred)")
            }, RELEASE_DELAY_MS)
        } else view?.let { (it.parent as? ViewGroup)?.removeView(it) }
        view = null
    }

    override fun onSettings(old: Settings, new: Settings) {
        if (new.background.video.volume == volume) return
        volume = new.background.video.volume
        player?.volume = volume
        Log.i(TAG, "video volume %.2f".format(java.util.Locale.ROOT, volume))
    }

    override fun onPause() { playing = false; player?.pause() }

    override fun onResume() { playing = true; player?.play() }

    companion object {
        private const val TAG = "VideoBackground"
        private const val MAX_GAP_LOGS = 20
        private const val RELEASE_DELAY_MS = 1500L
    }
}
