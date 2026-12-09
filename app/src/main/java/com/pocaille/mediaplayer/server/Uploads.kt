package com.pocaille.mediaplayer.server

import com.pocaille.mediaplayer.settings.Defaults
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Semaphore

/** The upload is one temporary file in the destination folder, then one rename. Never a second copy.
 * Existing files are a 409; DELETE moves them to trash before the client may reuse the name. */
class Uploads(val root: File, private val freeBytes: (File) -> Long = { it.usableSpace }) {
    data class Kind(val extensions: Set<String>, val maxBytes: Long)
    data class Uploaded(val kind: String, val name: String, val size: Long)
    private val mutation = Semaphore(1)

    fun receive(kind: String, request: Request): Uploaded = exclusive {
        val spec = kind(kind)
        val boundary = Multipart.boundary(request.headers["content-type"])
        if (request.length > spec.maxBytes + 64 * 1024) throw HttpError(413, "Upload exceeds ${spec.maxBytes} bytes")
        val dir = directory(kind)
        requireSpace(dir, request.length)
        var tmp: File? = null
        var name: String? = null
        var size = 0L
        var committed = false
        try {
            Multipart(request.body, boundary).read { headers ->
                if (tmp != null) throw HttpError(400, "Only one file per upload")
                val cleaned = cleanName(Multipart.filename(headers["content-disposition"])!!)
                validateExtension(kind, cleaned)
                if (file(kind, cleaned).exists()) throw HttpError(409, "File already exists; move it to trash first")
                name = cleaned
                val target = File(dir, ".upload-${UUID.randomUUID()}-$cleaned.part").also { tmp = it }
                val out = FileOutputStream(target)
                // Coalesce short socket/multipart reads into disk writes without allocating per block.
                val buffered = BufferedOutputStream(out, 64 * 1024)
                object : OutputStream() {
                    private var checked = 0L
                    private var synced = 0L
                    private val singleByte = ByteArray(1)
                    override fun write(b: Int) { singleByte[0] = b.toByte(); write(singleByte, 0, 1) }
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        if (size + len > spec.maxBytes) throw HttpError(413, "Upload exceeds ${spec.maxBytes} bytes")
                        if (size - checked >= 1024 * 1024) {
                            requireSpace(dir, (request.length - size).coerceAtLeast(0)); checked = size
                        }
                        buffered.write(b, off, len); size += len
                        // Write back every 4 MiB: one 50 MB writeback burst at the end stalled the box.
                        if (size - synced >= SYNC_BYTES) { buffered.flush(); out.fd.sync(); synced = size }
                    }
                    // Flush the final partial buffer before the single sync, then close even on error.
                    override fun close() { try { buffered.flush(); out.fd.sync() } finally { out.close() } }
                }
            }
            val temporary = tmp ?: throw HttpError(400, "No file part")
            val filename = name!!
            if (size == 0L) throw HttpError(400, "Empty file")
            val target = file(kind, filename)
            if (target.exists()) throw HttpError(409, "File already exists")
            if (!temporary.renameTo(target)) throw HttpError(507, "Could not publish upload")
            committed = true
            Uploaded(kind, filename, size)
        } finally {
            if (!committed) tmp?.takeIf { it.exists() }?.let { archive(it, "incomplete") }
        }
    }

    fun trash(kind: String, name: String): String = exclusive {
        val target = file(kind, name)
        if (!target.isFile) throw HttpError(404, "File not found")
        archive(target, kind).relativeTo(root).invariantSeparatorsPath
    }

    /** Never follows a symlink outside the selected folder, including downloads and DELETE. */
    fun file(kind: String, name: String): File {
        if (!Defaults.isFileName(name)) throw HttpError(400, "Use a plain file name")
        val dir = directory(kind, create = false)
        val file = File(dir, name)
        if (file.canonicalFile.parentFile != dir.canonicalFile) throw HttpError(403, "File is outside its folder")
        return file
    }

    fun directory(kind: String, create: Boolean = true): File {
        kind(kind)
        val dir = File(root, kind)
        if (create && !dir.isDirectory && !dir.mkdirs()) throw HttpError(507, "Media folder is unavailable")
        if (dir.canonicalFile.parentFile != root.canonicalFile) throw HttpError(403, "Media folder is outside storage")
        return dir
    }

    private fun archive(file: File, kind: String): File {
        val dir = File(root, "_to_delete/$kind")
        if (!dir.isDirectory && !dir.mkdirs()) throw HttpError(507, "Trash folder is unavailable; file retained")
        if (!dir.canonicalPath.startsWith(root.canonicalPath + File.separator)) throw HttpError(403, "Trash is outside storage")
        val dest = File(dir, "${UUID.randomUUID()}-${file.name}")
        if (!file.renameTo(dest)) throw HttpError(507, "Could not move file to trash; source retained")
        return dest
    }

    private fun requireSpace(dir: File, bytes: Long) {
        if (freeBytes(dir) < bytes + RESERVE_BYTES) throw HttpError(507, "Not enough free space (64 MiB reserve required)")
    }

    private fun <T> exclusive(block: () -> T): T {
        if (!mutation.tryAcquire()) throw HttpError(409, "Another file operation is in progress")
        try { return block() } finally { mutation.release() }
    }

    companion object {
        const val SYNC_BYTES = 4L * 1024 * 1024
        const val RESERVE_BYTES = 64 * 1024 * 1024L
        val kinds = linkedMapOf(
            "shaders" to Kind(setOf("frag", "json"), 64 * 1024L),
            "images" to Kind(setOf("png"), 32 * 1024 * 1024L),
            "videos" to Kind(setOf("mp4", "mkv", "mov", "webm"), 2L * 1024 * 1024 * 1024),
            "texts" to Kind(setOf("txt"), 1024 * 1024L),
            "fonts" to Kind(setOf("ttf", "otf"), 16 * 1024 * 1024L),
        )
        fun kind(kind: String) = kinds[kind] ?: throw HttpError(404, "Unknown file kind")
        fun validateExtension(kind: String, name: String) {
            if (name.substringAfterLast('.', "").lowercase(Locale.ROOT) !in kind(kind).extensions)
                throw HttpError(415, "File extension is not allowed for $kind")
        }
        fun cleanName(original: String): String {
            // Browsers may send C:\fakepath\name. Only the basename is used; '..' is rejected anywhere.
            if (original.contains("..") || original.any { it.code < 32 || it.code == 127 }) throw HttpError(400, "Invalid file name")
            var name = original.replace('\\', '/').substringAfterLast('/').trim()
                .replace(Regex("[^A-Za-z0-9 ._()+-]"), "_")
            if (name.contains('.')) name = name.substringBeforeLast('.') + "." + name.substringAfterLast('.').lowercase(Locale.ROOT)
            if (name.firstOrNull()?.isLetterOrDigit() != true) name = "file-$name"
            if (!Defaults.isFileName(name)) throw HttpError(400, "Invalid or too long file name")
            return name
        }
    }
}
