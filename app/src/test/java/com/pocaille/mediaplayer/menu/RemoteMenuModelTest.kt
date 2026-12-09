package com.pocaille.mediaplayer.menu

import com.pocaille.mediaplayer.settings.Settings
import com.pocaille.mediaplayer.settings.SettingsStore
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.Executors

class RemoteMenuModelTest {
    @get:Rule val tmp = TemporaryFolder()
    private val rows = listOf(MenuRow("shader", "Shader", "Plasma", true), MenuRow("wifi", "Wi-Fi…"))
    private fun model() = RemoteMenuModel().apply { open(this@RemoteMenuModelTest.rows, 0) }

    @Test fun movementWrapsInBothDirections() {
        val m = model(); m.key(MenuKey.UP, 10); assertEquals(1, m.selected)
        m.key(MenuKey.DOWN, 20); assertEquals(0, m.selected)
        repeat(2) { m.key(MenuKey.DOWN, 30) }; assertEquals(0, m.selected)
    }
    @Test fun heldArrowsAreNotDebounced() {
        val m = model()
        repeat(10) { assertEquals(RemoteMenuModel.Effect.Change("shader", 1), m.key(MenuKey.RIGHT, it * 50L)) }
        assertEquals(RemoteMenuModel.Effect.Change("shader", -1), m.key(MenuKey.LEFT, 600))
    }
    @Test fun actionsAndSubscreensRestoreTheParentSelection() {
        val m = model(); m.key(MenuKey.DOWN, 1)
        assertEquals(RemoteMenuModel.Effect.Activate("wifi"), m.key(MenuKey.OK, 2))
        m.push(RemoteMenuModel.Screen.WIFI, listOf(MenuRow("refresh", "Refresh")))
        m.push(RemoteMenuModel.Screen.NETWORK, listOf(MenuRow("connect", "Connect")))
        assertEquals(RemoteMenuModel.Effect.Back, m.key(MenuKey.BACK, 3))
        assertEquals(RemoteMenuModel.Screen.WIFI, m.screen)
        m.key(MenuKey.BACK, 4); assertEquals(1, m.selected)
        assertEquals(RemoteMenuModel.Screen.MAIN, m.screen)
        assertEquals(RemoteMenuModel.Effect.Closed, m.key(MenuKey.BACK, 5)); assertFalse(m.isOpen)
    }
    @Test fun refreshPreservesSelectedNetworkById() {
        val m = model(); m.key(MenuKey.DOWN, 1)
        m.replace(listOf(MenuRow("new", "New")) + rows)
        assertEquals(2, m.selected)
        m.replace(emptyList()); assertEquals(0, m.selected)
        assertEquals(RemoteMenuModel.Effect.None, m.key(MenuKey.OK, 2))
    }
    @Test fun autoCloseUsesOnlyKeysNotBackgroundRefreshes() {
        val m = model(); m.key(MenuKey.OTHER, 1_000)
        m.replace(rows); assertFalse(m.expire(30_999)); assertTrue(m.expire(31_000))
        assertFalse(m.expire(62_000))
    }
    @Test fun closedMenuCannotNavigateOrActivate() {
        val m = model(); m.close()
        assertEquals(RemoteMenuModel.Effect.None, m.key(MenuKey.OK, 1))
        m.open(rows, 2); assertEquals(0, m.selected)
    }
    @Test fun settingEffectUsesTheActualStoreAndShaderFileNotTitle() {
        val io = Executors.newSingleThreadScheduledExecutor()
        try {
            val store = SettingsStore(tmp.newFolder(), io)
            val catalog = MenuCatalog(shaders = listOf("default.frag" to "Default", "plasma.frag" to "Plasma"))
            val m = RemoteMenuModel().apply { open(MenuSettings.rows(store.current, catalog), 0) }
            m.key(MenuKey.DOWN, 1)
            val effect = m.key(MenuKey.RIGHT, 2) as RemoteMenuModel.Effect.Change
            store.update("remote") { MenuSettings.change(it, catalog, effect.id, effect.direction) }
            assertEquals("plasma.frag", store.current.background.shader.file)
            assertEquals("Plasma", MenuSettings.rows(store.current, catalog)[1].value)
            store.flush()
        } finally { io.shutdownNow() }
    }
    @Test fun everySettingHasAnEffectAndAllNineAnchorsAreReachable() {
        val c = MenuCatalog(listOf("default.frag" to "Default", "b.frag" to "B"), listOf("b.mp4"), listOf("b.txt"), listOf("b.png"))
        val s = Settings()
        MenuSettings.rows(s, c).filter { it.adjustable }.forEach {
            assertNotEquals(it.id, s, MenuSettings.change(s, c, it.id, 1))
        }
        var current = s
        val anchors = mutableSetOf<String>()
        repeat(9) { current = MenuSettings.change(current, c, "text-position", 1); anchors += current.text.anchor }
        assertEquals(9, anchors.size)
    }
    @Test fun valuesClampAndEmptyCatalogDoesNotInventFiles() {
        val s = Settings(); val c = MenuCatalog()
        var current = s
        repeat(100) { current = MenuSettings.change(current, c, "margins", -1) }
        assertEquals(0f, current.output.safeMarginPct.x)
        assertEquals(s.background.shader, MenuSettings.change(s, c, "shader", 1).background.shader)
    }
    @Test fun videoVolumeStepsByTenPercentAndClamps() {
        val c = MenuCatalog()
        var current = Settings()
        assertEquals("80%", MenuSettings.rows(current, c).first { it.id == "volume" }.value)
        repeat(20) { current = MenuSettings.change(current, c, "volume", -1) }
        assertEquals(0f, current.background.video.volume)
        current = MenuSettings.change(current, c, "volume", 1)
        assertEquals(0.1f, current.background.video.volume, 1e-6f)
        repeat(20) { current = MenuSettings.change(current, c, "volume", 1) }
        assertEquals(1f, current.background.video.volume)
        assertEquals(0.9f, MenuSettings.volumeStep(0.83f, 1), 1e-6f)
    }
}
