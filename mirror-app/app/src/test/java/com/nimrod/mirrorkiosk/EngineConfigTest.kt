package com.nimrod.mirrorkiosk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The engine's memory switches (EngineConfig): nothing changes unless one is turned off. */
class EngineConfigTest {
    @Test fun bothOnMeansNoFileAtAll() = assertNull(EngineConfig.yaml(gpuProcess = true, crashHelper = true))

    @Test fun eachSwitchWritesOnlyItsOwnLine() {
        val gpu = EngineConfig.yaml(gpuProcess = false, crashHelper = true)!!
        assertTrue(gpu.contains("prefs:\n  layers.gpu-process.enabled: false\n"))
        assertFalse(gpu.contains("MOZ_CRASHREPORTER_DISABLE"))
        val crash = EngineConfig.yaml(gpuProcess = true, crashHelper = false)!!
        assertTrue(crash.contains("env:\n  MOZ_CRASHREPORTER_DISABLE: 1\n"))
        assertFalse(crash.contains("prefs:"))
    }

    @Test fun flagsAreReadStrictly() {
        assertEquals(true, EngineConfig.flag("1"))
        assertEquals(false, EngineConfig.flag("off"))
        assertNull(EngineConfig.flag("maybe"))
        assertNull(EngineConfig.flag(null))
    }

    @Test fun leftAsFirefoxHasItWritesNoFile() = assertNull(EngineConfig.yaml(EngineConfig.FIREFOX))

    @Test fun theAppsOwnDefaultLetsThePageProcessEndAndStartsNoCrashHelperOrGpuProcess() {
        // from 1.0.0 the page process may end (measured on the mirror, Nov 30, 2026); from 1.2.0 no crash helper and no GPU process
        assertEquals(EngineConfig.FIREFOX.copy(gpuProcess = false, keepProcess = false, crashHelper = false), EngineConfig.Settings())
        val y = EngineConfig.yaml(EngineConfig.Settings())!!
        assertEquals("prefs:\n  layers.gpu-process.enabled: false\n  dom.ipc.keepProcessesAlive.web: 0\n  dom.ipc.processPrelaunch.enabled: false\nenv:\n  MOZ_CRASHREPORTER_DISABLE: 1\n", y.substringAfter("\n"))
    }

    @Test fun eachMemorySettingWritesItsOwnPref() {
        val y = EngineConfig.yaml(EngineConfig.FIREFOX.copy(imageCache = 8, imageExpireS = 15, backCache = false, frameRate = 30))!!
        assertTrue(y.contains("prefs:\n"))
        assertTrue(y.contains("  image.mem.surfacecache.size_factor: 8\n"))
        assertTrue(y.contains("  image.mem.surfacecache.min_expiration_ms: 15000\n"))
        assertTrue(y.contains("  browser.sessionhistory.max_total_viewers: 0\n"))
        assertTrue(y.contains("  layout.frame_rate: 30\n"))
        assertFalse(y.contains("layers.gpu-process"))
        assertFalse(y.contains("env:"))
        assertEquals(1, Regex("prefs:").findAll(y).count())
    }

    @Test fun prefsAndEnvTogether() {
        val y = EngineConfig.yaml(EngineConfig.Settings(gpuProcess = false, crashHelper = false, frameRate = 24))!!
        assertTrue(y.indexOf("prefs:") < y.indexOf("env:"))
        assertTrue(y.contains("  layers.gpu-process.enabled: false\n"))
        assertTrue(y.contains("  layout.frame_rate: 24\n"))
    }

    @Test fun tuneChangesOnlyWhatIsGiven() {
        val (s, problem) = EngineConfig.tune(EngineConfig.Settings(frameRate = 30), mapOf("image_cache" to "8", "back_cache" to "0"))
        assertNull(problem)
        assertEquals(EngineConfig.Settings(imageCache = 8, backCache = false, frameRate = 30), s)
    }

    @Test fun tuneZeroOrDefaultPutsFirefoxBack() {
        assertEquals(0, EngineConfig.tune(EngineConfig.Settings(frameRate = 30), mapOf("frame_rate" to "0")).first!!.frameRate)
        assertEquals(0, EngineConfig.tune(EngineConfig.Settings(imageCache = 8), mapOf("image_cache" to "default")).first!!.imageCache)
    }

    @Test fun tuneRefusesOutOfRangeAndChangesNothing() {
        for ((k, v) in listOf("image_cache" to "2", "image_cache" to "64", "image_expire_s" to "1", "frame_rate" to "5", "frame_rate" to "120",
                              "back_cache" to "maybe", "frame_rate" to "abc")) {
            val (s, problem) = EngineConfig.tune(EngineConfig.Settings(), mapOf(k to v))
            assertNull("$k=$v", s)
            assertTrue("$k=$v", problem!!.startsWith(k))
        }
    }

    @Test fun jsonNamesEverySetting() {
        val j = EngineConfig.json(EngineConfig.Settings(imageCache = 8), true)
        for (k in listOf("gpu_process", "crash_helper", "image_cache\":8", "image_expire_s", "back_cache", "frame_rate", "restart_needed\":true"))
            assertTrue(k, j.contains(k))
    }

    @Test fun keepProcessOffLetsThePageProcessEnd() {
        val (s, problem) = EngineConfig.tune(EngineConfig.Settings(), mapOf("keep_process" to "0"))
        org.junit.Assert.assertNull(problem)
        val yaml = EngineConfig.yaml(s!!)!!
        org.junit.Assert.assertTrue(yaml, yaml.contains("  dom.ipc.keepProcessesAlive.web: 0\n"))
        org.junit.Assert.assertTrue(yaml, yaml.contains("  dom.ipc.processPrelaunch.enabled: false\n"))
        org.junit.Assert.assertTrue(EngineConfig.json(s, false).contains("\"keep_process\":false"))
        // on again (with the crash helper and GPU process on too) is Firefox's own: no file at all
        org.junit.Assert.assertNull(EngineConfig.yaml(EngineConfig.tune(s, mapOf("keep_process" to "1", "crash_helper" to "1", "gpu_process" to "1")).first!!))
        org.junit.Assert.assertEquals("keep_process must be 0 or 1", EngineConfig.tune(s, mapOf("keep_process" to "maybe")).second)
    }
}
