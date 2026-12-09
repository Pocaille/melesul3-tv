package com.pocaille.mediaplayer.settings

import com.pocaille.mediaplayer.settings.SettingsStore.LoadResult
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService

class SettingsStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var io: ScheduledExecutorService
    private lateinit var dir: File

    @Before fun setUp() {
        io = Executors.newSingleThreadScheduledExecutor()
        dir = tmp.newFolder("MediaPlayer")
    }

    @After fun tearDown() { io.shutdownNow() }

    private fun store(delayMs: Long = 500) = SettingsStore(dir, io, delayMs)
    private fun f(name: String) = File(dir, name)
    private fun withShader(name: String) = SettingsJson.encode(
        Defaults.settings.copy(background = Defaults.settings.background.copy(shader = Settings.ShaderRef(name))))
    private fun shaderIn(file: String) = SettingsJson.decode(f(file).readText()).settings.background.shader.file

    @Test fun missingFileGivesDefaultsAndWritesThem() {
        val s = store()
        assertEquals(LoadResult.DEFAULTS, s.loadOrDefaults())
        assertEquals(Defaults.settings, s.current)
        s.flush()
        assertEquals(Defaults.settings, SettingsJson.decode(f("settings.json").readText()).settings)
    }

    @Test fun emptyFileGivesDefaultsAndIsLeftAlone() {
        f("settings.json").writeText("")
        val s = store()
        assertEquals(LoadResult.DEFAULTS, s.loadOrDefaults())
        assertEquals(Defaults.settings, s.current)
        s.flush()
        assertEquals("", f("settings.json").readText())
    }

    @Test fun truncatedFileFallsBackToBackup() {
        f("settings.json").writeText(withShader("a.frag").let { it.substring(0, it.length - 20) })
        f("settings.bak").writeText(withShader("b.frag"))
        val s = store()
        assertEquals(LoadResult.FROM_BACKUP, s.loadOrDefaults())
        assertEquals("b.frag", s.current.background.shader.file)
    }

    @Test fun truncatedFileAndBackupGiveDefaults() {
        f("settings.json").writeText("{\"menuCode\": \"12")
        f("settings.bak").writeText("{")
        val s = store()
        assertEquals(LoadResult.DEFAULTS, s.loadOrDefaults())
        assertEquals(Defaults.settings, s.current)
    }

    @Test fun badFieldsDoNotRejectTheFile() {
        f("settings.json").writeText("""{ "background": { "mode": 42, "shader": { "file": "crt-noise.frag" } }, "x": 1 }""")
        f("settings.bak").writeText(withShader("b.frag"))
        val s = store()
        assertEquals(LoadResult.OK, s.loadOrDefaults())
        assertEquals("crt-noise.frag", s.current.background.shader.file)
        assertEquals("shader", s.current.background.mode)
    }

    @Test fun interruptedWriteLeavesTmpAndIsHarmless() {
        // power cut while writing: half a temp file next to the good settings.json
        f("settings.json").writeText(withShader("good.frag"))
        f("settings.json.tmp").writeText(withShader("new.frag").take(30))
        val s = store()
        assertEquals(LoadResult.OK, s.loadOrDefaults())
        assertEquals("good.frag", s.current.background.shader.file)
        // the next save goes through and takes the temp file away
        s.update("test") { it.copy(menuCode = "4321") }
        s.flush()
        assertFalse(f("settings.json.tmp").exists())
        assertEquals("4321", SettingsJson.decode(f("settings.json").readText()).settings.menuCode)
        assertEquals("good.frag", shaderIn("settings.bak"))
    }

    @Test fun interruptedWriteWithoutSettingsJsonUsesBackup() {
        f("settings.json.tmp").writeText(withShader("new.frag").take(30))
        f("settings.bak").writeText(withShader("old.frag"))
        val s = store()
        assertEquals(LoadResult.FROM_BACKUP, s.loadOrDefaults())
        assertEquals("old.frag", s.current.background.shader.file)
    }

    @Test fun backupIsTheLastValidFile() {
        f("settings.json").writeText(withShader("a.frag"))
        val s = store()
        s.loadOrDefaults()
        s.update("test") { it.copy(background = it.background.copy(shader = Settings.ShaderRef("b.frag"))) }
        s.flush()
        assertEquals("b.frag", shaderIn("settings.json"))
        assertEquals("a.frag", shaderIn("settings.bak"))
        s.update("test") { it.copy(background = it.background.copy(shader = Settings.ShaderRef("c.frag"))) }
        s.flush()
        assertEquals("b.frag", shaderIn("settings.bak"))
        // someone breaks settings.json: the backup must not be replaced by the broken file
        f("settings.json").writeText("{ broken")
        s.update("test") { it.copy(background = it.background.copy(shader = Settings.ShaderRef("d.frag"))) }
        s.flush()
        assertEquals("d.frag", shaderIn("settings.json"))
        assertEquals("b.frag", shaderIn("settings.bak"))
    }

    @Test fun listenersGetOldAndNewClampedState() {
        val s = store()
        s.loadOrDefaults()
        val seen = mutableListOf<Pair<Settings, Settings>>()
        s.addListener { old, new -> seen += old to new }
        s.update("test") { it.copy(background = it.background.copy(video = Settings.VideoRef("v.mp4", 9f))) }
        assertEquals(1, seen.size)
        assertEquals(Defaults.settings, seen[0].first)
        assertEquals(1f, seen[0].second.background.video.volume)
        assertEquals(seen[0].second, s.current)
        s.update("test") { it }                           // no change: nobody is woken up
        s.update("test") { it.copy(background = it.background.copy(mode = "bogus")) } // rejected -> same state
        assertEquals(1, seen.size)
    }

    @Test fun saveIsDelayedAndCoalesced() {
        f("settings.json").writeText(withShader("a.frag"))
        val s = store(500)
        s.loadOrDefaults()
        s.update("test") { it.copy(menuCode = "1111") }
        Thread.sleep(150)
        s.update("test") { it.copy(menuCode = "2222") }
        Thread.sleep(150)
        assertEquals("0000", SettingsJson.decode(f("settings.json").readText()).settings.menuCode)
        Thread.sleep(600)
        assertEquals("2222", SettingsJson.decode(f("settings.json").readText()).settings.menuCode)
        assertTrue(f("settings.bak").exists())
    }

    @Test fun reloadSeesAHandEditedField() {
        val s = store()
        s.loadOrDefaults()
        s.flush()
        f("settings.json").writeText(f("settings.json").readText().replace("\"default.frag\"", "\"plasma.frag\""))
        val again = store()
        assertEquals(LoadResult.OK, again.loadOrDefaults())
        assertEquals("plasma.frag", again.current.background.shader.file)
    }
}
