package com.pocaille.mediaplayer.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CrashGuardTest {
    @get:Rule val tmp = TemporaryFolder()

    /** Fake uptime (ms since boot), shared by the successive "processes". */
    private var uptime = 30_000L
    private var boot = "7"
    private val state by lazy { File(tmp.root, "crashguard.txt") }
    private val log by lazy { File(tmp.root, "logs/crash.log") }

    /** A new process: launch time = current uptime. The wall clock says 2018 on purpose. */
    private fun launch() = CrashGuard(state, log, { uptime }, boot, wallClock = { 1514764800000L })

    private fun crashSoonAfterLaunch(): Int {
        val g = launch()
        g.onLaunch()
        uptime += 2_000
        val n = g.onCrash("main", IllegalStateException("boom"))
        uptime += 1_500 // AlarmManager restart
        return n
    }

    @Test fun threeEarlyCrashesGiveSafeMode() {
        assertEquals(1, crashSoonAfterLaunch())
        assertEquals(2, crashSoonAfterLaunch())
        assertEquals(3, crashSoonAfterLaunch())
        val g = launch()
        assertTrue(g.onLaunch())
        assertTrue(g.safeMode)
        val text = log.readText()
        assertTrue(text.contains("early crash 3/3; next launch in SAFE MODE"))
        assertTrue(text.contains("SAFE MODE launch"))
        assertTrue(text.contains("IllegalStateException: boom"))
    }

    @Test fun twoEarlyCrashesAreNotEnough() {
        crashSoonAfterLaunch()
        crashSoonAfterLaunch()
        assertFalse(launch().onLaunch())
    }

    @Test fun lateCrashDoesNotCount() {
        crashSoonAfterLaunch()
        crashSoonAfterLaunch()
        val g = launch()
        g.onLaunch()
        uptime += 61_000
        assertEquals(0, g.onCrash("main", RuntimeException("late")))
        crashSoonAfterLaunch()
        assertFalse(launch().onLaunch())
    }

    @Test fun stableLaunchResetsTheCount() {
        crashSoonAfterLaunch()
        crashSoonAfterLaunch()
        val g = launch()
        g.onLaunch()
        uptime += 60_000
        g.markStable()
        assertEquals(0, g.currentCount())
        crashSoonAfterLaunch()
        crashSoonAfterLaunch()
        assertFalse(launch().onLaunch())
    }

    @Test fun safeModeLastsUntilReboot() {
        repeat(3) { crashSoonAfterLaunch() }
        val g = launch()
        assertTrue(g.onLaunch())
        uptime += 120_000
        g.markStable()                       // ignored in safe mode
        g.onCrash("main", RuntimeException("late in safe mode"))
        assertTrue(launch().onLaunch())
        // reboot: new boot id and uptime back near zero
        boot = "8"; uptime = 25_000
        assertFalse(launch().onLaunch())
    }

    @Test fun rebootDetectedByUptimeWhenBootIdUnknown() {
        boot = ""
        repeat(3) { crashSoonAfterLaunch() }
        assertTrue(launch().onLaunch())
        uptime = 20_000                      // smaller than the last record: the box rebooted
        assertFalse(launch().onLaunch())
    }

    @Test fun crashBeforeOnLaunchStillCounts() {
        repeat(3) {
            val g = launch()                  // crash during start, onLaunch never ran
            uptime += 500
            g.onCrash("main", RuntimeException("early init"))
            uptime += 1_500
        }
        assertTrue(launch().onLaunch())
    }

    @Test fun clearGivesNormalModeBack() {
        repeat(3) { crashSoonAfterLaunch() }
        val g = launch()
        assertTrue(g.onLaunch())
        g.clear()
        assertFalse(launch().onLaunch())
    }

    @Test fun brokenStateFileIsIgnored() {
        state.writeText("crashes lots\n\u0000garbage")
        val first = launch()
        assertFalse(first.onLaunch())
        first.cleanExit()   // T8b: otherwise the next launch counts this one as a silent death
        assertEquals(1, crashSoonAfterLaunch())
    }

    @Test fun journalSurvivesMissingFolder() {
        val g = CrashGuard(state, File(tmp.root, "file-not-dir"), { uptime }, boot)
        File(tmp.root, "file-not-dir").mkdirs()     // a folder where the log file should be
        g.onCrash("main", RuntimeException("x"))    // must not throw
        assertEquals(1, g.currentCount())
    }

    /** T8b: a GPU driver crash kills the process silently; the next launch finds the previous one open. */
    private fun dieSilentlySoonAfterLaunch(apk: String = "1") {
        val g = CrashGuard(state, log, { uptime }, boot, wallClock = { 1514764800000L }, apk = apk)
        g.onLaunch()
        uptime += 3_000   // native crash, no Java handler; the launcher starts the app again
    }

    private fun launchWithApk(apk: String = "1") = CrashGuard(state, log, { uptime }, boot, wallClock = { 1514764800000L }, apk = apk)

    @Test fun threeSilentDeathsGiveSafeMode() {
        repeat(3) { dieSilentlySoonAfterLaunch() }
        val g = launchWithApk()
        assertTrue(g.onLaunch())
        assertTrue(log.readText().contains("SILENT DEATH"))
    }

    @Test fun twoSilentDeathsAreNotEnough() {
        repeat(2) { dieSilentlySoonAfterLaunch() }
        assertFalse(launchWithApk().onLaunch())
    }

    @Test fun installIsNotASilentDeath() {
        dieSilentlySoonAfterLaunch("1"); dieSilentlySoonAfterLaunch("2"); dieSilentlySoonAfterLaunch("3")
        assertFalse(launchWithApk("4").onLaunch())
    }

    @Test fun javaCrashIsNotCountedTwice() {
        val g = launchWithApk(); g.onLaunch(); uptime += 2_000
        assertEquals(1, g.onCrash("main", IllegalStateException("boom")))
        uptime += 1_500
        val next = launchWithApk(); next.onLaunch()
        assertEquals(1, next.currentCount())
    }

    @Test fun stableOrCleanExitIsNotASilentDeath() {
        repeat(2) { dieSilentlySoonAfterLaunch() }
        val stable = launchWithApk(); stable.onLaunch(); uptime += 61_000; stable.markStable()
        assertEquals(0, stable.currentCount())
        repeat(2) { val g = launchWithApk(); g.onLaunch(); uptime += 1_000; g.cleanExit() }
        assertFalse(launchWithApk().onLaunch())
    }
}
