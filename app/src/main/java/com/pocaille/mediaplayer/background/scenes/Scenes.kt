package com.pocaille.mediaplayer.background.scenes

import com.pocaille.mediaplayer.render.Filter
import com.pocaille.mediaplayer.render.GlScene
import com.pocaille.mediaplayer.render.ResolutionStep
import com.pocaille.mediaplayer.render.ShaderMeta

/**
 * The geometry scenes built into the app (PLAN.md 4.4, T11). In the library, the menu, the settings and
 * the playlist a scene is a shader named `<id>.scene` (built-in, not uploadable, not deletable);
 * a playlist item `{ "scene": "<id>" }` means the same. No parameter, no preset.
 */
data class SceneDef(val id: String, val title: String, val loopSeconds: Float, val version: Int, val create: () -> GlScene) {
    val fileName get() = id + Scenes.EXT
    val meta get() = ShaderMeta(title, loopSeconds, Filter.LINEAR, ResolutionStep.S960)
    /** Key of perf.json: a new version of the scene code is measured again. */
    val signatureText get() = "scene:$id:v$version"
}

object Scenes {
    const val EXT = ".scene"
    val all = listOf(
        SceneDef("mystify", "Mystify", 90f, 1) { Mystify() },
        SceneDef("starfield", "Starfield", 60f, 1) { Starfield() },
    )

    fun byFile(name: String): SceneDef? = all.firstOrNull { it.fileName == name }
    fun fileOf(id: String) = id + EXT
    fun isScene(name: String) = name.endsWith(EXT)
}
