package com.pocaille.mediaplayer.settings

/** Allowed values and bounds used by SettingsJson to validate settings.json field by field. */
object Defaults {
    const val SCHEMA = 2
    const val DEFAULT_SHADER = "default.frag"
    val settings = Settings()

    val PROFILES = listOf("auto", "hdmi", "crt-ntsc", "crt-pal")
    val BACKGROUND_MODES = listOf("shader", "video", "playlist")
    /** Resolution ladder, biggest first: integer divisions of 1080p (PLAN.md 2 and 12). */
    val STEPS = listOf("960x540", "640x360", "480x270", "320x180")
    val FILTERS = listOf("auto", "nearest", "linear")
    val TEXT_SOURCES = listOf("fixed", "list")
    val ANCHORS = listOf(
        "top-left", "top-center", "top-right",
        "center-left", "center", "center-right",
        "bottom-left", "bottom-center", "bottom-right",
    )

    val SAFE_MARGIN_PCT = 0f..20f
    val OFFSET_PCT = -50f..50f
    val UNIT = 0f..1f
    val PLAYLIST_INTERVAL_SEC = 5..86_400
    val FADE_MS = 0..5_000
    const val MANUAL_FADE_MS = 150
    val TEXT_INTERVAL_SEC = 1..3_600
    val TEXT_SIZE_PCT = 1f..50f
    val IMAGE_SCALE_PCT = 1f..100f
    const val MAX_PLAYLIST_ITEMS = 200
    const val MAX_LIST_FILES = 50
    const val MAX_FIXED_TEXT = 500

    private val FILE_NAME = Regex("""[A-Za-z0-9][A-Za-z0-9 ._()+-]{0,127}""")
    private val ID = Regex("""[a-z0-9][a-z0-9-]{0,39}""")
    private val COLOR = Regex("""#([0-9A-Fa-f]{6}|[0-9A-Fa-f]{8})""")
    private val MENU_CODE = Regex("""[0-9]{4,8}""")

    /** A plain file name inside one of the box folders: no path, no "..", no hidden file. */
    fun isFileName(s: String) = FILE_NAME.matches(s) && !s.contains("..")
    fun isId(s: String) = ID.matches(s)
    fun isColor(s: String) = COLOR.matches(s)
    fun isMenuCode(s: String) = MENU_CODE.matches(s)
    /** "builtin:<id>" or a file of fonts/. */
    fun isFont(s: String) = if (s.startsWith("builtin:")) isId(s.removePrefix("builtin:")) else isFileName(s)

    /** "960x540" -> (960, 540); null if not on the ladder. */
    fun stepSize(step: String): Pair<Int, Int>? =
        if (step in STEPS) step.split('x').let { it[0].toInt() to it[1].toInt() } else null
}
