package com.tyranor.next.core.game.scan

import com.tyranor.next.core.engine.EngineType
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EngineScannerMajiroTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun cacheKeepsShortAndFullProbesIndependentInBothOrders() {
        val arc = temporaryFolder.newFile("system.arc").apply { writeBytes(ByteArray(128)) }
        for (limits in listOf(listOf(15, 128), listOf(128, 15))) {
            val session = EngineScanner.FileScanSession()
            for (limit in limits) assertEquals(limit, session.readHead(arc, limit)?.size)
        }
    }

    @Test
    fun detectsAllThreeArchiveVersionsWithoutAnExecutable() {
        for (version in 1..3) {
            val root = temporaryFolder.newFolder("game$version")
            root.resolve("part01.ARC").writeBytes("MajiroArcV$version.000".toByteArray() + ByteArray(32))
            val detection = EngineScanner.detectEngine(root)
            assertEquals(EngineType.MAJIRO, detection.engine)
            assertEquals(EngineScanner.MAJIRO_MODULE_ALIAS, detection.externalModuleAlias)
            assertEquals(EngineScanner.LAUNCH_TARGET_GAME_DIR, detection.launchTarget)
        }
    }

    @Test
    fun rejectsNamesDirectoriesOtherFormatsAndIncompleteSignatures() {
        val root = temporaryFolder.newFolder("Majiro")
        root.resolve("start.mjo").mkdir()
        root.resolve("Majiro.exe").createNewFile()
        root.resolve("script.pak").writeText("MajiroArcV1.000")
        root.resolve("other.arc").writeText("not a Majiro archive")
        root.resolve("broken.arc").writeText("MajiroArcV3.00")
        root.resolve("bad.arc").writeText("MajiroArcV1.010")
        root.resolve("data").mkdir()
        root.resolve("data/start.mjo").createNewFile()
        assertEquals(EngineType.UNKNOWN, EngineScanner.detectEngine(root).engine)
    }

    @Test
    fun looseEntryOutranksWebAttachmentsButNotAnotherEngine() {
        val root = temporaryFolder.newFolder("mixed")
        root.resolve("START.MJO").createNewFile()
        root.resolve("index.html").createNewFile()
        root.resolve("guide.swf").createNewFile()
        assertEquals(EngineType.MAJIRO, EngineScanner.detectEngine(root).engine)
        root.resolve("startup.tjs").createNewFile()
        assertEquals(EngineType.KIRIKIRI, EngineScanner.detectEngine(root).engine)
    }

    @Test
    fun sharedScannerSkipsUnreadableArchiveAndStopsAfterFirstMatch() {
        val reads = mutableListOf<String>()
        val detection = EngineScanner.detectEngine(
            children = listOf("other.pak", "bad.arc", "valid.arc", "later.arc"),
            nameOf = { it },
            isDirectory = { false },
            childrenOf = { emptyList() },
            arcHeadOf = {
                reads.add(it)
                if (it == "valid.arc") "MajiroArcV2.000".toByteArray() else null
            },
        )
        assertEquals(EngineType.MAJIRO, detection.engine)
        assertEquals(listOf("bad.arc", "valid.arc"), reads)
    }
}
