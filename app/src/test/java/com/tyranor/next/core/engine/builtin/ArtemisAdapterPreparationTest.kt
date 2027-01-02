package com.tyranor.next.core.engine.builtin

import com.tyranor.next.core.settings.EngineSettingsStore
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ArtemisAdapterPreparationTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun offSkipsOrdinaryPatchButBlocksPendingJournal() {
        val pfs = File(folder.root, "hamidashi.pfs").apply {
            writeBytes(byteArrayOf(0x70, 0x66, 0x37, 0, 0, 0, 0))
        }

        assertTrue(applyArtemisBasePatchIfNeeded(folder.root.absolutePath, EngineSettingsStore.AUTO_PATCH_OFF))
        assertTrue(pfs.isFile)
        assertFalse(File(folder.root, "root.pfs").exists())

        val journal = File(folder.root, ".tyranor-artemis-pfs-normalize.journal")
        journal.writeText("corrupted\n", Charsets.UTF_8)
        assertFalse(applyArtemisBasePatchIfNeeded(folder.root.absolutePath, EngineSettingsStore.AUTO_PATCH_OFF))
        assertTrue(journal.isFile)
    }

    @Test
    fun cleanKernelPreparationBlocksPendingJournalButPureIntentDoesNotInspectIt() {
        val journal = File(folder.root, ".tyranor-artemis-pfs-normalize.journal")
        journal.writeText("corrupted\n")

        assertTrue(artemisCleanKernelNormalizationBlocked(folder.root.absolutePath, prepare = true))
        assertFalse(artemisCleanKernelNormalizationBlocked(folder.root.absolutePath, prepare = false))
        assertTrue(journal.isFile)
    }

    @Test
    fun autoAndAskBlockCorruptedJournalButCompleteNormalRename() {
        val corrupt = folder.newFolder("corrupt")
        File(corrupt, "hamidashi.pfs").writeBytes(byteArrayOf(0x70, 0x66, 0x37, 0, 0, 0, 0))
        val journal = File(corrupt, ".tyranor-artemis-pfs-normalize.journal")
        journal.writeText("corrupted\n", Charsets.UTF_8)
        for (strategy in listOf(EngineSettingsStore.AUTO_PATCH_AUTO, EngineSettingsStore.AUTO_PATCH_ASK)) {
            assertFalse(strategy, applyArtemisBasePatchIfNeeded(corrupt.absolutePath, strategy))
            assertTrue(strategy, journal.isFile)
        }

        for (strategy in listOf(EngineSettingsStore.AUTO_PATCH_AUTO, EngineSettingsStore.AUTO_PATCH_ASK)) {
            val dir = folder.newFolder("normal-$strategy")
            File(dir, "system.ini").writeText("[ANDROID]\nBOOT = system/first.iet\n")
            listOf("system/first.iet", "system/init.lua", "system/table/list_android.tbl").forEach {
                File(dir, it).apply {
                    parentFile?.mkdirs()
                    writeText("stub")
                }
            }
            File(dir, "hamidashi.pfs").writeBytes(byteArrayOf(0x70, 0x66, 0x37, 0, 0, 0, 0))
            assertTrue(strategy, applyArtemisBasePatchIfNeeded(dir.absolutePath, strategy))
            assertTrue(strategy, File(dir, "root.pfs").isFile)
            assertFalse(strategy, File(dir, "hamidashi.pfs").exists())
        }
    }
}
