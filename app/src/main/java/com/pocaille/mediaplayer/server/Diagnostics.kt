package com.pocaille.mediaplayer.server

import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Bounded asynchronous app journal. A log line from UI/GL only enqueues a small in-memory record. */
class Diagnostics(private val dir: File, private val now: () -> Long) {
    private val writer = ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, ArrayBlockingQueue(256),
        { r -> Thread(r, "mp-journal").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }, ThreadPoolExecutor.DiscardPolicy())

    fun append(level: Char, tag: String, msg: String, error: Throwable?) {
        val line = "${now()} $level/$tag ${msg.take(4096)}" + (error?.let { " (${it.javaClass.simpleName}: ${it.message?.take(512)})" } ?: "") + "\n"
        writer.execute {
            try {
                dir.mkdirs()
                val f = File(dir, "app.log")
                if (f.length() > 256 * 1024) f.renameTo(File(dir, "app.log.1"))
                f.appendText(line)
            } catch (_: Exception) { /* Storage failure must never recurse through Log.sink. */ }
        }
    }

    fun tail(count: Int): Map<String, Any?> = mapOf("tail" to count, "logs" to listOf("app.log", "shaders.log", "overlay.log", "crash.log").map { name ->
        val f = File(dir, name)
        val lines = try {
            if (!f.isFile) emptyList() else RandomAccessFile(f, "r").use { input ->
                val offset = (input.length() - 256 * 1024).coerceAtLeast(0)
                input.seek(offset)
                val bytes = ByteArray((input.length() - offset).toInt()); input.readFully(bytes)
                bytes.toString(Charsets.UTF_8).lines().let { if (offset > 0) it.drop(1) else it }.filter { it.isNotEmpty() }.takeLast(count)
            }
        } catch (_: Exception) { listOf("Journal unavailable") }
        mapOf("source" to name, "lines" to lines)
    })
}
