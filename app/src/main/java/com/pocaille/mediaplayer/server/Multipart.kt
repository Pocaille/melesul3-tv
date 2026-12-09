package com.pocaille.mediaplayer.server

import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream

/** Constant space multipart parser. Keeps only a 64 KiB block plus the possible delimiter overlap.
 * Boundaries count only when followed by CRLF or '--': a boundary prefix inside a video is data. */
class Multipart(private val input: InputStream, boundary: String) {
    private val marker = ("\r\n--" + boundary).toByteArray(Charsets.US_ASCII)
    private val first = "--$boundary"
    private val buffer = ByteArray(64 * 1024 + marker.size + 2)
    private var start = 0
    private var end = 0

    fun read(part: (Map<String, String>) -> OutputStream) {
        if (line(256) != first) throw HttpError(400, "Invalid multipart opening boundary")
        var parts = 0
        while (true) {
            if (++parts > 16) throw HttpError(400, "Too many multipart parts")
            val headers = LinkedHashMap<String, String>()
            var total = 0
            while (true) {
                val line = line(8192); total += line.length
                if (total > 8192) throw HttpError(400, "Multipart headers too large")
                if (line.isEmpty()) break
                val at = line.indexOf(':')
                if (at <= 0) throw HttpError(400, "Invalid multipart header")
                val name = line.substring(0, at).lowercase(java.util.Locale.ROOT)
                if (headers.put(name, line.substring(at + 1).trim()) != null) throw HttpError(400, "Duplicate multipart header")
            }
            val last = part(headers).use { copyPart(it) }
            if (last) {
                // RFC permits a final CRLF. We intentionally reject epilogues and unframed extra data.
                if (start < end || fill()) {
                    if (line(2).isNotEmpty()) throw HttpError(400, "Invalid multipart closing boundary")
                    if (start < end || fill()) throw HttpError(400, "Unexpected multipart epilogue")
                }
                return
            }
        }
    }

    private fun line(limit: Int): String {
        val out = java.io.ByteArrayOutputStream()
        while (true) {
            if (start == end && !fill()) throw EOFException("Truncated multipart header")
            val b = buffer[start++].toInt() and 255
            if (b == 10) {
                val bytes = out.toByteArray()
                if (bytes.lastOrNull() != 13.toByte()) throw HttpError(400, "Invalid multipart line ending")
                return String(bytes, 0, bytes.size - 1, Charsets.UTF_8)
            }
            if (out.size() > limit) throw HttpError(400, "Multipart line too long")
            out.write(b)
        }
    }

    private fun copyPart(out: OutputStream): Boolean {
        while (true) {
            var i = start
            val stop = end - marker.size - 2
            while (i <= stop) {
                if (buffer[i] == marker[0]) {
                    var n = 1
                    while (n < marker.size && buffer[i + n] == marker[n]) n++
                    if (n == marker.size) {
                        val a = buffer[i + n]; val b = buffer[i + n + 1]
                        val last = a == 45.toByte() && b == 45.toByte()
                        if (last || (a == 13.toByte() && b == 10.toByte())) {
                            out.write(buffer, start, i - start)
                            start = i + n + 2
                            return last
                        }
                    }
                }
                i++
            }
            val safe = (end - marker.size - 1).coerceAtLeast(start)
            if (safe > start) { out.write(buffer, start, safe - start); start = safe }
            if (!fill()) throw EOFException("Missing multipart closing boundary")
        }
    }

    private fun fill(): Boolean {
        if (start > 0) { buffer.copyInto(buffer, 0, start, end); end -= start; start = 0 }
        if (end == buffer.size) throw HttpError(400, "Multipart buffer exhausted")
        val n = input.read(buffer, end, buffer.size - end)
        if (n <= 0) return false
        end += n; return true
    }

    companion object {
        fun boundary(type: String?): String {
            if (type?.substringBefore(';')?.trim()?.equals("multipart/form-data", true) != true)
                throw HttpError(415, "Use multipart/form-data with one file field")
            val value = Regex("(?:^|;)\\s*boundary=(?:\"([^\"]+)\"|([^;\\s]+))", RegexOption.IGNORE_CASE)
                .find(type)?.let { it.groups[1]?.value ?: it.groups[2]?.value }
                ?: throw HttpError(400, "Missing multipart boundary")
            if (value.length !in 1..70 || value.any { it.code !in 33..126 }) throw HttpError(400, "Invalid multipart boundary")
            return value
        }

        fun filename(disposition: String?): String? {
            if (disposition?.substringBefore(';')?.trim()?.equals("form-data", true) != true)
                throw HttpError(400, "Expected form-data disposition")
            val parameters = Regex(";\\s*([A-Za-z0-9_-]+)=\"([^\"]*)\"").findAll(disposition)
                .associate { it.groupValues[1].lowercase(java.util.Locale.ROOT) to it.groupValues[2] }
            if (parameters["name"] != "file" || parameters["filename"].isNullOrEmpty())
                throw HttpError(400, "Expected one file field named file")
            return parameters["filename"]
        }
    }
}
