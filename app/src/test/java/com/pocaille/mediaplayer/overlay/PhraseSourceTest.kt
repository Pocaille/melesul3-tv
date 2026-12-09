package com.pocaille.mediaplayer.overlay

import com.pocaille.mediaplayer.settings.Settings
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.random.Random

class PhraseSourceTest {
    @get:Rule val tmp = TemporaryFolder()
    private val problems = ArrayList<String>()
    private fun source(files: List<String>, shuffle: Boolean = false, seed: Int = 0) = PhraseSource.load(
        Settings.Text(source = "list", fixed = "Fallback é", listFiles = files, shuffle = shuffle),
        tmp.root, Random(seed), problems::add)

    @Test fun fixedNeverReadsTheFiles() {
        val s = PhraseSource.load(Settings.Text(fixed = "Été à Montréal"), tmp.root, problem = problems::add)
        repeat(4) { assertEquals("Été à Montréal", s.next()) }
        assertFalse(s.rotates)
        assertTrue(problems.isEmpty())
    }

    @Test fun oneFileFollowsOrderAndWrapsWithFrenchAccents() {
        tmp.newFile("a.txt").writeText("Été à Montréal\nÇa tourne !\nNoël\n", Charsets.UTF_8)
        val s = source(listOf("a.txt"))
        assertEquals(listOf("Été à Montréal", "Ça tourne !", "Noël", "Été à Montréal"), List(4) { s.next() })
        assertTrue(s.rotates)
        assertTrue(problems.isEmpty())
    }

    @Test fun severalFilesMakeOneListInConfiguredOrder() {
        tmp.newFile("a.txt").writeText("A\nB\n")
        tmp.newFile("b.txt").writeText("C\nD\n")
        val s = source(listOf("b.txt", "a.txt"))
        assertEquals(listOf("C", "D", "A", "B", "C"), List(5) { s.next() })
    }

    @Test fun emptyLinesWhitespaceCrLfAndUtf8BomAreIgnored() {
        tmp.newFile("a.txt").writeText("\uFEFF première \r\n\r\n \t\n deuxième\n")
        val s = source(listOf("a.txt"))
        assertEquals(listOf("première", "deuxième", "première"), List(3) { s.next() })
    }

    @Test fun missingFileFallsBackAndReportsIt() {
        val s = source(listOf("absent.txt"))
        assertEquals("Fallback é", s.next())
        assertFalse(s.rotates)
        assertTrue(problems.any { "absent.txt" in it })
    }

    @Test fun badFileDoesNotHideTheOtherFiles() {
        tmp.newFile("good.txt").writeText("Lisible\n")
        val s = source(listOf("absent.txt", "good.txt"))
        assertEquals("Lisible", s.next())
        assertFalse(s.rotates)
    }

    @Test fun malformedUtf8RejectsTheWholeFileAndFallsBack() {
        tmp.newFile("bad.txt").writeBytes(byteArrayOf(65, 10, 0xC3.toByte(), 0x28))
        assertEquals("Fallback é", source(listOf("bad.txt")).next())
        assertTrue(problems.any { "bad.txt" in it })
    }

    @Test fun emptyListAndBlankFilesFallBack() {
        tmp.newFile("a.txt").writeText(" \n\n\t\r\n")
        assertEquals("Fallback é", source(listOf("a.txt")).next())
        assertEquals("Fallback é", source(emptyList()).next())
    }

    @Test fun unsafeNameAndDirectoryAndWrongExtensionAreSkipped() {
        tmp.newFolder("folder.txt")
        tmp.newFile("other.json").writeText("Unexpected")
        assertEquals("Fallback é", source(listOf("../escape.txt", "folder.txt", "other.json")).next())
        assertEquals(4, problems.size)
    }

    @Test fun shuffleUsesAllFilesWithoutImmediateRepetitionIncludingRoundBoundaries() {
        tmp.newFile("a.txt").writeText("A\nB\n")
        tmp.newFile("b.txt").writeText("C\nD\n")
        repeat(200) { seed ->
            val s = source(listOf("a.txt", "b.txt"), shuffle = true, seed = seed)
            var previous = ""
            repeat(40) {
                val round = List(4) {
                    s.next().also { assertNotEquals("seed=$seed", previous, it); previous = it }
                }
                assertEquals(setOf("A", "B", "C", "D"), round.toSet())
            }
        }
    }

    @Test fun duplicateLinesCannotRepeatImmediatelyWhenAnotherPhraseExists() {
        tmp.newFile("a.txt").writeText("A\nA\nB\nA\n")
        val s = source(listOf("a.txt"), shuffle = true)
        var previous = ""
        repeat(500) { s.next().let { assertNotEquals(previous, it); previous = it } }
    }

    @Test fun identicalLinesAreAStableSource() {
        tmp.newFile("a.txt").writeText("A\nA\n")
        val s = source(listOf("a.txt"), shuffle = true)
        assertFalse(s.rotates)
        repeat(20) { assertEquals("A", s.next()) }
    }

    @Test fun loadedSourceNeverReadsTheFileAgain() {
        val f = tmp.newFile("a.txt").apply { writeText("A\nB") }
        val s = source(listOf("a.txt"))
        f.writeText("Changed")
        assertEquals(listOf("A", "B", "A"), List(3) { s.next() })
    }
}
