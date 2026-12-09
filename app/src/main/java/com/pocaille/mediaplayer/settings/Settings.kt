package com.pocaille.mediaplayer.settings

/**
 * Every setting of the box (PLAN.md 8.3), immutable. Change it with SettingsStore.update { it.copy(...) }:
 * the store validates and clamps the result. Default values = state of a box without settings.json.
 * No presets (PLAN.md 1, "Presets"): every variant is a look of its own.
 */
data class Settings(
    val schema: Int = Defaults.SCHEMA,
    val menuCode: String = "0000",
    val output: Output = Output(),
    val background: Background = Background(),
    val render: Render = Render(),
    val text: Text = Text(),
    val image: Image = Image(),
    val debug: Debug = Debug(),
) {
    data class Pct2(val x: Float = 0f, val y: Float = 0f)

    data class Output(
        val profile: String = "auto",                 // Defaults.PROFILES
        val safeMarginPct: Pct2 = Pct2(5f, 5f),
    )

    data class Background(
        val mode: String = "shader",                  // Defaults.BACKGROUND_MODES
        val shader: ShaderRef = ShaderRef(),
        val video: VideoRef = VideoRef(),
        val playlist: Playlist = Playlist(),
        /** Fade out and in (each side) for a look or video chosen by hand: menu, panel, API. Playlist and loops keep playlist.fadeMs, which also caps it (fadeMs 0 = no fade). */
        val manualFadeMs: Int = Defaults.MANUAL_FADE_MS,
    )

    data class ShaderRef(val file: String = Defaults.DEFAULT_SHADER)
    data class VideoRef(val file: String = "loop.mp4", val volume: Float = 0.8f)

    data class Playlist(
        val items: List<PlaylistItem> = emptyList(),
        val intervalSec: Int = 60,
        val shuffle: Boolean = false,
        val fadeMs: Int = 600,
    )

    sealed class PlaylistItem {
        data class File(val file: String) : PlaylistItem()
        data class Scene(val id: String) : PlaylistItem()
    }

    data class Render(
        val adaptive: Boolean = true,
        val maxStep: String = "960x540",              // Defaults.STEPS
        val minStep: String = "320x180",
        val filter: String = "auto",                  // Defaults.FILTERS
    )

    data class Text(
        val enabled: Boolean = false,
        val source: String = "fixed",                 // Defaults.TEXT_SOURCES
        val fixed: String = "MELESUL3.TV",
        val listFiles: List<String> = listOf("phrases.txt"),
        val intervalSec: Int = 8,
        val shuffle: Boolean = true,
        val font: String = "builtin:pixel",
        val sizePct: Float = 8f,
        val color: String = "#FFFFFF",
        val opacity: Float = 1f,
        val anchor: String = "bottom-center",         // Defaults.ANCHORS
        val offsetPct: Pct2 = Pct2(),
        val outline: Boolean = true,
    )

    data class Image(
        val enabled: Boolean = false,
        val file: String = "logo.png",
        val scalePct: Float = 30f,
        val opacity: Float = 1f,
        val anchor: String = "center",
        val offsetPct: Pct2 = Pct2(),
    )

    data class Debug(val showStats: Boolean = false)
}
