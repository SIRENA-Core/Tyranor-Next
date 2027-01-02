package com.tyranor.next.core.game.scan

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.engine.mkxp.MkxpRgssVersion
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EngineScannerRpgMakerTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun detectsRpgMakerXpFromRgssArchive() {
        val gameRoot = temporaryFolder.newFolder("RPGXP Game")
        gameRoot.resolve("Game.rgssad").writeText("fake")

        val detection = EngineScanner.detectEngine(gameRoot)

        assertEquals(EngineType.MKXP_Z, detection.engine)
        assertEquals("Game.rgssad".lowercase(), detection.launchTarget)
        assertEquals(null, detection.externalModuleAlias)
        assertEquals(MkxpRgssVersion.RGSS1, detection.detectedRgssVersion)
    }

    @Test
    fun detectsRpgMakerVxFromRgss2Archive() {
        val gameRoot = temporaryFolder.newFolder("RPGVX Game")
        gameRoot.resolve("Game.rgss2a").writeText("fake")

        val detection = EngineScanner.detectEngine(gameRoot)

        assertEquals(EngineType.MKXP_Z, detection.engine)
        assertEquals(null, detection.externalModuleAlias)
        assertEquals(MkxpRgssVersion.RGSS2, detection.detectedRgssVersion)
    }

    @Test
    fun detectsRpgMakerVxAceFromRgss3Archive() {
        val gameRoot = temporaryFolder.newFolder("RPGVXAce Game")
        gameRoot.resolve("Game.rgss3a").writeText("fake")

        val detection = EngineScanner.detectEngine(gameRoot)

        assertEquals(EngineType.MKXP_Z, detection.engine)
        assertEquals(null, detection.externalModuleAlias)
        assertEquals(MkxpRgssVersion.RGSS3, detection.detectedRgssVersion)
    }

    @Test
    fun detectsRpgMakerXpFromGameIniAndRxdata() {
        val gameRoot = temporaryFolder.newFolder("RPGXP Loose Game")
        gameRoot.resolve("Game.ini").writeText("[Game]")
        val data = gameRoot.resolve("Data")
        data.mkdirs()
        data.resolve("Scripts.rxdata").writeText("fake")

        val detection = EngineScanner.detectEngine(gameRoot)

        assertEquals(EngineType.MKXP_Z, detection.engine)
        assertEquals(EngineScanner.LAUNCH_TARGET_GAME_DIR, detection.launchTarget)
        assertEquals(null, detection.externalModuleAlias)
        assertEquals(MkxpRgssVersion.RGSS1, detection.detectedRgssVersion)
    }

    @Test
    fun detectsRpgMakerVxFromGameIniAndRvdata() {
        val gameRoot = temporaryFolder.newFolder("RPGVX Loose Game")
        gameRoot.resolve("Game.ini").writeText("[Game]")
        val data = gameRoot.resolve("Data")
        data.mkdirs()
        data.resolve("Scripts.rvdata").writeText("fake")

        val detection = EngineScanner.detectEngine(gameRoot)

        assertEquals(EngineType.MKXP_Z, detection.engine)
        assertEquals(null, detection.externalModuleAlias)
        assertEquals(MkxpRgssVersion.RGSS2, detection.detectedRgssVersion)
    }

    @Test
    fun detectsRpgMakerVxAceFromGameIniAndRvdata2() {
        val gameRoot = temporaryFolder.newFolder("RPGVXAce Loose Game")
        gameRoot.resolve("Game.ini").writeText("[Game]")
        val data = gameRoot.resolve("Data")
        data.mkdirs()
        data.resolve("Scripts.rvdata2").writeText("fake")

        val detection = EngineScanner.detectEngine(gameRoot)

        assertEquals(EngineType.MKXP_Z, detection.engine)
        assertEquals(null, detection.externalModuleAlias)
        assertEquals(MkxpRgssVersion.RGSS3, detection.detectedRgssVersion)
    }

    @Test
    fun gameIniScriptsVersionWinsOverLooseDataDirectory() {
        val gameRoot = temporaryFolder.newFolder("RPGVXAce GameIni Game")
        gameRoot.resolve("Game.ini").writeText("[Game]\r\nRTP=RPGVXAce\r\nScripts=Data\\Scripts.rvdata2\r\n")
        val data = gameRoot.resolve("Data")
        data.mkdirs()
        data.resolve("Scripts.rxdata").writeText("old leftover")

        val detection = EngineScanner.detectEngine(gameRoot)

        assertEquals(EngineType.MKXP_Z, detection.engine)
        assertEquals(MkxpRgssVersion.RGSS3, detection.detectedRgssVersion)
    }

    @Test
    fun gameIniScriptsVersionDetectedForRgss1GameIni() {
        val gameRoot = temporaryFolder.newFolder("RPGXP GameIni Game")
        gameRoot.resolve("Game.ini").writeText("[Game]\r\nScripts=Data\\Scripts.rxdata\r\n")
        val data = gameRoot.resolve("Data")
        data.mkdirs()
        data.resolve("Scripts.rxdata").writeText("fake")

        val detection = EngineScanner.detectEngine(gameRoot)

        assertEquals(EngineType.MKXP_Z, detection.engine)
        assertEquals(MkxpRgssVersion.RGSS1, detection.detectedRgssVersion)
    }

    @Test
    fun keepsRpgMakerMvOnWebRuntime() {
        val gameRoot = temporaryFolder.newFolder("MV Game")
        val www = gameRoot.resolve("www")
        www.resolve("js").mkdirs()
        www.resolve("index.html").writeText("<html></html>")
        www.resolve("js/rpg_core.js").writeText("// RPG Maker MV")

        assertEquals(EngineType.RPG_MV, EngineScanner.detectEngine(gameRoot).engine)
    }
}
