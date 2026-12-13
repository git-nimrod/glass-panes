package com.nimrod.mirrorkiosk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The mirror runs Android 6 (API 23). These unit tests run on a desktop Java, which has classes Android 6 lacks, so a call to one
 * passes here and crashes on the mirror (Nov 29: the radar map's java.time.Instant crashed the app at every radar refresh and showed
 * no rain). Since Dec 11 the build desugars Java's library (java.time, streams, Optional, java.util.function work on Android 6, as
 * Glassworks builds Vitro), so this checks that desugaring stays on, and reads the sources for what desugaring does not cover.
 */
class AndroidSixTest {
    private val banned = mapOf(
        "ConcurrentHashMap.newKeySet" to "newKeySet is API 24+: use Collections.newSetFromMap(ConcurrentHashMap())",
        "Map.Entry.comparingByKey" to "API 24+",
    )

    @Test fun javaTimeAndStreamsAreDesugared() {
        val gradle = File("build.gradle.kts").readText()
        assertTrue("isCoreLibraryDesugaringEnabled = true is in app/build.gradle.kts", "isCoreLibraryDesugaringEnabled = true" in gradle)
        assertTrue("desugar_jdk_libs is a coreLibraryDesugaring dependency", Regex("coreLibraryDesugaring\\(\"com\\.android\\.tools:desugar_jdk_libs:").containsMatchIn(gradle))
    }

    @Test fun nothingAndroidSixLacks() {
        val roots = listOf(File("src/main/java"), File("../vitro/src/main/java"), File("../sendspin/src/main/java")).filter { it.isDirectory }
        assertTrue("the app's sources are where the test expects them", roots.isNotEmpty())
        val found = roots.flatMap { root -> root.walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java") }.toList() }
            .flatMap { f -> f.readLines().withIndex().flatMap { (i, line) ->
                val code = line.substringBefore("//").takeUnless { it.trimStart().startsWith("*") }.orEmpty()   // not comments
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
        // and back: the listing's own times parse to the same instant
        assertEquals(listOf(1795968969000L), com.nimrod.mirrorkiosk.pane.PaneRadarMap.scanTimes(
            "<Dimension name=\"time\" default=\"2026-11-29T16:16:09Z\">2026-11-29T16:16:09Z<"))
    }
}
