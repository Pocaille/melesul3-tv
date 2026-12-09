package com.pocaille.mediaplayer.background

import com.pocaille.mediaplayer.core.Storage
import com.pocaille.mediaplayer.render.Filter
import com.pocaille.mediaplayer.render.ResolutionStep
import com.pocaille.mediaplayer.render.ShaderMeta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ShaderLibraryTest {
    @get:Rule val tmp = TemporaryFolder()

    private val assets = mapOf(
        "shaders/default.frag" to "// builtin default iPhase",
        "shaders/plasma.frag" to "// builtin plasma iPhase",
        "shaders/Zebra.frag" to "// builtin zebra iPhase",
        "shaders/plasma.json" to """{ "title": "Plasma", "loopSeconds": 20, "filter": "nearest", "maxStep": "640x360" }""",
    )

    private fun library(): Pair<ShaderLibrary, Storage> {
        val st = Storage(File(tmp.root, "MediaPlayer")) { path -> assets[path]?.byteInputStream() }
        st.ensureDirs()
        val names = { assets.keys.map { it.removePrefix("shaders/") } }
        return ShaderLibrary(st, names, { it.run() }, { 12_345L }) to st
    }

    // ------------------------------------------------------------------ fiche .json

    @Test fun absentSheetGivesDefaults() {
        val (m, problems) = ShaderLibrary.parseMeta("eb-giygas.frag", null)
        assertEquals(ShaderMeta("eb-giygas", 60f, Filter.LINEAR, ResolutionStep.S960), m)
        assertTrue(problems.isEmpty())
    }

    @Test fun fullSheetIsRead() {
        val (m, problems) = ShaderLibrary.parseMeta("x.frag", """{"title":" Pixel Tunnel ","loopSeconds":20,"filter":"nearest","maxStep":"320x180","extra":1}""")
        assertEquals(ShaderMeta("Pixel Tunnel", 20f, Filter.NEAREST, ResolutionStep.S320), m)
        assertTrue("unknown fields are ignored: $problems", problems.isEmpty())
    }

    @Test fun truncatedSheetGivesDefaultsAndOneProblem() {
        val (m, problems) = ShaderLibrary.parseMeta("x.frag", """{"title":"Clouds","loopSec""")
        assertEquals(ShaderMeta("x"), m)
        assertEquals(1, problems.size)
        assertTrue(problems[0], problems[0].startsWith("unreadable"))
        assertEquals(ShaderMeta("x"), ShaderLibrary.parseMeta("x.frag", "").first)
        assertEquals(ShaderMeta("x"), ShaderLibrary.parseMeta("x.frag", "[1, 2]").first)
    }

    @Test fun wrongFieldsFallBackOneByOne() {
        val (m, problems) = ShaderLibrary.parseMeta("x.frag",
            """{"title": 12, "loopSeconds": "long", "filter": "bicubic", "maxStep": "1920x1080"}""")
        assertEquals(ShaderMeta("x"), m)
        assertEquals(problems.toString(), 4, problems.size)
        val (m2, _) = ShaderLibrary.parseMeta("x.frag", """{"title": "Ok", "loopSeconds": 0.2, "filter": "nearest"}""")
        assertEquals(ShaderMeta("Ok", 1f, Filter.NEAREST, ResolutionStep.S960), m2)  // loop clamped
        assertEquals(600f, ShaderLibrary.parseMeta("x.frag", """{"loopSeconds": 99999}""").first.loopSeconds)
        assertEquals("x", ShaderLibrary.parseMeta("x.frag", """{"title": "   "}""").first.title)
        assertEquals(ShaderMeta.MAX_TITLE, ShaderLibrary.parseMeta("x.frag", """{"title": "${"a".repeat(300)}"}""").first.title.length)
    }

    // ------------------------------------------------------------------ library

    @Test fun scanListsBuiltinAndBoxSortedAndBoxWins() {
        val (lib, st) = library()
        File(st.shadersDir, "plasma.frag").writeText("// box plasma iPhase")
        File(st.shadersDir, "my-look.frag").writeText("// box look iPhase")
        File(st.shadersDir, "my-look.json").writeText("""{"title":"My look","maxStep":"480x270"}""")
        File(st.shadersDir, "notes.txt").writeText("not a shader")
        val e = lib.scan()
        assertEquals(listOf("default.frag", "my-look.frag", "mystify.scene", "plasma.frag", "starfield.scene", "Zebra.frag"), e.map { it.name })
        assertEquals(Storage.Origin.USER, e[3].origin)
        assertEquals("plasma", e[3].meta.title)           // the box file has no sheet: built-in sheet not mixed in
        assertEquals("Starfield", e[4].meta.title)
        assertEquals("My look", e[1].meta.title)
        assertEquals(ResolutionStep.S480, e[1].meta.maxStep)
    }

    @Test fun builtinSheetIsUsed() {
        val (lib, _) = library()
        val l = lib.load("plasma.frag")
        assertEquals("// builtin plasma iPhase", l.source)
        assertEquals(ShaderMeta("Plasma", 20f, Filter.NEAREST, ResolutionStep.S640), l.meta)
    }

    @Test fun scenesLoadWithoutAFile() {
        val (lib, st) = library()
        File(st.shadersDir, "starfield.scene").writeText("not read")
        val l = lib.load("starfield.scene")
        assertTrue(l.playable); assertNull(l.source)
        assertEquals("starfield", l.scene?.id); assertEquals(Storage.Origin.BUILTIN, l.origin)
        assertEquals(com.pocaille.mediaplayer.render.PerfCache.signature("scene:starfield:v1"), l.signature)
        val gone = lib.load("nebula.scene")
        assertTrue(!gone.playable); assertNull(gone.signature)
        assertEquals(1, lib.scan().count { it.name == "starfield.scene" })
    }

    @Test fun missingFileHasNoSource() {
        val (lib, _) = library()
        val l = lib.load("gone.frag")
        assertNull(l.source); assertNull(l.origin)
        assertNull(lib.load("../settings.json").source)
    }

    @Test fun compileErrorIsKeptAndJournaledOnce() {
        val (lib, st) = library()
        lib.recordResult("broken.frag", "0:3: L0002: Undeclared variable 'x'")
        lib.recordResult("broken.frag", "0:3: L0002: Undeclared variable 'x'")
        assertEquals("0:3: L0002: Undeclared variable 'x'", lib.error("broken.frag"))
        val log = File(st.logsDir, "shaders.log").readText()
        assertEquals(1, Regex("broken.frag").findAll(log).count())
        assertTrue(log, log.contains("[uptime 12.3 s] broken.frag: 0:3: L0002"))
        lib.recordResult("broken.frag", null)               // fixed and rebuilt
        assertNull(lib.error("broken.frag"))
    }
}
