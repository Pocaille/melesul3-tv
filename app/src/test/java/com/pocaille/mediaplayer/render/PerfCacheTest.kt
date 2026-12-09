package com.pocaille.mediaplayer.render

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class PerfCacheTest {
    @get:Rule val tmp = TemporaryFolder()

    private var now = 0L
    private val tasks = mutableListOf<Pair<Long, Runnable>>()   // (due time, task): a fake io scheduler

    private fun cache(f: File = File(tmp.root, "perf.json")) = PerfCache(f, { now }) { d, r -> tasks += (now + d) to r }

    /** Runs the tasks due by `until`, moving the fake clock to each due time. */
    private fun runUntil(until: Long) {
        while (true) {
            val next = tasks.filter { it.first <= until }.minByOrNull { it.first } ?: break
            tasks.remove(next); now = maxOf(now, next.first); next.second.run()
        }
        now = until
    }

    private val sigA = PerfCache.signature("void mainImage(out vec4 o, in vec2 p){ o = vec4(1.0); }")
    private fun entry(step: ResolutionStep = ResolutionStep.S640, half: Boolean = false, sig: String = sigA) =
        PerfCache.Entry(sig, step, half, if (half) PerfClass.HEAVY else PerfClass.ofStep(step), 40.0)

    @Test fun absentFileStartsEmpty() {
        val c = cache()
        assertEquals(PerfCache.LoadResult.ABSENT, c.load())
        assertNull(c.get("plasma.frag", sigA))
        assertTrue(tasks.isEmpty())                     // nothing to write yet
    }

    @Test fun truncatedFileStartsEmptyThenIsRewrittenWhole() {
        val f = File(tmp.root, "perf.json")
        val c1 = cache(f)
        c1.put("plasma.frag", entry()); runUntil(5_000)
        val full = f.readText()
        f.writeText(full.substring(0, full.length / 2))
        val c2 = cache(f)
        assertEquals(PerfCache.LoadResult.UNREADABLE, c2.load())
        assertNull(c2.get("plasma.frag", sigA))
        c2.put("plasma.frag", entry(ResolutionStep.S480)); runUntil(20_000)
        val c3 = cache(f)
        assertEquals(PerfCache.LoadResult.OK, c3.load())
        assertEquals(ResolutionStep.S480, c3.get("plasma.frag", sigA)!!.step)
    }

    @Test fun roundTripKeepsLevelClassAndWait() {
        val f = File(tmp.root, "perf.json")
        val c = cache(f)
        c.put("heavy.frag", entry(ResolutionStep.S320, half = true))
        c.put("plasma.frag", entry(ResolutionStep.S960))
        runUntil(5_000)
        assertFalse(File(tmp.root, "perf.json.tmp").exists())   // atomic: temp file renamed
        val r = cache(f); r.load()
        assertEquals(entry(ResolutionStep.S320, half = true), r.get("heavy.frag", sigA))
        assertEquals(PerfClass.LIGHT, r.get("plasma.frag", sigA)!!.perfClass)
        assertTrue(f.readText().contains("\"fps\": 30"))
    }

    @Test fun modifiedShaderIsMeasuredAgain() {
        val f = File(tmp.root, "perf.json")
        val c = cache(f)
        c.put("plasma.frag", entry()); runUntil(5_000)
        val r = cache(f); r.load()
        val sigB = PerfCache.signature("void mainImage(out vec4 o, in vec2 p){ o = vec4(0.5); }")
        assertNotEquals(sigA, sigB)
        assertNull(r.get("plasma.frag", sigB))          // other content: entry dropped
        assertNull(r.get("plasma.frag", sigA))          // and gone for good
        runUntil(120_000)
        assertFalse(f.readText().contains("plasma.frag"))
    }

    @Test fun signatureDependsOnTheContentOnlyNotOnTheDate() {
        val a = File(tmp.root, "a.frag").apply { writeText("x"); setLastModified(1_514_764_800_000L) }  // 2018-01-01
        val b = File(tmp.root, "b.frag").apply { writeText("x") }
        assertEquals(PerfCache.signature(a.readText()), PerfCache.signature(b.readText()))
        assertNotEquals(PerfCache.signature("x"), PerfCache.signature("y"))
        assertNotEquals(PerfCache.signature("ab"), PerfCache.signature("abc"))
    }

    @Test fun writesAtMostOncePerMinute() {
        val c = cache()
        c.put("a.frag", entry(ResolutionStep.S960))
        c.put("b.frag", entry(ResolutionStep.S640))     // coalesced with the first
        assertEquals(1, tasks.size)
        runUntil(10_000)
        assertEquals(1, c.writes)
        c.put("a.frag", entry(ResolutionStep.S480))
        runUntil(59_000)
        assertEquals(1, c.writes)                       // not before a minute after the first write
        runUntil(63_000)
        assertEquals(2, c.writes)
        c.put("a.frag", entry(ResolutionStep.S480))     // same value: nothing to write
        runUntil(300_000)
        assertEquals(2, c.writes)
    }

    @Test fun badEntriesAreSkippedOneByOne() {
        val f = File(tmp.root, "perf.json")
        f.writeText("""{"schema":1,"shaders":{
            "ok.frag":{"sig":"$sigA","step":"640x360","fps":60,"class":"medium","waitSec":80},
            "badstep.frag":{"sig":"$sigA","step":"800x600","fps":60,"class":"medium"},
            "badfps.frag":{"sig":"$sigA","step":"320x180","fps":25,"class":"heavy"},
            "nosig.frag":{"step":"320x180","class":"heavy"},
            "wait.frag":{"sig":"$sigA","step":"320x180","fps":30,"class":"heavy","waitSec":999999}}}""")
        val c = cache(f)
        assertEquals(PerfCache.LoadResult.OK, c.load())
        assertEquals(setOf("ok.frag", "wait.frag"), c.snapshot().keys)
        assertEquals(80.0, c.get("ok.frag", sigA)!!.waitSec, 0.0)
        assertEquals(AdaptiveResolution.MAX_WAIT_SEC, c.get("wait.frag", sigA)!!.waitSec, 0.0)
        assertNotNull(c.get("wait.frag", sigA)!!.level.halfRate)
    }

    @Test fun notAnObjectOrEmptyFileStartsEmpty() {
        val f = File(tmp.root, "perf.json")
        for (t in listOf("", "[]", "{\"shaders\": 3}", "null")) {
            f.writeText(t)
            val c = cache(f)
            assertEquals("'$t'", PerfCache.LoadResult.UNREADABLE, c.load())
            assertTrue(c.snapshot().isEmpty())
        }
    }

    @Test fun pollingSnapshotDoesNotWaitForRenderMutationAndOldSnapshotsStayStable() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val c = PerfCache(File(tmp.root, "perf.json"), { 0L }) { _, _ ->
            entered.countDown()
            check(release.await(10, TimeUnit.SECONDS))
        }
        val threads = Executors.newFixedThreadPool(2)
        try {
            val mutation = threads.submit { c.put("a.frag", entry()) }
            assertTrue(entered.await(5, TimeUnit.SECONDS)) // writer holds the lock while scheduling
            val snapshot = threads.submit(Callable { c.snapshot() }).get(5, TimeUnit.SECONDS)
            assertEquals(mapOf("a.frag" to entry()), snapshot)
            release.countDown()
            mutation.get(5, TimeUnit.SECONDS)
            c.put("b.frag", entry(ResolutionStep.S320))
            assertNull(c.get("a.frag", "changed-signature"))
            assertEquals(setOf("b.frag"), c.snapshot().keys)
            assertEquals(mapOf("a.frag" to entry()), snapshot)
        } finally {
            release.countDown()
            threads.shutdownNow()
            assertTrue(threads.awaitTermination(5, TimeUnit.SECONDS))
        }
    }
}
