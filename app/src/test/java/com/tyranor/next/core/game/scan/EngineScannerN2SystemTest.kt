package com.tyranor.next.core.game.scan

import com.tyranor.next.core.engine.EngineType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EngineScannerN2SystemTest {
    @get:Rule val temp = TemporaryFolder()
    private val npa = byteArrayOf(78, 80, 65, 1, 0, 0, 0) + ByteArray(34)
    private val pak = ByteArray(0x114).apply { this[0] = 3; this[0x104] = 100 }

    @Test
    fun detectsScriptArchiveAndLooseBootAtGameRoot() {
        val root = temp.newFolder()
        root.resolve("index.html").createNewFile()
        root.resolve("NSS.NPA").writeBytes(npa)
        val found = EngineScanner.detectEngine(root)
        assertEquals(EngineType.N2SYSTEM, found.engine)
        assertEquals(EngineScanner.N2SYSTEM_MODULE_ALIAS, found.externalModuleAlias)
        assertEquals(EngineScanner.LAUNCH_TARGET_GAME_DIR, found.launchTarget)
        val loose = temp.newFolder()
        loose.resolve("nss").mkdir()
        loose.resolve("nss/boot.nss").writeText("boot")
        assertEquals(EngineType.N2SYSTEM, EngineScanner.detectEngine(loose).engine)
    }

    @Test
    fun requiresBothLegacyHeaderFieldsAndRootIni() {
        for (ini in listOf("game.ini", "SYS.INI")) {
            val root = temp.newFolder()
            val data = root.resolve("data.PAK")
            data.writeBytes(pak)
            assertNotEquals(EngineType.N2SYSTEM, EngineScanner.detectEngine(root).engine)
            root.resolve(ini).createNewFile()
            assertEquals(EngineType.N2SYSTEM, EngineScanner.detectEngine(root).engine)
            for (bad in listOf(pak.copyOf(4), pak.clone().apply { this[0] = 2 }, pak.clone().apply { this[0x104] = 0 })) {
                data.writeBytes(bad)
                assertNotEquals(EngineType.N2SYSTEM, EngineScanner.detectEngine(root).engine)
            }
        }
    }

    @Test
    fun rejectsUnrelatedArchivesAndPreservesKiriKiriPriority() {
        val root = temp.newFolder()
        root.resolve("script.mpk").createNewFile()
        root.resolve("system.mpk").createNewFile()
        root.resolve("voice.npa").writeBytes(npa)
        root.resolve("nss.npa").writeText("NPA")
        root.resolve("profiles.json").writeText("{}")
        assertNotEquals(EngineType.N2SYSTEM, EngineScanner.detectEngine(root).engine)
        root.resolve("data.xp3").createNewFile()
        root.resolve("nss.npa").writeBytes(npa)
        assertEquals(EngineType.KIRIKIRI, EngineScanner.detectEngine(root).engine)
    }
}
