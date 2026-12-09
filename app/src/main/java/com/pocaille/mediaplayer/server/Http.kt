package com.pocaille.mediaplayer.server

import com.pocaille.mediaplayer.settings.SettingsJson
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.URLDecoder
import java.util.Locale

class HttpError(val status: Int, override val message: String, val headers: Map<String, String> = emptyMap()) : Exception(message)

data class Request(
    val method: String,
    val path: String,
    val query: Map<String, String>,
    val headers: Map<String, String>,
    val length: Long,
    val body: InputStream,
) {
    fun json(): Map<*, *> {
        if (length > JSON_LIMIT) throw HttpError(413, "JSON body too large")
        if (headers["content-type"]?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT) != "application/json")
            throw HttpError(415, "Use application/json")
        return try {
            SettingsJson.parse(body.readBytes().toString(Charsets.UTF_8)) as? Map<*, *>
                ?: throw HttpError(400, "Expected a JSON object")
        } catch (e: SettingsJson.JsonException) { throw HttpError(400, "Invalid JSON: ${e.message}") }
    }
    companion object { const val JSON_LIMIT = 256 * 1024L }
}

/** Known length, lazy stream. Files are never read into a byte array. */
class Response(val status: Int, val type: String, val length: Long, val headers: Map<String, String> = emptyMap(),
               val open: () -> InputStream) {
    fun write(out: OutputStream) {
        val reason = when (status) {
            200 -> "OK"; 201 -> "Created"; 202 -> "Accepted"; 400 -> "Bad Request"; 401 -> "Unauthorized"
            403 -> "Forbidden"; 404 -> "Not Found"; 405 -> "Method Not Allowed"; 408 -> "Request Timeout"
            409 -> "Conflict"; 411 -> "Length Required"; 413 -> "Payload Too Large"; 415 -> "Unsupported Media Type"
            417 -> "Expectation Failed"; 429 -> "Too Many Requests"; 431 -> "Request Header Fields Too Large"
            500 -> "Internal Server Error"; 501 -> "Not Implemented"; 503 -> "Service Unavailable"
            507 -> "Insufficient Storage"; else -> "Error"
        }
        // Open before writing the status: missing files still produce a JSON error, not a truncated 200.
        open().use { input ->
            val h = linkedMapOf("Content-Type" to type, "Content-Length" to length.toString(), "Connection" to "close",
                "Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff",
                "Content-Security-Policy" to "default-src 'self'; frame-ancestors 'none'; base-uri 'none'") + headers
            out.write(("HTTP/1.1 $status $reason\r\n" + h.entries.joinToString("") { "${it.key}: ${it.value}\r\n" } + "\r\n").toByteArray(Charsets.ISO_8859_1))
            val buffer = ByteArray(64 * 1024)
            var left = length
            while (left > 0) {
                val n = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                if (n < 0) throw EOFException("Response file changed while downloading")
                out.write(buffer, 0, n); left -= n
            }
            out.flush()
        }
    }
    companion object {
        fun bytes(status: Int, type: String, bytes: ByteArray, headers: Map<String, String> = emptyMap()) =
            Response(status, type, bytes.size.toLong(), headers) { ByteArrayInputStream(bytes) }
        fun json(status: Int, value: Any?, headers: Map<String, String> = emptyMap()) =
            bytes(status, "application/json; charset=utf-8", SettingsJson.write(value).toByteArray(), headers)
        fun error(e: HttpError) = json(e.status, mapOf("error" to e.message), e.headers)
    }
}

/** Transport-independent exchange: the JVM suite uses byte streams, never a listening socket. */
object Http {
    const val HEADER_LIMIT = 16 * 1024
    const val MAX_BODY = 2L * 1024 * 1024 * 1024 + 64 * 1024

    fun exchange(input: InputStream, output: OutputStream, preflight: (Request) -> Response?, route: (Request) -> Response) {
        try {
            val request = parse(input)
            val denied = preflight(request)
            if (denied != null) { denied.write(output); return }
            val expect = request.headers["expect"]
            if (expect != null) {
                if (!expect.equals("100-continue", true)) throw HttpError(417, "Unsupported expectation")
                output.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray()); output.flush()
            }
            route(request).write(output)
        } catch (e: HttpError) { Response.error(e).write(output) }
        catch (e: java.net.SocketTimeoutException) { Response.error(HttpError(408, "Request timed out")).write(output) }
        catch (e: EOFException) { Response.error(HttpError(400, "Incomplete request")).write(output) }
        catch (e: Exception) {
            com.pocaille.mediaplayer.core.Log.w("Http", "request failed (${e.javaClass.simpleName})")
            Response.error(HttpError(500, "Request failed")).write(output)
        }
    }

    fun parse(input: InputStream): Request {
        var consumed = 0
        fun line(): String {
            val b = ByteArrayOutputStream()
            while (true) {
                val c = input.read()
                if (c < 0) throw EOFException()
                if (++consumed > HEADER_LIMIT) throw HttpError(431, "Headers too large")
                if (c == 10) {
                    val bytes = b.toByteArray()
                    if (bytes.isEmpty() || bytes.last() != 13.toByte()) throw HttpError(400, "Use CRLF lines")
                    return String(bytes, 0, bytes.size - 1, Charsets.ISO_8859_1)
                }
                b.write(c)
            }
        }
        val first = line().split(' ')
        if (first.size != 3 || first[2] !in listOf("HTTP/1.1", "HTTP/1.0") || !first[0].matches(Regex("[A-Z]+")))
            throw HttpError(400, "Invalid request line")
        val h = LinkedHashMap<String, String>()
        while (true) {
            val l = line(); if (l.isEmpty()) break
            val i = l.indexOf(':')
            if (i <= 0 || !l.substring(0, i).matches(Regex("[A-Za-z0-9-]+"))) throw HttpError(400, "Invalid header")
            val key = l.substring(0, i).lowercase(Locale.ROOT)
            if (h.containsKey(key)) throw HttpError(400, "Duplicate header")
            val value = l.substring(i + 1).trim()
            if (value.any { it.code < 32 || it.code == 127 }) throw HttpError(400, "Invalid header value")
            h[key] = value
        }
        if (h.containsKey("transfer-encoding")) throw HttpError(501, "Chunked requests are not supported; send Content-Length")
        if (first[0] in listOf("POST", "PATCH", "DELETE") && !h.containsKey("content-length") && first[0] != "DELETE")
            throw HttpError(411, "Content-Length required")
        val length = h["content-length"]?.let {
            if (!it.matches(Regex("[0-9]+"))) throw HttpError(400, "Invalid Content-Length")
            it.toLongOrNull() ?: throw HttpError(413, "Body too large")
        } ?: 0L
        if (length > MAX_BODY) throw HttpError(413, "Body too large")
        val target = first[1]
        if (!target.startsWith('/') || target.contains('#')) throw HttpError(400, "Invalid target")
        val path = decode(target.substringBefore('?'), false)
        if (path.any { it.code < 32 || it == '\\' } || path.split('/').any { it == ".." || it == "." })
            throw HttpError(400, "Invalid path")
        val query = if (!target.contains('?')) emptyMap() else target.substringAfter('?').split('&').associate {
            decode(it.substringBefore('='), true) to decode(it.substringAfter('=', ""), true)
        }
        return Request(first[0], path, query, h, length, LimitedInput(input, length))
    }

    private fun decode(s: String, plus: Boolean): String = try {
        URLDecoder.decode(if (plus) s else s.replace("+", "%2B"), "UTF-8")
    } catch (e: IllegalArgumentException) { throw HttpError(400, "Invalid URL encoding") }
}

class LimitedInput(private val source: InputStream, private var remaining: Long) : InputStream() {
    override fun read(): Int {
        if (remaining == 0L) return -1
        val n = source.read(); if (n < 0) throw EOFException()
        remaining--; return n
    }
    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (remaining == 0L) return -1
        val n = source.read(b, off, minOf(remaining, len.toLong()).toInt())
        if (n < 0) throw EOFException()
        remaining -= n; return n
    }
}
