package com.tyranor.next.core.engine.mkxp

import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MkxpLegacySaveImportTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun previewListsRelativePathsAndMarksUpperConflicts() {
        val source = temporaryFolder.newFolder("source")
        File(source, "Save01.rvdata").writeText("old-save")
        File(source, "sub").mkdirs()
        File(source, "sub/Save02.rvdata").writeText("another")
        val upper = temporaryFolder.newFolder("upper")
        File(upper, "Save01.rvdata").writeText("current-upper")

        val preview = MkxpLegacySaveImport.preview(source, upper)

        assertTrue(preview.rejected.isEmpty())
        assertEquals(listOf("Save01.rvdata", "sub/Save02.rvdata"), preview.entries.map { it.relativePath })
        assertTrue(preview.hasConflicts)
        assertEquals(1, preview.conflictCount)
        assertTrue(preview.entries.first { it.relativePath == "Save01.rvdata" }.conflictsWithUpper)
        assertFalse(preview.entries.first { it.relativePath == "sub/Save02.rvdata" }.conflictsWithUpper)
        assertEquals("old-save".length + "another".length.toLong(), preview.totalBytes)
    }

    @Test
    fun previewRejectsUnsafeNamesAndSkipsSymlinks() {
        val source = temporaryFolder.newFolder("unsafe")
        File(source, "..hidden").writeText("ok")
        val symlink = File(source, "link.rvdata")
        try {
            java.nio.file.Files.createSymbolicLink(symlink.toPath(), File(source, "..hidden").toPath())
        } catch (_: UnsupportedOperationException) {
            return // Windows without symlink privilege
        } catch (_: IOException) {
            return
        }
        val upper = temporaryFolder.newFolder("upper2")

        val preview = MkxpLegacySaveImport.preview(source, upper)

        assertEquals(listOf("..hidden"), preview.entries.map { it.relativePath })
        assertFalse(preview.entries.any { it.relativePath == "link.rvdata" })
    }

    @Test
    fun rejectedOversizedEntryDoesNotPolluteTotalForLaterEntries() {
        val source = temporaryFolder.newFolder("oversized")
        val big = File(source, "z-big.bin")
        // 4 GiB + 1 byte sparse file so the limit check triggers without writing data
        try {
            java.io.RandomAccessFile(big, "rw").use { it.setLength(MkxpLegacySaveImport.MAX_TOTAL_BYTES + 1) }
        } catch (_: IOException) {
            return
        }
        File(source, "a-small.rvdata").writeText("ok")
        File(source, "b-small.rvdata").writeText("ok2")
        val upper = temporaryFolder.newFolder("upper-oversized")

        val preview = MkxpLegacySaveImport.preview(source, upper)

        assertEquals(listOf("a-small.rvdata", "b-small.rvdata"), preview.entries.map { it.relativePath })
        assertEquals(1, preview.rejected.size)
        assertEquals("ok".length + "ok2".length.toLong(), preview.totalBytes)
    }

    @Test
    fun commitBacksUpPreviousUpperAndReplacesIt() {
        val source = temporaryFolder.newFolder("source2")
        File(source, "Save01.rvdata").writeText("imported")
        File(source, "Save02.rvdata").writeText("new")
        val upper = temporaryFolder.newFolder("upper3")
        File(upper, "Save01.rvdata").writeText("old-upper")
        File(upper, "unrelated.txt").writeText("keep")
        val preview = MkxpLegacySaveImport.preview(source, upper)

        val result = MkxpLegacySaveImport.commit(preview, upper)

        assertTrue(result is MkxpLegacySaveImportResult.Imported)
        val imported = result as MkxpLegacySaveImportResult.Imported
        assertEquals(2, imported.copied)
        assertEquals(1, imported.replaced)
        assertEquals("imported", File(upper, "Save01.rvdata").readText())
        assertEquals("new", File(upper, "Save02.rvdata").readText())
        assertEquals("keep", File(upper, "unrelated.txt").readText())
        // Backup was consumed after the durable swap; the upper layer is the new state.
        assertNull(imported.backup)
        assertFalse(File(upper, ".legacy_import_staging").exists())
        assertFalse(File(upper, ".legacy_import_backup").exists())
    }

    @Test
    fun cancelledCommitRestoresOriginalUpper() {
        val source = temporaryFolder.newFolder("source3")
        File(source, "Save01.rvdata").writeText("imported")
        val upper = temporaryFolder.newFolder("upper4")
        File(upper, "Save01.rvdata").writeText("old-upper")
        val preview = MkxpLegacySaveImport.preview(source, upper)

        var calls = 0
        val thrown = runCatching {
            MkxpLegacySaveImport.commit(preview, upper, checkCancelled = {
                calls += 1
                if (calls >= 3) throw kotlinx.coroutines.CancellationException("cancelled")
            })
        }.exceptionOrNull()

        assertTrue(thrown is kotlinx.coroutines.CancellationException)
        assertEquals("old-upper", File(upper, "Save01.rvdata").readText())
        assertFalse(File(upper, "Save02.rvdata").exists())
        // scratch directories must not remain inside the overlay root
        assertFalse(File(upper, ".legacy_import_staging").exists())
    }

    @Test
    fun failedCopyRestoresOriginalUpper() {
        val source = temporaryFolder.newFolder("source4")
        val missing = File(source, "Save01.rvdata").apply { writeText("x") }
        val upper = temporaryFolder.newFolder("upper5")
        File(upper, "Save01.rvdata").writeText("old-upper")
        val preview = MkxpLegacySaveImport.preview(source, upper)
        missing.delete()

        val result = MkxpLegacySaveImport.commit(preview, upper)

        assertTrue(result is MkxpLegacySaveImportResult.Rejected)
        assertEquals("old-upper", File(upper, "Save01.rvdata").readText())
    }

    @Test
    fun emptySelectionIsRejected() {
        val source = temporaryFolder.newFolder("empty")
        val upper = temporaryFolder.newFolder("upper6")

        val preview = MkxpLegacySaveImport.preview(source, upper)

        assertTrue(preview.isEmpty)
        assertTrue(preview.rejected.contains(MkxpLegacySaveRejection.EmptySelection))
        val result = MkxpLegacySaveImport.commit(preview, upper)
        assertEquals(MkxpLegacySaveImportResult.Rejected(MkxpLegacySaveRejection.EmptySelection), result)
    }

    @Test
    fun unsafeRelativePathsAreRejected() {
        assertFalse(MkxpLegacySaveImport.isSafeRelative("../escape"))
        assertFalse(MkxpLegacySaveImport.isSafeRelative("/abs"))
        assertFalse(MkxpLegacySaveImport.isSafeRelative("a\\b"))
        assertFalse(MkxpLegacySaveImport.isSafeRelative(""))
        assertTrue(MkxpLegacySaveImport.isSafeRelative("Save01.rvdata"))
        assertTrue(MkxpLegacySaveImport.isSafeRelative("sub/Save02.rvdata"))
    }

    @Test
    fun interruptedSwapWithBackupAndStagingRestoresPreviousUpper() {
        val source = temporaryFolder.newFolder("source5")
        File(source, "Save01.rvdata").writeText("imported")
        val overlay = temporaryFolder.newFolder("overlay")
        val upper = File(overlay, "upper").apply { mkdirs() }
        File(upper, "Save01.rvdata").writeText("old-upper")
        // Simulate a crash after upper was renamed to backup and staging was built.
        val work = File(temporaryFolder.root, ".mkxp_legacy_import").apply { mkdirs() }
        val key = "${overlay.name}_upper"
        val backup = File(work, "${key}_backup").apply { mkdirs() }
        File(backup, "Save01.rvdata").writeText("old-upper")
        File(work, "${key}_staging").mkdirs()
        upper.deleteRecursively()
        val preview = MkxpLegacySaveImport.preview(source, upper)

        val result = MkxpLegacySaveImport.commit(preview, upper)

        assertTrue(result is MkxpLegacySaveImportResult.Imported)
        // Recovery restored the old upper first, then applied the import on top.
        assertEquals("imported", File(upper, "Save01.rvdata").readText())
        assertFalse(backup.exists())
        assertFalse(File(work, "${key}_staging").exists())
    }

    @Test
    fun committedSwapWithLeftoverBackupKeepsNewUpper() {
        val source = temporaryFolder.newFolder("source6")
        File(source, "Save01.rvdata").writeText("next-import")
        val overlay = temporaryFolder.newFolder("overlay2")
        val upper = File(overlay, "upper").apply { mkdirs() }
        File(upper, "Save01.rvdata").writeText("already-committed")
        val work = File(temporaryFolder.root, ".mkxp_legacy_import").apply { mkdirs() }
        val key = "${overlay.name}_upper"
        val backup = File(work, "${key}_backup").apply { mkdirs() }
        File(backup, "Save01.rvdata").writeText("older-upper")
        val preview = MkxpLegacySaveImport.preview(source, upper)

        val result = MkxpLegacySaveImport.commit(preview, upper)

        assertTrue(result is MkxpLegacySaveImportResult.Imported)
        assertEquals("next-import", File(upper, "Save01.rvdata").readText())
        assertFalse(backup.exists())
    }
}
