package com.pocaille.mediaplayer.server

import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File

object VideoMetadata {
    fun read(file: File): Map<String, Any?> {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            val track = (0 until extractor.trackCount)
                .firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
                ?: return unknown("No readable video track")
            val video = extractor.getTrackFormat(track)
            val codec = video.getString(MediaFormat.KEY_MIME)
            fun int(key: String): Int? = if (video.containsKey(key)) try { video.getInteger(key) } catch (_: Exception) { null } else null
            val width = int(MediaFormat.KEY_WIDTH); val height = int(MediaFormat.KEY_HEIGHT)
            val formatFps = if (video.containsKey(MediaFormat.KEY_FRAME_RATE)) try {
                video.getInteger(MediaFormat.KEY_FRAME_RATE).toDouble()
            } catch (_: Exception) { try { video.getFloat(MediaFormat.KEY_FRAME_RATE).toDouble() } catch (_: Exception) { null } } else null
            val fps = formatFps?.takeIf { it.isFinite() && it > 0 } ?: run {
                // Some containers omit frame-rate. Read up to 120 sample timestamps, never decode.
                extractor.selectTrack(track)
                val times = ArrayList<Long>()
                for (i in 0 until 120) {
                    val time = extractor.sampleTime
                    if (time < 0) break
                    times += time
                    if (!extractor.advance()) break
                }
                val ordered = times.distinct().sorted()
                val span = if (ordered.size >= 2) ordered.last() - ordered.first() else 0
                if (span > 0) (ordered.size - 1) * 1_000_000.0 / span else null
            }
            val warning = when {
                codec != "video/avc" -> "H.264 is the measured safe codec; this codec is unverified"
                width == null || height == null -> "Video dimensions are unknown"
                width > 1920 || height > 1080 -> "Above 1920x1080; playback is unverified"
                fps == null -> "Frame rate unknown; H.264 up to 1080p30 is measured safe, 60 fps may rarely drop frames"
                fps > 60 -> "Above 60 fps; playback is unverified"
                fps > 30 -> "H.264 1080p60 may rarely drop frames; 30 fps is measured safe"
                else -> null
            }
            return mapOf("codec" to codec, "width" to width, "height" to height, "fps" to fps, "warning" to warning)
        } catch (_: Exception) { return unknown("Video metadata could not be read; playback is unverified") }
        finally { extractor.release() }
    }
    private fun unknown(warning: String) = mapOf("codec" to null, "width" to null, "height" to null, "fps" to null, "warning" to warning)
}
