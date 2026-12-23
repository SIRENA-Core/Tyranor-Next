package com.tyranor.next.core.engine.external

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.launch.EngineLauncher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WinlatorRoutingTest {
    @Test
    fun onlyCatSystem2HasAWinlatorRouteAndLegacyPcHasNoEngineCard() {
        val targets = EngineType.entries.filter {
            ExternalEmulatorRegistry.forEngine(it)?.launchStyle == EmulatorLaunchStyle.WINLATOR_EXTERNAL
        }
        assertEquals(listOf(EngineType.CATSYSTEM2), targets)
        assertTrue(EngineType.CATSYSTEM2 in EngineLauncher.supportedEngines)
        assertFalse(EngineType.PC in EngineLauncher.supportedEngines)
    }
}
