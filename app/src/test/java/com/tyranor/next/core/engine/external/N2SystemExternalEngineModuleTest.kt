package com.tyranor.next.core.engine.external

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.scan.EngineScanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Test
import java.io.File

class N2SystemExternalEngineModuleTest {
    @Test
    fun registeredModuleBuildsExplicitStandardIntent() {
        val module = N2SystemExternalEngineModule
        assertSame(module, ExternalEngineModuleRegistry.moduleForEngine(EngineType.N2SYSTEM))
        assertSame(module, ExternalEngineModuleRegistry.moduleForAlias(EngineScanner.N2SYSTEM_MODULE_ALIAS))
        assertSame(module, ExternalEngineModuleRegistry.moduleForAlias("external.n2system"))
        val dir = File("games/n2").canonicalPath
        val request = ExternalEngineLaunchRequest(
            game = ScanGame(
                title = "Test", uri = "game-id", engine = EngineType.N2SYSTEM,
                launchTarget = EngineScanner.LAUNCH_TARGET_GAME_DIR, externalModuleAlias = module.defaultAlias,
            ),
            gameDirectoryPath = dir,
        )
        val spec = module.buildLaunchIntentSpec(request, "ja")
        assertEquals("com.tyranor.next.n2system", spec.packageName)
        assertEquals("com.tyranor.next.n2system.N2SystemLaunchActivity", spec.launchActivity)
        assertEquals("com.tyranor.next.n2system.action.RUN", spec.action)
        assertEquals(mapOf(
            "PROTOCOL_VERSION" to 1, "ENGINE" to "n2system", "GAME_DIR" to dir,
            "GAME_ID" to "game-id", "GAME_NAME" to "Test", "LOCALE" to "ja", "SETTINGS_JSON" to "{}",
        ).mapKeys { "com.tyranor.next.extra.${it.key}" }, spec.extras)
        assertFalse(module.isValidGameDirectory("content://tree/game"))
        assertFalse(module.isValidGameDirectory("/storage/emulated/0/Android/obb/game"))
    }
}
