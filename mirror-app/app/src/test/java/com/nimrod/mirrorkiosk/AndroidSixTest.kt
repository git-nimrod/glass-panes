package com.nimrod.mirrorkiosk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The mirror runs Android 6 (API 23). These unit tests run on a desktop Java, which has classes Android 6 lacks, so a call to one
 * passes here and crashes on the mirror (Nov 29: the radar map's java.time.Instant crashed the app at every radar refresh and showed
 * no rain). Lint isn't run on builds, so this reads the app's own sources for the ones that have bitten or are easy to reach for.
 */
class AndroidSixTest {
    private val banned = mapOf(
        "java.time." to "java.time is API 26+: use java.text.SimpleDateFormat / java.util.Calendar",
        "java.util.stream" to "streams are API 24+: use Kotlin's collection functions",
        "java.util.Optional" to "Optional is API 24+",
        "java.util.function." to "java.util.function is API 24+: use Kotlin lambdas",
    )

    @Test fun nothingAndroidSixLacks() {
        val roots = listOf(File("src/main/java"), File("../vitro/src/main/java")).filter { it.isDirectory }
        assertTrue("the app's sources are where the test expects them", roots.isNotEmpty())
        val found = roots.flatMap { root -> root.walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java") }.toList() }
            .flatMap { f -> f.readLines().withIndex().flatMap { (i, line) ->
                val code = line.substringBefore("//")
                banned.filterKeys { it in code }.map { (k, why) -> "${f.name}:${i + 1} uses $k ($why)" }
            } }
        assertEquals("", found.joinToString("\n"))
    }

    @Test fun downloadsGoOutUnderTheAppsOwnName() {
        // NOAA's Akamai front end answers Android's default "Dalvik/2.1.0 (...)" with 403 (Nov 29): the app names itself instead
        val ua = AppName.userAgent("1.0.0", "6.0.1")
        assertEquals("GlassPanes-Mirror/1.0.0 (Android 6.0.1; +https://github.com/git-nimrod/glass-panes)", ua)
        assertTrue(!ua.contains("Dalvik"))
    }

    @Test fun radarScanTimesReadLikeNoaasListing() {
        assertEquals("2026-11-29T16:16:09Z", com.nimrod.mirrorkiosk.pane.PaneRadarMap.scanTime(1795968969000L))
        // Home Assistant's media position time, read without java.time (Vitro's media cards)
        assertEquals(1795968969123L, dev.glassworks.engine.vitro.cards.haTimeMs("2026-11-29T16:16:09.123456+00:00"))
        assertEquals(1795968969000L, dev.glassworks.engine.vitro.cards.haTimeMs("2026-11-29T10:16:09-06:00"))
        assertEquals(1795968969000L, dev.glassworks.engine.vitro.cards.haTimeMs("2026-11-29T16:16:09Z"))
        assertEquals(null, dev.glassworks.engine.vitro.cards.haTimeMs("yesterday"))
        // and back: the listing's own times parse to the same instant
        assertEquals(listOf(1795968969000L), com.nimrod.mirrorkiosk.pane.PaneRadarMap.scanTimes(
            "<Dimension name=\"time\" default=\"2026-11-29T16:16:09Z\">2026-11-29T16:16:09Z<"))
    }
}
