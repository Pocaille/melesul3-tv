package com.pocaille.mediaplayer.overlay

import com.pocaille.mediaplayer.settings.Defaults
import com.pocaille.mediaplayer.settings.Settings
import java.io.File
import java.io.InputStreamReader
import java.nio.charset.CodingErrorAction
import kotlin.random.Random

/** Loaded on the I/O executor, consumed on the UI thread. next() never touches storage. */
interface PhraseSource {
    fun next(): String
    val rotates: Boolean get() = false

    companion object {
        const val MAX_FILE_BYTES = 1024 * 1024L
        const val MAX_PHRASES = 10_000

        /** Files form one list, in the configured order; shuffling happens across the whole list.
         * A bad file is skipped; if none supplies a phrase the fixed text is used. */
        fun load(cfg: Settings.Text, dir: File, random: Random = Random.Default,
                 problem: (String) -> Unit = {}): PhraseSource {
            if (cfg.source != "list") return Fixed(cfg.fixed)
            val phrases = ArrayList<String>()
            for (name in cfg.listFiles) {
                try {
                    require(Defaults.isFileName(name) && name.endsWith(".txt", true)) { "not a text file name" }
                    val file = File(dir, name)
                    require(file.isFile && file.canRead() && file.length() <= MAX_FILE_BYTES) { "missing, unreadable or too large" }
                    val decoder = Charsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    val loaded = ArrayList<String>()
                    InputStreamReader(file.inputStream(), decoder).buffered().use { reader ->
                        reader.lineSequence().forEach { line ->
                            val phrase = line.trim().removePrefix("\uFEFF").trim()
                            if (phrase.isNotEmpty() && loaded.size + phrases.size < MAX_PHRASES) loaded.add(phrase)
                        }
                    }
                    phrases.addAll(loaded)
                } catch (e: Exception) {
                    problem("text list $name: ${e.message}; skipped")
                }
            }
            if (phrases.isEmpty()) {
                problem("text lists contain no readable phrases; fixed text used")
                return Fixed(cfg.fixed)
            }
            return Phrases(phrases, cfg.shuffle, random)
        }
    }
}

private class Fixed(private val phrase: String) : PhraseSource {
    override fun next() = phrase
}

/** A shuffled bag visits every entry once per round. Duplicate lines cannot cause an immediate
 * repeat when another distinct phrase exists, even at the boundary between rounds. */
private class Phrases(private val phrases: List<String>, private val shuffle: Boolean,
                      private val random: Random) : PhraseSource {
    private var cursor = 0
    private val bag = ArrayList<Int>()
    private var last: String? = null
    override val rotates = phrases.distinct().size > 1

    override fun next(): String {
        if (!shuffle) return phrases[cursor++ % phrases.size].also { if (cursor == phrases.size) cursor = 0 }
        if (bag.isEmpty()) {
            bag.addAll(phrases.indices)
            bag.shuffle(random)
        }
        var index = bag.indexOfFirst { phrases[it] != last }
        if (index < 0 && rotates) {
            // The remaining entries duplicate the last phrase. Start the next round early rather
            // than flashing that same phrase again; every distinct phrase still gets a turn.
            bag.clear()
            bag.addAll(phrases.indices)
            bag.shuffle(random)
            index = bag.indexOfFirst { phrases[it] != last }
        }
        val phrase = phrases[bag.removeAt(index.coerceAtLeast(0))]
        last = phrase
        return phrase
    }
}
