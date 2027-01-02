package com.tyranor.next.core.engine.mkxp

import com.tyranor.next.core.game.save.GameSaveException
import com.tyranor.next.core.game.save.SaveErrorCode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MkxpOverlaySaveStoreTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private fun overlay(name: String = "overlay"): File = temporaryFolder.newFolder(name)

    private fun lower(name: String = "lower"): File = temporaryFolder.newFolder(name)

    private fun initOverlay(root: File, state: MkxpOverlaySaveStore.OverlayState = MkxpOverlaySaveStore.OverlayState()) {
        File(root, "upper").mkdirs()
        File(root, "meta/tx").mkdirs()
        File(root, "meta/tmp").mkdirs()
        File(root, "meta/state").writeText(MkxpOverlaySaveStore.serializeState(state), Charsets.UTF_8)
        File(root, "meta/format").writeText("${MkxpOverlaySaveStore.FORMAT_HEADER}\n", Charsets.UTF_8)
    }

    private fun writeState(root: File, state: MkxpOverlaySaveStore.OverlayState) {
        File(root, "meta/state").writeText(MkxpOverlaySaveStore.serializeState(state), Charsets.UTF_8)
    }

    private fun zip(entries: Map<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, content) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun zipNames(bytes: ByteArray): Set<String> {
        val names = LinkedHashSet<String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                names.add(entry.name)
                zip.closeEntry()
            }
        }
        return names
    }

    @Test
    fun stateEncodingRoundTripsNonAsciiPathsLikeNativeOverlay() {
        val state = MkxpOverlaySaveStore.OverlayState(
            whiteouts = setOf("中文目录/存档.rvdata2", "日本語/セーブ.dat", "with space/a%20b"),
            opaque = setOf("自定义目录"),
        )
        val encoded = MkxpOverlaySaveStore.serializeState(state)
        assertTrue(encoded.contains("W %E4%B8%AD%E6%96%87%E7%9B%AE%E5%BD%95/%E5%AD%98%E6%A1%A3.rvdata2"))
        assertTrue(encoded.contains("O %E8%87%AA%E5%AE%9A%E4%B9%89%E7%9B%AE%E5%BD%95"))
        assertEquals(state, MkxpOverlaySaveStore.parseState(encoded))
    }

    @Test
    fun deleteAllWhiteoutsLowerSavesSoTheyDoNotResurrect() {
        val overlay = overlay()
        val lower = lower()
        File(lower, "Save01.rvdata2").apply { parentFile?.mkdirs(); writeText("lower-save") }
        initOverlay(overlay)
        File(overlay, "upper/Save01.rvdata2").apply { parentFile?.mkdirs(); writeText("upper-save") }
        File(overlay, "upper/Save02.rvdata2").writeText("upper-only")
        File(overlay, "upper/mkxp.json").writeText("{\"config\":true}")
        File(overlay, "upper/screenshots/shot.png").apply { parentFile?.mkdirs(); writeText("png") }

        assertEquals(2, MkxpOverlaySaveStore.listVisibleSaves(overlay, lower).size)
        val deleted = MkxpOverlaySaveStore.deleteAll(overlay, lower)

        assertEquals(2, deleted)
        assertEquals(emptyList<String>(), MkxpOverlaySaveStore.listVisibleSaves(overlay, lower).map { it.relativePath })
        assertTrue(MkxpOverlaySaveStore.readState(overlay).whiteouts.contains("Save01.rvdata2"))
        // The lower directory is read-only and untouched.
        assertEquals("lower-save", File(lower, "Save01.rvdata2").readText())
        // Non-save upper files are preserved.
        assertTrue(File(overlay, "upper/mkxp.json").isFile)
        assertTrue(File(overlay, "upper/screenshots/shot.png").isFile)
        // The format marker and meta stay native-compatible.
        assertTrue(MkxpOverlaySaveStore.isHealthy(overlay))
        assertTrue(File(overlay, "meta/format").isFile)
    }

    @Test
    fun deleteAllKeepsOpaqueDirectoryPresentSoLowerChildrenStayHidden() {
        val overlay = overlay()
        val lower = lower()
        File(lower, "Saves/Save01.rvdata2").apply { parentFile?.mkdirs(); writeText("old") }
        File(lower, "Saves/Save02.rvdata2").writeText("old2")
        initOverlay(overlay, MkxpOverlaySaveStore.OverlayState(opaque = setOf("Saves")))
        File(overlay, "upper/Saves/Save01.rvdata2").apply { parentFile?.mkdirs(); writeText("new") }
        File(overlay, "upper/Saves/other.rvdata2").writeText("new2")

        val deleted = MkxpOverlaySaveStore.deleteAll(overlay, lower)

        assertEquals(2, deleted)
        assertEquals(emptyList<String>(), MkxpOverlaySaveStore.listVisibleSaves(overlay, lower).map { it.relativePath })
        val state = MkxpOverlaySaveStore.readState(overlay)
        assertTrue(state.opaque.contains("Saves"))
        assertFalse(state.whiteouts.contains("Saves"))
        assertTrue(File(overlay, "upper/Saves").isDirectory)
    }

    @Test
    fun exportIncludesVisibleSavesAndMarkerButNeverMeta() {
        val overlay = overlay()
        val lower = lower()
        File(lower, "Save01.rvdata2").apply { parentFile?.mkdirs(); writeText("lower-save") }
        File(lower, "Data/Scripts.rvdata2").apply { parentFile?.mkdirs(); writeText("scripts") }
        initOverlay(overlay)
        File(overlay, "upper/Save02.rvdata2").apply { parentFile?.mkdirs(); writeText("upper-save") }
        File(overlay, "upper/mkxp.json").writeText("{}")

        val out = ByteArrayOutputStream()
        val count = ZipOutputStream(out).use { zip ->
            MkxpOverlaySaveStore.exportToZip(overlay, lower, zip)
        }
        val names = zipNames(out.toByteArray())

        assertEquals(2, count)
        assertEquals(setOf("Save01.rvdata2", "Save02.rvdata2", MkxpOverlaySaveStore.ARCHIVE_MARKER), names)
        assertTrue(names.none { it.startsWith("meta/") || it == "meta" })
        assertFalse(names.contains("Data/Scripts.rvdata2"))
        assertFalse(names.contains("mkxp.json"))
    }

    @Test
    fun exportUsesSaveRelevantDeletionStateOnly() {
        val overlay = overlay()
        val lower = lower()
        File(lower, "Save01.rvdata2").apply { parentFile?.mkdirs(); writeText("lower") }
        File(lower, "Data/Scripts.rvdata2").apply { parentFile?.mkdirs(); writeText("scripts") }
        initOverlay(overlay, MkxpOverlaySaveStore.OverlayState(whiteouts = setOf("Data/Scripts.rvdata2", "Save01.rvdata2")))

        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip -> MkxpOverlaySaveStore.exportToZip(overlay, lower, zip) }
        val markerEntry = readEntry(out.toByteArray(), MkxpOverlaySaveStore.ARCHIVE_MARKER)
        assertNotNull(markerEntry)
        assertTrue(markerEntry!!.contains("Save01.rvdata2"))
        assertFalse(markerEntry.contains("Data/Scripts.rvdata2"))
        val preview = MkxpOverlaySaveStore.previewImport(overlay, lower, ByteArrayInputStream(out.toByteArray()))
        assertEquals(1, preview.whiteouts)
    }

    private fun readEntry(bytes: ByteArray, name: String): String? {
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.name == name) return zip.readBytes().toString(Charsets.UTF_8)
                zip.closeEntry()
            }
        }
        return null
    }

    @Test
    fun importReplacesSavesClearsRecreatedWhiteoutAndKeepsDeletedLowerHidden() {
        val overlay = overlay()
        val lower = lower()
        File(lower, "Save01.rvdata2").apply { parentFile?.mkdirs(); writeText("lower-1") }
        File(lower, "Save02.rvdata2").writeText("lower-2")
        File(lower, "Save03.rvdata2").writeText("lower-3")
        initOverlay(overlay, MkxpOverlaySaveStore.OverlayState(whiteouts = setOf("Save02.rvdata2")))
        File(overlay, "upper/Save03.rvdata2").apply { parentFile?.mkdirs(); writeText("upper-3") }
        File(overlay, "upper/mkxp.json").writeText("{\"keep\":true}")

        // Archive restores Save01 (from lower) and adds Save04, but omits Save03.
        val archive = zip(mapOf("Save01.rvdata2" to "restored-1", "Save04.rvdata2" to "imported-4"))
        val count = MkxpOverlaySaveStore.importFromZip(overlay, lower, ByteArrayInputStream(archive))

        assertEquals(2, count)
        val visible = MkxpOverlaySaveStore.listVisibleSaves(overlay, lower).map { it.relativePath }
        assertEquals(listOf("Save01.rvdata2", "Save04.rvdata2"), visible)
        assertEquals("restored-1", File(overlay, "upper/Save01.rvdata2").readText())
        assertFalse(File(overlay, "upper/Save03.rvdata2").exists())
        // Save02 stayed whiteouted (not in archive), Save03 became whiteouted (removed upper copy).
        val state = MkxpOverlaySaveStore.readState(overlay)
        assertTrue(state.whiteouts.contains("Save02.rvdata2"))
        assertTrue(state.whiteouts.contains("Save03.rvdata2"))
        assertFalse(state.whiteouts.contains("Save01.rvdata2"))
        // Lower files are never modified and hidden lower saves stay hidden.
        assertEquals("lower-1", File(lower, "Save01.rvdata2").readText())
        assertEquals("lower-3", File(lower, "Save03.rvdata2").readText())
        // Non-save upper file is preserved.
        assertTrue(File(overlay, "upper/mkxp.json").isFile)
    }

    @Test
    fun importCancellationRollsBackUpperAndState() {
        val overlay = overlay()
        val lower = lower()
        File(lower, "Save01.rvdata2").apply { parentFile?.mkdirs(); writeText("lower") }
        initOverlay(overlay)
        File(overlay, "upper/Save01.rvdata2").apply { parentFile?.mkdirs(); writeText("original") }
        val archive = zip(mapOf("Save01.rvdata2" to "new", "Save02.rvdata2" to "new2"))
        var calls = 0

        val thrown = assertThrows(CancellationException::class.java) {
            MkxpOverlaySaveStore.importFromZip(overlay, lower, ByteArrayInputStream(archive), checkCancelled = {
                calls++
                if (calls >= 6) throw CancellationException("cancelled")
            })
        }

        assertTrue(thrown is CancellationException)
        assertEquals("original", File(overlay, "upper/Save01.rvdata2").readText())
        assertFalse(File(overlay, "upper/Save02.rvdata2").exists())
        assertEquals(MkxpOverlaySaveStore.OverlayState(), MkxpOverlaySaveStore.readState(overlay))
        assertTrue(MkxpOverlaySaveStore.isHealthy(overlay))
    }

    @Test
    fun importRejectsTraversalAndDuplicateEntriesWithoutChangingOverlay() {
        val overlay = overlay()
        val lower = lower()
        initOverlay(overlay)
        File(overlay, "upper/Save01.rvdata2").apply { parentFile?.mkdirs(); writeText("keep") }
        val traversal = zip(mapOf("../escape.rvdata2" to "bad"))
        val error = assertThrows(GameSaveException::class.java) {
            MkxpOverlaySaveStore.importFromZip(overlay, lower, ByteArrayInputStream(traversal))
        }
        assertEquals(SaveErrorCode.ILLEGAL_ZIP_PATH, error.code)
        assertEquals("keep", File(overlay, "upper/Save01.rvdata2").readText())

        val duplicate = zip(mapOf("Save01.rvdata2" to "a", "save01.RVDATA2" to "b"))
        val duplicateError = assertThrows(GameSaveException::class.java) {
            MkxpOverlaySaveStore.importFromZip(overlay, lower, ByteArrayInputStream(duplicate))
        }
        assertEquals(SaveErrorCode.DUPLICATE_ZIP_ENTRY, duplicateError.code)
        assertEquals("keep", File(overlay, "upper/Save01.rvdata2").readText())
    }

    @Test
    fun legacyFolderImportClearsWhiteoutAndMakesRecreatedDirectoryOpaque() {
        val overlay = overlay()
        val lower = lower()
        File(lower, "Saves/Save01.rvdata2").apply { parentFile?.mkdirs(); writeText("lower-1") }
        File(lower, "Saves/Save02.rvdata2").writeText("lower-2")
        initOverlay(overlay, MkxpOverlaySaveStore.OverlayState(whiteouts = setOf("Saves")))
        val source = temporaryFolder.newFolder("legacy-source")
        File(source, "Saves/Save01.rvdata2").apply { parentFile?.mkdirs(); writeText("legacy-1") }
        val preview = MkxpLegacySaveImport.preview(source, MkxpOverlaySaveStore.upperRoot(overlay))

        val result = MkxpOverlaySaveStore.importLegacyFolder(overlay, preview)

        assertTrue(result is MkxpLegacySaveImportResult.Imported)
        val state = MkxpOverlaySaveStore.readState(overlay)
        assertFalse(state.whiteouts.contains("Saves"))
        assertTrue(state.opaque.contains("Saves"))
        assertEquals(listOf("Saves/Save01.rvdata2"), MkxpOverlaySaveStore.listVisibleSaves(overlay, lower).map { it.relativePath })
        assertEquals("legacy-1", File(overlay, "upper/Saves/Save01.rvdata2").readText())
        assertEquals("lower-2", File(lower, "Saves/Save02.rvdata2").readText())
    }

    @Test
    fun legacyUpperOnlyOverlayIsRepairedBeforeNativeLaunch() {
        val overlay = overlay()
        File(overlay, "upper/Save01.rvdata2").apply { parentFile?.mkdirs(); writeText("imported") }

        assertTrue(MkxpOverlaySaveStore.isHealthy(overlay))
        assertTrue(MkxpOverlaySaveStore.repairLegacyOverlayIfNeeded(overlay))

        assertTrue(MkxpOverlaySaveStore.isHealthy(overlay))
        assertEquals(MkxpOverlaySaveStore.FORMAT_HEADER, File(overlay, "meta/format").readText().trim())
        assertEquals(MkxpOverlaySaveStore.OverlayState(), MkxpOverlaySaveStore.readState(overlay))
        assertEquals("imported", File(overlay, "upper/Save01.rvdata2").readText())
        assertFalse(MkxpOverlaySaveStore.repairLegacyOverlayIfNeeded(overlay))
    }

    @Test
    fun corruptOverlayIsReportedUnavailableInsteadOfOverwritten() {
        val pendingJournal = overlay("journal")
        initOverlay(pendingJournal)
        File(pendingJournal, "meta/journal").writeText("TYRANOR-OVERLAY-JOURNAL 1\n")
        assertFalse(MkxpOverlaySaveStore.isHealthy(pendingJournal))

        val badFormat = overlay("format")
        initOverlay(badFormat)
        File(badFormat, "meta/format").writeText("OTHER\n")
        assertFalse(MkxpOverlaySaveStore.isHealthy(badFormat))

        val missingOpaque = overlay("opaque")
        initOverlay(missingOpaque, MkxpOverlaySaveStore.OverlayState(opaque = setOf("Saves")))
        assertFalse(MkxpOverlaySaveStore.isHealthy(missingOpaque))

        val corruptState = overlay("state")
        initOverlay(corruptState)
        File(corruptState, "meta/state").writeText("garbage")
        assertFalse(MkxpOverlaySaveStore.isHealthy(corruptState))
    }

    @Test
    fun fingerprintReflectsVisibleSavesAndMarkerRoundTripsThroughImport() {
        val overlay = overlay()
        val lower = lower()
        File(lower, "Save01.rvdata2").apply { parentFile?.mkdirs(); writeText("lower-1") }
        initOverlay(overlay)
        val first = MkxpOverlaySaveStore.fingerprint(overlay, lower)
        assertNotNull(first)
        File(overlay, "upper/Save01.rvdata2").apply { parentFile?.mkdirs(); writeText("changed") }
        val second = MkxpOverlaySaveStore.fingerprint(overlay, lower)
        assertNotNull(second)
        assertFalse(first == second)
        // Metadata snapshot matches the stable fingerprint and rejects nothing when unchanged.
        val (content, metadata) = MkxpOverlaySaveStore.snapshot(overlay, lower)
        assertEquals(second, content)
        assertEquals(MkxpOverlaySaveStore.metadataFingerprint(overlay, lower), metadata)

        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip -> MkxpOverlaySaveStore.exportToZip(overlay, lower, zip) }
        val fresh = overlay("fresh")
        initOverlay(fresh)
        val count = MkxpOverlaySaveStore.importFromZip(fresh, lower, ByteArrayInputStream(out.toByteArray()))
        assertEquals(1, count)
        assertEquals("changed", File(fresh, "upper/Save01.rvdata2").readText())
        assertEquals(second, MkxpOverlaySaveStore.fingerprint(fresh, lower))
    }

    @Test
    fun emptyOverlayHasNullFingerprintAndNoExportableFiles() {
        val overlay = overlay()
        val lower = lower()
        initOverlay(overlay)
        assertNull(MkxpOverlaySaveStore.fingerprint(overlay, lower))
        val out = ByteArrayOutputStream()
        val error = assertThrows(GameSaveException::class.java) {
            ZipOutputStream(out).use { zip -> MkxpOverlaySaveStore.exportToZip(overlay, lower, zip) }
        }
        assertEquals(SaveErrorCode.NO_EXPORTABLE_FILES, error.code)
    }

    @Test
    fun attachSavesRestoresVaultedFilesAndKeepsOmittedLowerHidden() {
        val overlay = overlay()
        val lower = lower()
        File(lower, "Save01.rvdata2").apply { parentFile?.mkdirs(); writeText("lower-1") }
        File(lower, "Save02.rvdata2").writeText("lower-2")
        initOverlay(overlay)
        val vault = temporaryFolder.newFolder("vault")
        File(vault, "Save01.rvdata2").writeText("vaulted-1")

        val count = MkxpOverlaySaveStore.attachSaves(overlay, lower, vault)

        assertEquals(1, count)
        assertEquals(listOf("Save01.rvdata2"), MkxpOverlaySaveStore.listVisibleSaves(overlay, lower).map { it.relativePath })
        assertEquals("vaulted-1", File(overlay, "upper/Save01.rvdata2").readText())
        assertTrue(MkxpOverlaySaveStore.readState(overlay).whiteouts.contains("Save02.rvdata2"))
    }

    @Test
    fun interruptedSwapRecoversPreviousUpperAndState() {
        val overlay = overlay()
        val lower = lower()
        File(lower, "Save01.rvdata2").apply { parentFile?.mkdirs(); writeText("lower") }
        initOverlay(overlay)
        File(overlay, "upper/Save01.rvdata2").apply { parentFile?.mkdirs(); writeText("original") }
        val work = File(overlay.parentFile, ".mkxp_save_work/${overlay.name}").apply { mkdirs() }
        File(work, "tx").writeText("prepared")
        File(work, "upper.backup/Save01.rvdata2").apply { parentFile?.mkdirs(); writeText("original") }
        File(work, "state.backup").writeText(MkxpOverlaySaveStore.serializeState(MkxpOverlaySaveStore.OverlayState()))
        File(overlay, "upper").deleteRecursively()
        File(work, "upper.staging/Save01.rvdata2").apply { parentFile?.mkdirs(); writeText("half") }

        val archive = zip(mapOf("Save02.rvdata2" to "new"))
        MkxpOverlaySaveStore.importFromZip(overlay, lower, ByteArrayInputStream(archive))

        assertEquals("new", File(overlay, "upper/Save02.rvdata2").readText())
        assertFalse(File(overlay, "upper/Save01.rvdata2").exists())
        assertTrue(MkxpOverlaySaveStore.readState(overlay).whiteouts.contains("Save01.rvdata2"))
    }

    @Test
    fun symlinksInsideUpperAreSkippedAndNotExported() {
        val overlay = overlay()
        val lower = lower()
        initOverlay(overlay)
        val outside = temporaryFolder.newFile("outside.rvdata2").apply { writeText("secret") }
        val link = File(overlay, "upper/link.rvdata2")
        try {
            java.nio.file.Files.createSymbolicLink(link.toPath(), outside.toPath())
        } catch (_: UnsupportedOperationException) {
            return
        } catch (_: IOException) {
            return
        }
        assertEquals(emptyList<String>(), MkxpOverlaySaveStore.listVisibleSaves(overlay, lower).map { it.relativePath })
    }
}
