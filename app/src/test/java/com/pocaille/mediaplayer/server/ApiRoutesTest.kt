package com.pocaille.mediaplayer.server

import com.pocaille.mediaplayer.background.ShaderLibrary
import com.pocaille.mediaplayer.core.Storage
import com.pocaille.mediaplayer.render.PerfCache
import com.pocaille.mediaplayer.settings.SettingsJson
import com.pocaille.mediaplayer.settings.SettingsStore
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.Executors

class ApiRoutesTest {
    @get:Rule val temp = TemporaryFolder()
    private val io = Executors.newSingleThreadScheduledExecutor()
    private lateinit var root: File
    private lateinit var store: SettingsStore
    private lateinit var auth: Auth
    private lateinit var api: ApiRoutes
    private lateinit var files: FileLibrary
    private lateinit var uploads: Uploads
    private lateinit var shaders: ShaderLibrary
    private var now = 0L
    private var token = ""
    private val actions = mutableListOf<String>()
    private val assets = mapOf("shaders/default.frag" to "void mainImage(out vec4 c,in vec2 p){c=vec4(1.0);}", "shaders/default.json" to "{\"title\":\"Default\"}")
    private val runtime = object : ApiRoutes.Runtime {
        override fun state() = mapOf("background" to "default.frag", "fps" to 60.0, "safeMode" to false)
        override fun stats() = mapOf("fps" to 60.0, "missed" to 0)
        override fun action(name: String, args: Map<*, *>): Map<String, Any?> { actions += name; return emptyMap() }
        override fun screenshot() = Response.bytes(200, "image/png", byteArrayOf(1, 2, 3))
        override fun logs(tail: Int) = mapOf("tail" to tail, "logs" to emptyList<Any>())
        override fun wifi(method: String, args: Map<*, *>) = mapOf("method" to method, "current" to "test", "saved" to emptyList<Any>())
    }

    @Before fun setup() {
        root = temp.newFolder("media")
        store = SettingsStore(root, io, 60_000)
        store.loadOrDefaults()
        uploads = Uploads(root) { Long.MAX_VALUE }
        val storage = Storage(root) { assets[it]?.byteInputStream() }
        storage.ensureDirs()
        shaders = ShaderLibrary(storage, { assets.keys.filter { it.startsWith("shaders/") }.map { it.substringAfter('/') } }, io, { now })
        val perf = PerfCache(File(root, "perf.json"), { now }) { _, _ -> }
        files = FileLibrary(uploads, shaders, perf, { kind -> assets.keys.filter { it.startsWith("$kind/") }.map { it.substringAfter('/') } }, { assets[it]?.byteInputStream() })
        files.refresh()
        auth = Auth(File(temp.root, "sessions"), { store.current.menuCode }, { now })
        api = ApiRoutes(store, auth, uploads, files, runtime) { if (it == "index.html") "<h1>MELESUL3.TV</h1>".byteInputStream() else null }
        token = json(call("POST", "/api/login", "{\"pin\":\"0000\"}", false))["token"] as String
    }
    @After fun teardown() { io.shutdownNow() }

    private fun call(method: String, path: String, body: String = "", authenticated: Boolean = true,
                     extra: String = "", type: String = "application/json"): String {
        val bytes = body.toByteArray()
        val request = "$method $path HTTP/1.1\r\nHost: box:8080\r\nContent-Type: $type\r\nContent-Length: ${bytes.size}\r\n" +
            (if (authenticated) "Authorization: Bearer $token\r\n" else "") + extra + "\r\n"
        val out = ByteArrayOutputStream()
        Http.exchange(ByteArrayInputStream(request.toByteArray() + bytes), out, api::preflight, api::route)
        return out.toString("UTF-8")
    }
    private fun json(response: String): Map<*, *> = SettingsJson.parse(response.substringAfter("\r\n\r\n")) as Map<*, *>
    private fun status(expected: Int, response: String) { assertTrue(response.take(160), response.startsWith("HTTP/1.1 $expected ")) }

    @Test fun allApiRoutesRequireTokenIncludingUnknownRoutes() {
        for (path in listOf("state", "library", "settings", "stats", "screenshot", "logs", "wifi", "action", "upload/videos", "files/texts/x.txt", "unknown"))
            status(401, call("GET", "/api/$path", authenticated = false))
    }
    @Test fun wrongPinIsUnauthorizedAndDoesNotLeakValue() {
        val r = call("POST", "/api/login", "{\"pin\":\"9876\"}", false)
        status(401, r); assertFalse(r.contains("9876")); assertFalse(r.contains("0000"))
    }
    @Test fun malformedAndWrongTypeLoginAreRejected() {
        status(400, call("POST", "/api/login", "{", false))
        status(401, call("POST", "/api/login", "{\"pin\":0000}", false))
    }
    @Test fun backoffStartsAfterFiveFailuresAndIncreasesWithoutSleeping() {
        repeat(5) { status(401, call("POST", "/api/login", "{\"pin\":\"0000\"}", false)) }
        val blocked = call("POST", "/api/login", "{\"pin\":\"0000\"}", false)
        status(429, blocked); assertTrue(blocked.contains("Retry-After: 1"))
        now += 1000
        status(401, call("POST", "/api/login", "{\"pin\":\"0000\"}", false))
        assertTrue(call("POST", "/api/login", "{\"pin\":\"0000\"}", false).contains("Retry-After: 2"))
        now += 2000
        status(200, call("POST", "/api/login", "{\"pin\":\"0000\"}", false))
    }
    @Test fun tokenSurvivesNewAuthInstanceAndCookieWorks() {
        val restored = Auth(File(temp.root, "sessions"), { "0000" }, { now })
        assertTrue(restored.authorized(mapOf("authorization" to "Bearer $token")))
        assertTrue(restored.authorized(mapOf("cookie" to "other=one; mp_token=$token")))
        status(200, call("GET", "/api/state", authenticated = false, extra = "Cookie: mp_token=$token\r\n"))
    }
    @Test fun sessionsStayBoundedAndCorruptRecordsAreIgnored() {
        repeat(65) { auth.login("0000") }
        assertFalse(auth.authorized(mapOf("authorization" to "Bearer $token")))
        val file = File(temp.root, "sessions")
        assertEquals(64, file.readLines().size)
        file.appendText("not-a-session\n")
        val restored = Auth(file, { "0000" }, { now })
        assertFalse(restored.authorized(mapOf("cookie" to "mp_token=not-a-session")))
    }
    @Test fun pinFollowsValidatedSetting() {
        status(200, call("PATCH", "/api/settings", "{\"menuCode\":\"4321\"}"))
        status(401, call("POST", "/api/login", "{\"pin\":\"0000\"}", false))
        status(200, call("POST", "/api/login", "{\"pin\":\"4321\"}", false))
    }
    @Test fun partialSettingsMergeKeepsSiblingsAndRejectsBadLeaf() {
        call("PATCH", "/api/settings", "{\"text\":{\"sizePct\":17,\"fixed\":\"Previous\"},\"output\":{\"safeMarginPct\":{\"x\":9,\"y\":7}}}")
        val response = call("PATCH", "/api/settings", "{\"text\":{\"sizePct\":\"wrong\",\"enabled\":true,\"fixed\":\"Été\"},\"output\":{\"safeMarginPct\":{\"y\":11}},\"unknown\":3}")
        status(200, response)
        assertEquals(17f, store.current.text.sizePct); assertEquals("Été", store.current.text.fixed)
        assertTrue(store.current.text.enabled); assertEquals(9f, store.current.output.safeMarginPct.x)
        assertEquals(11f, store.current.output.safeMarginPct.y)
        assertTrue((json(response)["problems"] as List<*>).isNotEmpty())
    }
    @Test fun wrongNestedObjectAndNullKeepCurrentValuesAndNumbersAreClamped() {
        call("PATCH", "/api/settings", "{\"text\":{\"fixed\":\"Keep me\",\"sizePct\":22}}")
        call("PATCH", "/api/settings", "{\"text\":false,\"render\":null,\"image\":{\"opacity\":50}}")
        assertEquals("Keep me", store.current.text.fixed); assertEquals(22f, store.current.text.sizePct)
        assertEquals(1f, store.current.image.opacity)
    }
    @Test fun settingsUpdateNotifiesExistingListenersAndInvalidJsonChangesNothing() {
        var changed = false
        store.addListener { _, _ -> changed = true }
        status(200, call("PATCH", "/api/settings", "{\"debug\":{\"showStats\":true}}"))
        assertTrue(changed); val before = store.current
        status(400, call("PATCH", "/api/settings", "[]")); assertEquals(before, store.current)
    }
    @Test fun stateContainsFullSettingsLibraryAndRuntime() {
        val body = json(call("GET", "/api/state"))
        assertEquals("0000", (body["settings"] as Map<*, *>)["menuCode"])
        assertEquals(60.0, (body["state"] as Map<*, *>)["fps"])
        assertEquals(5, (body["library"] as Map<*, *>).size)
    }
    @Test fun routesDispatchActionsStatsLogsAndWifi() {
        for (action in ApiRoutes.ACTIONS) status(202, call("POST", "/api/action", "{\"action\":\"$action\"}"))
        assertEquals(ApiRoutes.ACTIONS, actions.toSet())
        status(400, call("POST", "/api/action", "{\"action\":\"reboot\"}"))
        status(200, call("GET", "/api/stats")); assertEquals(2000.0, json(call("GET", "/api/logs?tail=9999"))["tail"])
        status(400, call("GET", "/api/logs?tail=no"))
        for (method in listOf("GET", "POST", "DELETE")) status(if (method == "POST") 201 else 200, call(method, "/api/wifi", "{}"))
        assertTrue(call("GET", "/api/screenshot").contains("Content-Type: image/png"))
    }
    @Test fun wrongMethodsUnknownRoutesAndStaticAssets() {
        status(405, call("POST", "/api/state", "{}")); status(404, call("GET", "/api/unknown"))
        status(200, call("GET", "/", authenticated = false)); status(404, call("GET", "/missing", authenticated = false))
        status(400, call("GET", "/%2e%2e/settings.json", authenticated = false))
    }
    @Test fun builtinsCanBeDownloadedButNeverDeleted() {
        assertTrue(call("GET", "/api/files/shaders/default.frag").contains("mainImage"))
        status(403, call("DELETE", "/api/files/shaders/default.frag"))
        status(404, call("GET", "/api/files/texts/missing.txt"))
    }
    @Test fun uploadDownloadAndTrashRoundTripThroughRealRouter() {
        val body = "--abc\r\nContent-Disposition: form-data; name=\"file\"; filename=\"greeting.txt\"\r\n\r\nÉté\r\n--abc--\r\n"
        status(201, call("POST", "/api/upload/texts", body, type = "multipart/form-data; boundary=abc"))
        assertTrue(call("GET", "/api/files/texts/greeting.txt").endsWith("Été"))
        val moved = json(call("DELETE", "/api/files/texts/greeting.txt"))
        val path = File(root, moved["path"] as String)
        assertTrue(path.isFile); assertEquals("Été", path.readText())
        assertFalse(File(root, "texts/greeting.txt").exists())
    }
    @Test fun liveShaderErrorsAppearWithoutAnotherScan() {
        shaders.recordResult("default.frag", "line 3: unknown variable")
        assertTrue(call("GET", "/api/library").contains("line 3: unknown variable"))
        shaders.recordResult("default.frag", null)
        assertFalse(call("GET", "/api/library").contains("unknown variable"))
    }
    @Test fun unauthenticatedExpectRequestDoesNotReadBodyOrSendContinue() {
        val header = "POST /api/upload/videos HTTP/1.1\r\nContent-Length: 500000000\r\nExpect: 100-continue\r\n\r\n".toByteArray()
        val input = object : InputStream() {
            var i = 0
            override fun read(): Int { if (i == header.size) error("Body must not be read"); return header[i++].toInt() and 255 }
        }
        val out = ByteArrayOutputStream()
        Http.exchange(input, out, api::preflight, api::route)
        status(401, out.toString()); assertFalse(out.toString().contains("100 Continue"))
    }
    @Test fun authorizedContinueAndCrossOriginProtection() {
        val response = call("PATCH", "/api/settings", "{}", extra = "Expect: 100-continue\r\n")
        assertTrue(response.startsWith("HTTP/1.1 100 Continue\r\n\r\nHTTP/1.1 200"))
        status(403, call("PATCH", "/api/settings", "{}", extra = "Origin: http://evil.example\r\n"))
        status(200, call("PATCH", "/api/settings", "{}", extra = "Origin: http://box:8080\r\n"))
    }
}
