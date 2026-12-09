package com.pocaille.mediaplayer.server

import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.math.min

/** Construct/load off the UI thread. Private filesDir only; tokens and PINs never enter logs. */
class Auth(private val file: File, private val pin: () -> String, private val now: () -> Long) {
    private val tokens = LinkedHashSet<String>()
    private val random = SecureRandom()
    private var failures = 0
    private var blockedUntil = 0L

    init {
        if (file.isFile && file.length() <= 8192) file.useLines { lines ->
            lines.filter { it.matches(TOKEN) }.take(MAX_TOKENS).forEach(tokens::add)
        }
    }

    @Synchronized fun login(value: String?): Response {
        val wait = blockedUntil - now()
        if (wait > 0) return Response.error(HttpError(429, "Too many attempts; try again later", mapOf("Retry-After" to ((wait + 999) / 1000).toString())))
        if (value == null || !MessageDigest.isEqual(value.toByteArray(), pin().toByteArray())) {
            failures++
            if (failures >= 5) blockedUntil = now() + min(60_000L, 1000L shl min(failures - 5, 6))
            return Response.error(HttpError(401, "Invalid code"))
        }
        failures = 0; blockedUntil = 0
        val bytes = ByteArray(32).also(random::nextBytes)
        val token = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }
        val next = LinkedHashSet(tokens).apply { add(token); while (size > MAX_TOKENS) remove(first()) }
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        FileOutputStream(tmp).use { it.write((next.joinToString("\n") + "\n").toByteArray()); it.fd.sync() }
        if (!tmp.renameTo(file)) throw HttpError(507, "Could not save session")
        tokens.clear(); tokens.addAll(next)
        return Response.json(200, mapOf("token" to token, "tokenType" to "Bearer"),
            mapOf("Set-Cookie" to "mp_token=$token; Path=/; HttpOnly; SameSite=Strict; Max-Age=31536000"))
    }

    @Synchronized fun authorized(headers: Map<String, String>): Boolean {
        val bearer = headers["authorization"]?.takeIf { it.startsWith("Bearer ", true) }?.substring(7)?.trim()
            ?: headers["x-auth-token"]
        val cookie = headers["cookie"]?.split(';')?.map { it.trim() }?.firstOrNull { it.startsWith("mp_token=") }?.substringAfter('=')
        return (bearer ?: cookie)?.let { it.matches(TOKEN) && tokens.contains(it) } == true
    }

    companion object {
        private val TOKEN = Regex("[a-f0-9]{64}")
        private const val MAX_TOKENS = 64
    }
}
