package com.pocaille.mediaplayer.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class StorageTest {
    @get:Rule val tmp = TemporaryFolder()

    private val assets = mapOf(
        "shaders/default.frag" to "// builtin default",
        "shaders/plasma.frag" to "// builtin plasma",
    )

    private fun storage(a: Map<String, String> = assets) =
        Storage(File(tmp.root, "MediaPlayer")) { path -> a[path]?.byteInputStream() }

    @Test fun createsTheFolders() {
        val s = storage()
        assertTrue(s.ensureDirs())
        for (d in listOf("shaders", "videos", "images", "texts", "fonts", "logs")) assertTrue(File(s.root, d).isDirectory)
        assertTrue(s.ensureDirs()) // second time: nothing to do
    }

    @Test fun missingRootIsReported() {
        val blocker = File(tmp.root, "blocker").apply { writeText("x") }
        assertFalse(Storage(File(blocker, "MediaPlayer")) { null }.ensureDirs())
    }

    @Test fun shaderLookupOrder() {
        val s = storage().apply { ensureDirs() }
        assertEquals("// builtin plasma", s.shader("plasma.frag").text)
        assertEquals(Storage.Origin.BUILTIN, s.shader("plasma.frag").origin)
        File(s.shadersDir, "plasma.frag").writeText("// user plasma")
        assertEquals(Storage.Origin.USER, s.shader("plasma.frag").origin)
        assertEquals("// user plasma", s.shader("plasma.frag").text)
    }

    @Test fun missingEmptyOrBadNamesGiveTheDefault() {
        val s = storage().apply { ensureDirs() }
        File(s.shadersDir, "empty.frag").writeText("  \n")
        for (n in listOf("gone.frag", "empty.frag", "../settings.json", "")) {
            val src = s.shader(n)
            assertEquals("default.frag", src.name)
            assertEquals("// builtin default", src.text)
        }
    }

    @Test fun embeddedDefaultWhenAssetIsGone() {
        val src = storage(emptyMap()).defaultShader()
        assertEquals(Storage.Origin.EMBEDDED, src.origin)
        assertTrue(src.text.contains("iPhase"))
        assertFalse(src.text.contains("43758"))
    }

    @Test fun videoMustExistAndNotBeEmpty() {
        val s = storage().apply { ensureDirs() }
        assertNull(s.video("loop.mp4"))
        File(s.videosDir, "loop.mp4").writeText("")
        assertNull(s.video("loop.mp4"))
        File(s.videosDir, "loop.mp4").writeText("data")
        assertEquals("loop.mp4", s.video("loop.mp4")?.name)
        assertNull(s.video("../videos/loop.mp4"))
    }

    @Test fun builtinShadersFollowTheFp16Rules() {
        val dir = File("../shaders").takeIf { it.isDirectory } ?: File("shaders")
        val files = dir.listFiles { f -> f.name.endsWith(".frag") }.orEmpty()
        assertTrue("no shader found in $dir", files.any { it.name == "default.frag" })
        for (f in files) {
            val code = f.readLines().filterNot { it.trimStart().startsWith("//") }.joinToString("\n")
            assertFalse("${f.name}: big-constant hash", code.contains("43758"))
            assertFalse("${f.name}: exact float equality", Regex("""[0-9.)]\s*[=!]=\s*[-0-9.(]""").containsMatchIn(code))
            assertTrue("${f.name}: motion should use iPhase", code.contains("iPhase"))
        }
    }
}
