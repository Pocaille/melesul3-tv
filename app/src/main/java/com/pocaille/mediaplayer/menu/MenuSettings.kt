package com.pocaille.mediaplayer.menu

import com.pocaille.mediaplayer.settings.Defaults
import com.pocaille.mediaplayer.settings.Settings
import kotlin.math.roundToInt

/** Immutable catalog filled off the UI thread. File names are setting values; titles are display only. */
data class MenuCatalog(val shaders: List<Pair<String, String>> = emptyList(), val videos: List<String> = emptyList(),
                       val texts: List<String> = emptyList(), val images: List<String> = emptyList())

object MenuSettings {
    /** Labels are shown as written (pixel font, 13 characters at most before the value column). */
    fun rows(s: Settings, c: MenuCatalog): List<MenuRow> = listOf(
        MenuRow("mode", "BACKGROUND", s.background.mode, true),
        MenuRow("shader", "SHADER", c.shaders.firstOrNull { it.first == s.background.shader.file }?.second ?: s.background.shader.file, true),
        MenuRow("video", "VIDEO", s.background.video.file, true),
        MenuRow("volume", "VOLUME", "${(s.background.video.volume * 100).roundToInt()}%", true),
        MenuRow("interval", "INTERVAL", "${s.background.playlist.intervalSec} s", true),
        MenuRow("shuffle", "SHUFFLE", if (s.background.playlist.shuffle) "On" else "Off", true),
        MenuRow("text", "TEXT", if (s.text.enabled) s.text.source else "off", true),
        MenuRow("text-list", "TEXT LIST", s.text.listFiles.joinToString(", "), true),
        MenuRow("text-size", "TEXT SIZE", "${s.text.sizePct.roundToInt()}%", true),
        MenuRow("text-position", "TEXT ANCHOR", s.text.anchor, true),
        MenuRow("image", "IMAGE", if (s.image.enabled) s.image.file else "off", true),
        MenuRow("output", "OUTPUT", s.output.profile, true),
        MenuRow("margins", "SAFE MARGINS", "${s.output.safeMarginPct.x.roundToInt()}% / ${s.output.safeMarginPct.y.roundToInt()}%", true),
        MenuRow("wifi", "WI-FI…"), MenuRow("identify", "SHOW ADDRESS"), MenuRow("close", "CLOSE"),
    )

    private fun cycle(values: List<String>, current: String, direction: Int): String {
        if (values.isEmpty()) return current
        val index = values.indexOf(current)
        return values[Math.floorMod(if (index < 0) { if (direction > 0) 0 else values.lastIndex } else index + direction, values.size)]
    }

    /** Steps of 10 %, from the nearest step: 0.83 + 1 step = 0.9. */
    fun volumeStep(v: Float, direction: Int): Float = ((v * 10).roundToInt() + direction).coerceIn(0, 10) / 10f

    fun change(s: Settings, catalog: MenuCatalog, id: String, direction: Int): Settings {
        val b = s.background; val t = s.text
        return when (id) {
            "mode" -> s.copy(background = b.copy(mode = cycle(Defaults.BACKGROUND_MODES, b.mode, direction)))
            "shader" -> s.copy(background = b.copy(shader = Settings.ShaderRef(cycle(catalog.shaders.map { it.first }, b.shader.file, direction))))
            "video" -> s.copy(background = b.copy(video = b.video.copy(file = cycle(catalog.videos, b.video.file, direction))))
            "volume" -> s.copy(background = b.copy(video = b.video.copy(volume = volumeStep(b.video.volume, direction))))
            "interval" -> s.copy(background = b.copy(playlist = b.playlist.copy(intervalSec = (b.playlist.intervalSec + 5 * direction).coerceIn(Defaults.PLAYLIST_INTERVAL_SEC))))
            "shuffle" -> s.copy(background = b.copy(playlist = b.playlist.copy(shuffle = !b.playlist.shuffle)))
            "text" -> cycle(listOf("off", "fixed", "list"), if (t.enabled) t.source else "off", direction).let {
                s.copy(text = t.copy(enabled = it != "off", source = if (it == "off") t.source else it))
            }
            "text-list" -> s.copy(text = t.copy(listFiles = listOf(cycle(catalog.texts, t.listFiles.firstOrNull().orEmpty(), direction))))
            "text-size" -> s.copy(text = t.copy(sizePct = (t.sizePct + direction).coerceIn(Defaults.TEXT_SIZE_PCT)))
            "text-position" -> s.copy(text = t.copy(anchor = cycle(Defaults.ANCHORS, t.anchor, direction)))
            "image" -> cycle(listOf("off") + catalog.images, if (s.image.enabled) s.image.file else "off", direction).let {
                s.copy(image = s.image.copy(enabled = it != "off", file = if (it == "off") s.image.file else it))
            }
            "output" -> s.copy(output = s.output.copy(profile = cycle(Defaults.PROFILES, s.output.profile, direction)))
            "margins" -> s.copy(output = s.output.copy(safeMarginPct = Settings.Pct2(
                (s.output.safeMarginPct.x + direction).coerceIn(Defaults.SAFE_MARGIN_PCT),
                (s.output.safeMarginPct.y + direction).coerceIn(Defaults.SAFE_MARGIN_PCT))))
            else -> s
        }
    }
}
