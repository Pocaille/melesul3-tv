package com.pocaille.mediaplayer.server

import com.pocaille.mediaplayer.background.ShaderLibrary
import com.pocaille.mediaplayer.core.Storage
import com.pocaille.mediaplayer.render.PerfCache
import com.pocaille.mediaplayer.render.PerfClass
import com.pocaille.mediaplayer.render.ResolutionStep
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executor

class FileLibraryTest {
    @get:Rule val temp = TemporaryFolder()
    private val source = "void mainImage(out vec4 c,in vec2 p){c=vec4(1.0); }"

    private class Rig(val root: File, val source: String) {
        val assets = mapOf("shaders/default.frag" to source, "shaders/default.json" to "{\"title\":\"Built-in title\"}")
        var reads = 0
        var metadataReads = 0
        val storage = Storage(root) { assets[it]?.byteInputStream().also { reads++ } }
        val shaders = ShaderLibrary(storage, { listOf("default.frag", "default.json") }, Executor { it.run() }, { 0 })
        val perf = PerfCache(File(root, "perf.json"), { 0 }) { _, _ -> }
        val uploads = Uploads(root) { Long.MAX_VALUE }
        val files = FileLibrary(uploads, shaders, perf, { k -> assets.keys.filter { it.startsWith("$k/") }.map { it.substringAfter('/') } },
            { assets[it]?.byteInputStream().also { reads++ } }) { metadataReads++; mapOf("codec" to "video/avc", "width" to 1920, "height" to 1080, "fps" to 60, "warning" to "60 fps may drop frames") }
    }

    @Test fun measuredClassIsOnlyUsedForTheMatchingShaderSignature() {
        val r = Rig(temp.newFolder(), source)
        r.perf.put("default.frag", PerfCache.Entry(PerfCache.signature(source), ResolutionStep.S960, false, PerfClass.LIGHT, 20.0))
        r.files.refresh()
        val row = r.files.snapshot()["shaders"]!!.first { it["name"] == "default.frag" }
        assertEquals("light", row["class"]); assertEquals("Built-in title", row["title"])
        File(r.uploads.directory("shaders"), "default.frag").writeText(source + "\n// changed")
        r.files.refresh()
        val changed = r.files.snapshot()["shaders"]!!.first { it["name"] == "default.frag" }
        assertNull(changed["class"]); assertEquals("user", changed["origin"])
    }
    @Test fun scenesAreListedWithTheShadersAndMeasuredByVersion() {
        val r = Rig(temp.newFolder(), source)
        r.perf.put("mystify.scene", PerfCache.Entry(PerfCache.signature("scene:mystify:v1"), ResolutionStep.S960, false, PerfClass.LIGHT, 20.0))
        r.files.refresh()
        val shaders = r.files.snapshot()["shaders"]!!
        assertEquals(listOf("default.frag", "default.json", "mystify.scene", "starfield.scene"), shaders.map { it["name"] })
        val m = shaders.first { it["name"] == "mystify.scene" }
        assertEquals("scene", m["type"]); assertEquals("Mystify", m["title"]); assertEquals("light", m["class"])
        assertEquals(false, m["deletable"]); assertEquals(false, m["downloadable"]); assertEquals("builtin", m["origin"])
        assertNull(shaders.first { it["name"] == "starfield.scene" }["class"])
    }
    @Test fun repeatedStateInventoryReadsNeverReadAssetsOrVideoMetadata() {
        val r = Rig(temp.newFolder(), source)
        File(r.uploads.directory("videos"), "clip.mp4").writeText("fixture")
        r.files.refresh()
        val reads = r.reads; val meta = r.metadataReads
        repeat(1000) { r.files.snapshot() }
        assertEquals(reads, r.reads); assertEquals(meta, r.metadataReads)
    }
    @Test fun videoMetadataAndWarningAreCachedAcrossUnrelatedMutations() {
        val r = Rig(temp.newFolder(), source)
        val video = File(r.uploads.directory("videos"), "clip.mp4").apply { writeText("fixture") }
        r.files.refresh(); r.files.refresh()
        assertEquals(1, r.metadataReads)
        val info = r.files.snapshot()["videos"]!!.first()["video"] as Map<*, *>
        assertEquals(60, info["fps"]); assertNotNull(info["warning"])
        video.appendText("more bytes"); r.files.refresh(); assertEquals(2, r.metadataReads)
    }
    @Test fun bothBuiltinAndUserFilesHaveSizesAndDownloadExactBytes() {
        val r = Rig(temp.newFolder(), source)
        File(r.uploads.directory("texts"), "greeting.txt").writeText("Été")
        r.files.refresh()
        val row = r.files.snapshot()["texts"]!!.first()
        assertEquals(5L, row["size"]); assertEquals(true, row["deletable"])
        val out = ByteArrayOutputStream(); r.files.download("shaders", "default.frag").write(out)
        assertTrue(out.toString().endsWith(source))
        val fonts = r.files.snapshot()["fonts"]!!
        assertTrue(fonts.all { it["deletable"] == false && it["downloadable"] == false })
    }

    @Test fun unavailableMediaStorageStillAllowsBuiltinCatalogAndDownloads() {
        val r = Rig(temp.newFile("blocked-media-root"), source)
        r.files.refresh()
        assertTrue(r.files.snapshot()["shaders"]!!.any { it["name"] == "default.frag" })
        val out = ByteArrayOutputStream()
        r.files.download("shaders", "default.frag").write(out)
        assertTrue(out.toString().endsWith(source))
        try { r.uploads.directory("texts"); fail("Expected unavailable storage") }
        catch (e: HttpError) { assertEquals(507, e.status) }
    }
}
