package com.pocaille.mediaplayer.settings

import com.pocaille.mediaplayer.settings.Settings.PlaylistItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsJsonTest {

    /** The example of PLAN.md 8.3, verbatim. */
    private val schema83 = """
{
  "schema": 2,
  "menuCode": "0000",
  "output": { "profile": "auto", "safeMarginPct": { "x": 5, "y": 5 } },
  "background": {
    "mode": "playlist",
    "shader": { "file": "eb-giygas.frag" },
    "video":  { "file": "loop.mp4", "volume": 0.8 },
    "playlist": {
      "items": [ { "file": "eb-kraken.frag" }, { "scene": "starfield" } ],
      "intervalSec": 60, "shuffle": false, "fadeMs": 600
    },
    "manualFadeMs": 150
  },
  "render": { "adaptive": true, "maxStep": "960x540", "minStep": "320x180", "filter": "auto" },
  "text": {
    "enabled": true, "source": "list", "fixed": "MELESUL3", "listFiles": ["phrases.txt"],
    "intervalSec": 8, "shuffle": true,
    "font": "builtin:pixel", "sizePct": 8, "color": "#FFFFFF", "opacity": 1.0,
    "anchor": "bottom-center", "offsetPct": { "x": 0, "y": 0 }, "outline": true
  },
  "image": {
    "enabled": false, "file": "logo.png", "scalePct": 30, "opacity": 1.0,
    "anchor": "center", "offsetPct": { "x": 0, "y": 0 }
  },
  "debug": { "showStats": false }
}"""

    /** Generic tree with every number as Double, to compare two JSON texts by content. */
    private fun canon(v: Any?): Any? = when (v) {
        is Map<*, *> -> v.entries.associate { it.key to canon(it.value) }
        is List<*> -> v.map { canon(it) }
        is Number -> v.toDouble()
        else -> v
    }

    @Test fun schema83RoundTripsWithoutLoss() {
        val d = SettingsJson.decode(schema83)
        assertEquals(emptyList<String>(), d.problems)
        val s = d.settings
        assertEquals("playlist", s.background.mode)
        assertEquals("eb-giygas.frag", s.background.shader.file)
        assertEquals(0.8f, s.background.video.volume)
        assertEquals(listOf(PlaylistItem.File("eb-kraken.frag"), PlaylistItem.Scene("starfield")), s.background.playlist.items)
        assertEquals("list", s.text.source)
        assertEquals("MELESUL3", s.text.fixed)
        assertTrue(s.text.enabled)
        // every field of the example comes back, with the same value
        val written = SettingsJson.encode(s)
        assertEquals(canon(SettingsJson.parse(schema83)), canon(SettingsJson.parse(written)))
        assertEquals(s, SettingsJson.decode(written).settings)
    }

    @Test fun defaultsRoundTrip() {
        val d = SettingsJson.decode(SettingsJson.encode(Defaults.settings))
        assertEquals(emptyList<String>(), d.problems)
        assertEquals(Defaults.settings, d.settings)
        assertEquals("shader", d.settings.background.mode)
        assertEquals(Defaults.DEFAULT_SHADER, d.settings.background.shader.file)
        assertEquals("960x540", d.settings.render.maxStep) // 16:9, not the 720x576 of v1
    }

    @Test fun emptyObjectGivesDefaults() {
        val d = SettingsJson.decode("{}")
        assertEquals(Defaults.settings, d.settings)
        assertTrue(d.problems.isEmpty())
    }

    @Test fun brokenTextIsRejected() {
        for (bad in listOf("", "   ", "{", schema83.substring(0, schema83.length / 2), "[1,2]", "\"text\"",
                "{\"a\":1}}", "{\"a\":01x}", "{'a':1}", "nul")) {
            try {
                SettingsJson.decode(bad)
                throw AssertionError("accepted: <$bad>")
            } catch (e: SettingsJson.JsonException) {
                // expected
            }
        }
    }

    @Test fun wrongTypesFallBackFieldByField() {
        val d = SettingsJson.decode("""{
            "menuCode": 0000,
            "output": "hdmi",
            "background": { "mode": 3, "shader": { "file": "plasma.frag" }, "video": { "volume": "loud" } },
            "render": { "adaptive": "yes", "maxStep": "640x360" },
            "text": { "enabled": 1, "sizePct": "12", "fixed": "HELLO", "listFiles": "phrases.txt" },
            "debug": { "showStats": true }
        }""")
        val s = d.settings
        val def = Defaults.settings
        assertEquals(def.menuCode, s.menuCode)
        assertEquals(def.output, s.output)
        assertEquals(def.background.mode, s.background.mode)
        assertEquals("plasma.frag", s.background.shader.file)          // the good neighbour survives
        assertEquals(def.background.video.volume, s.background.video.volume)
        assertEquals(def.render.adaptive, s.render.adaptive)
        assertEquals("640x360", s.render.maxStep)
        assertEquals(def.text.enabled, s.text.enabled)
        assertEquals(def.text.sizePct, s.text.sizePct)
        assertEquals("HELLO", s.text.fixed)
        assertEquals(def.text.listFiles, s.text.listFiles)
        assertTrue(s.debug.showStats)
        assertEquals(8, d.problems.size)
    }

    @Test fun manualFadeDefaultsAndTolerance() {
        assertEquals(150, SettingsJson.decode("{}").settings.background.manualFadeMs)
        assertEquals(150, SettingsJson.decode("""{"background":{"manualFadeMs":"vite"}}""").settings.background.manualFadeMs)
        assertEquals(0, SettingsJson.decode("""{"background":{"manualFadeMs":-9}}""").settings.background.manualFadeMs)
        assertEquals(5_000, SettingsJson.decode("""{"background":{"manualFadeMs":99999}}""").settings.background.manualFadeMs)
        assertEquals(80, SettingsJson.decode("""{"background":{"manualFadeMs":80}}""").settings.background.manualFadeMs)
        assertEquals(600, SettingsJson.decode("{}").settings.background.playlist.fadeMs)
    }

    @Test fun outOfBoundsAreClamped() {
        val s = SettingsJson.decode("""{
            "output": { "safeMarginPct": { "x": 50, "y": -3 } },
            "background": { "video": { "volume": 3 }, "playlist": { "intervalSec": 1e12, "fadeMs": -5 } },
            "render": { "maxStep": "640x360", "minStep": "960x540" },
            "text": { "sizePct": 0, "opacity": 1.5, "intervalSec": 2.6, "offsetPct": { "x": 400, "y": -400 } },
            "image": { "scalePct": 1000 }
        }""").settings
        assertEquals(Settings.Pct2(20f, 0f), s.output.safeMarginPct)
        assertEquals(1f, s.background.video.volume)
        assertEquals(86_400, s.background.playlist.intervalSec)
        assertEquals(0, s.background.playlist.fadeMs)
        assertEquals("640x360", s.render.minStep)                    // floor brought down to the ceiling
        assertEquals(1f, s.text.sizePct)
        assertEquals(1f, s.text.opacity)
        assertEquals(3, s.text.intervalSec)
        assertEquals(Settings.Pct2(50f, -50f), s.text.offsetPct)
        assertEquals(100f, s.image.scalePct)
    }

    @Test fun badValuesFallBack() {
        val s = SettingsJson.decode("""{
            "menuCode": "12a4", "output": { "profile": "4k" },
            "background": { "mode": "slideshow", "shader": { "file": "../../system/x.frag" }, "video": { "file": "/sdcard/a.mp4" } },
            "render": { "maxStep": "1920x1080", "filter": "cubic" },
            "text": { "color": "red", "anchor": "middle", "font": "builtin:Bad Name", "listFiles": ["ok.txt", "../no.txt", 3, ".hidden"] },
            "image": { "file": "" }
        }""").settings
        val def = Defaults.settings
        assertEquals(def.menuCode, s.menuCode)
        assertEquals(def.output.profile, s.output.profile)
        assertEquals(def.background.mode, s.background.mode)
        assertEquals(def.background.shader.file, s.background.shader.file)
        assertEquals(def.background.video.file, s.background.video.file)
        assertEquals(def.render.maxStep, s.render.maxStep)
        assertEquals(def.render.filter, s.render.filter)
        assertEquals(def.text.color, s.text.color)
        assertEquals(def.text.anchor, s.text.anchor)
        assertEquals(def.text.font, s.text.font)
        assertEquals(listOf("ok.txt"), s.text.listFiles)
        assertEquals(def.image.file, s.image.file)
    }

    @Test fun unknownFieldsAreIgnored() {
        val d = SettingsJson.decode("""{ "schema": 7, "future": { "x": [1, 2] }, "presets": [],
            "text": { "fixed": "HI", "blink": true }, "background": { "playlist": { "items": [
              { "file": "a.frag", "weight": 2 }, { "scene": "BAD ID" }, 5, { "scene": "starfield" } ] } } }""")
        assertEquals("HI", d.settings.text.fixed)
        assertEquals(Defaults.SCHEMA, d.settings.schema)
        assertEquals(listOf(PlaylistItem.File("a.frag"), PlaylistItem.Scene("starfield")), d.settings.background.playlist.items)
        assertEquals(2, d.problems.size) // the two dropped playlist items, nothing about unknown fields
    }

    @Test fun nullMeansDefault() {
        val s = SettingsJson.decode("""{ "menuCode": null, "text": { "fixed": null } }""").settings
        assertEquals(Defaults.settings, s)
    }

    @Test fun stringsWithEscapesRoundTrip() {
        val weird = "Café \"MELESUL3\" \\ / tab\t line\n \u0001"
        val s = Defaults.settings.copy(text = Defaults.settings.text.copy(fixed = weird))
        assertEquals(weird, SettingsJson.decode(SettingsJson.encode(s)).settings.text.fixed)
        assertEquals("éA", (SettingsJson.parse("[\"\\u00e9\\u0041\"]") as List<*>)[0])
    }

    @Test fun normalizeClampsProgrammaticChanges() {
        val s = Defaults.settings.copy(background = Defaults.settings.background.copy(
            video = Settings.VideoRef("clip.mp4", volume = -1f), mode = "nope"))
        val d = SettingsJson.normalize(s)
        assertEquals(0f, d.settings.background.video.volume)
        assertEquals("clip.mp4", d.settings.background.video.file)
        assertEquals("shader", d.settings.background.mode)
        assertFalse(d.problems.isEmpty())
    }
}
