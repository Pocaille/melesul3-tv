package com.pocaille.mediaplayer.server

import com.pocaille.mediaplayer.settings.SettingsJson
import com.pocaille.mediaplayer.settings.SettingsStore
import java.io.InputStream

/** No Android dependency: every route and its authentication run identically on JVM byte streams. */
class ApiRoutes(
    private val settings: SettingsStore,
    private val auth: Auth,
    private val uploads: Uploads,
    private val files: FileLibrary,
    private val runtime: Runtime,
    private val web: (String) -> InputStream?,
) {
    interface Runtime {
        fun settingsRequested() { }
        fun state(): Map<String, Any?>
        fun stats(): Map<String, Any?>
        fun action(name: String, args: Map<*, *>): Map<String, Any?>
        fun screenshot(): Response
        fun logs(tail: Int): Map<String, Any?>
        fun wifi(method: String, args: Map<*, *>): Map<String, Any?>
    }

    fun preflight(r: Request): Response? {
        if (r.path == "/api" || r.path.startsWith("/api/")) {
            if (r.path != "/api/login" && !auth.authorized(r.headers))
                return Response.error(HttpError(401, "Authentication required", mapOf("WWW-Authenticate" to "Bearer")))
            // Browser credentialed mutations must originate from the same HTTP authority.
            if (r.method != "GET") {
                val origin = r.headers["origin"]
                if (origin != null && origin != "http://${r.headers["host"]}" && origin != "https://${r.headers["host"]}")
                    return Response.error(HttpError(403, "Cross-origin request refused"))
            }
            if (!r.path.startsWith("/api/upload/") && r.length > Request.JSON_LIMIT)
                return Response.error(HttpError(413, "JSON body too large"))
        }
        return null
    }

    fun route(r: Request): Response {
        // Also enforce auth when a caller uses the router directly (rather than the transport).
        preflight(r)?.let { return it }
        return try { dispatch(r) }
        catch (e: HttpError) { Response.error(e) }
    }

    private fun dispatch(r: Request): Response {
        fun methods(vararg allowed: String) {
            if (r.method !in allowed) throw HttpError(405, "Method not allowed", mapOf("Allow" to allowed.joinToString(", ")))
        }
        when (r.path) {
            "/api/login" -> { methods("POST"); return auth.login(r.json()["pin"] as? String) }
            "/api/state" -> { methods("GET"); return Response.json(200, mapOf("settings" to SettingsJson.tree(settings.current), "library" to files.snapshot(), "state" to runtime.state())) }
            "/api/settings" -> {
                methods("PATCH")
                val patch = r.json()
                runtime.settingsRequested()
                var problems = emptyList<String>()
                // Serialize change/readback: every response corresponds to this request's validated update.
                val result = synchronized(settings) {
                    settings.update("HTTP") { old -> SettingsJson.patch(old, patch).also { problems = it.problems }.settings }
                    settings.current
                }
                return Response.json(200, mapOf("settings" to SettingsJson.tree(result), "problems" to problems))
            }
            "/api/library" -> { methods("GET"); return Response.json(200, files.snapshot()) }
            "/api/stats" -> { methods("GET"); return Response.json(200, runtime.stats()) }
            "/api/action" -> {
                methods("POST")
                val args = r.json(); val name = args["action"] as? String ?: throw HttpError(400, "Missing action")
                if (name !in ACTIONS) throw HttpError(400, "Unknown action")
                return Response.json(202, mapOf("accepted" to true, "action" to name) + runtime.action(name, args))
            }
            "/api/screenshot" -> { methods("GET"); return runtime.screenshot() }
            "/api/logs" -> {
                methods("GET")
                val n = r.query["tail"]?.toIntOrNull() ?: if (r.query.containsKey("tail")) throw HttpError(400, "tail must be an integer") else 200
                return Response.json(200, runtime.logs(n.coerceIn(1, 2000)))
            }
            "/api/wifi" -> { methods("GET", "POST", "DELETE"); return Response.json(if (r.method == "POST") 201 else 200, runtime.wifi(r.method, if (r.method == "GET") emptyMap<Any, Any>() else r.json())) }
        }
        val parts = r.path.split('/')
        if (parts.size == 4 && parts[1] == "api" && parts[2] == "upload") {
            methods("POST")
            val uploaded = uploads.receive(parts[3], r)
            files.changed(uploaded.kind, uploaded.name)
            val entry = files.snapshot()[uploaded.kind].orEmpty().firstOrNull { it["name"] == uploaded.name }
            return Response.json(201, mapOf("file" to entry, "size" to uploaded.size))
        }
        if (parts.size == 5 && parts[1] == "api" && parts[2] == "files") {
            methods("GET", "DELETE")
            val kind = parts[3]; val name = parts[4]
            val user = uploads.file(kind, name)
            if (r.method == "GET") return files.download(kind, name)
            if (!user.exists() && files.builtin(kind, name)) throw HttpError(403, "Built-in files cannot be deleted")
            val destination = uploads.trash(kind, name)
            files.changed(kind, name)
            return Response.json(200, mapOf("moved" to true, "path" to destination))
        }
        if (r.path == "/api" || r.path.startsWith("/api/")) throw HttpError(404, "Route not found")
        methods("GET")
        val path = if (r.path == "/") "index.html" else r.path.removePrefix("/")
        if (path.split('/').any { it.isEmpty() || it.startsWith('.') } || path.length > 256) throw HttpError(404, "Asset not found")
        val data = web(path)?.use { it.readBytes() } ?: throw HttpError(404, "Asset not found")
        return Response.bytes(200, FileLibrary.mime(path), data)
    }

    companion object { val ACTIONS = setOf("next", "previous", "reload", "identify", "bench", "restart", "safe-mode-off") }
}
