package com.pocaille.mediaplayer.background

import android.view.ViewGroup
import com.pocaille.mediaplayer.background.scenes.Scenes
import com.pocaille.mediaplayer.render.FrameStats
import com.pocaille.mediaplayer.settings.Settings

/** One kind of background in the BackgroundHost (PLAN.md 4.1, 8.2). UI thread only. */
interface Background {
    fun attach(host: ViewGroup)
    fun detach()
    fun onSettings(old: Settings, new: Settings)
    fun onPause()
    fun onResume()
    val stats: FrameStats?
}

/** What the controller shows. A scene (geometry look drawn in Kotlin, T11) goes by the name `<id>.scene`. */
sealed class BackgroundSpec {
    data class Frag(val file: String) : BackgroundSpec()
    data class Scene(val id: String) : BackgroundSpec()
    data class Video(val file: String) : BackgroundSpec()

    /** Name in the library and in the playlist: the file, or `<id>.scene`. */
    val label get() = when (this) { is Frag -> file; is Scene -> Scenes.fileOf(id); is Video -> file }

    companion object {
        /** A playlist file item: .frag = shader, .scene = scene, anything else = video of videos/. */
        fun ofFile(file: String): BackgroundSpec = when {
            file.endsWith(".frag") -> Frag(file)
            Scenes.isScene(file) -> Scene(file.removeSuffix(Scenes.EXT))
            else -> Video(file)
        }
        /** background.shader.file: a .frag or a `<id>.scene`. */
        fun ofShader(file: String): BackgroundSpec = if (Scenes.isScene(file)) Scene(file.removeSuffix(Scenes.EXT)) else Frag(file)
    }
}
