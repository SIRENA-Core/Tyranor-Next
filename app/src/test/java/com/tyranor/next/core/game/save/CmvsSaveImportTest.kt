package com.tyranor.next.core.game.save

import com.tyranor.next.core.engine.EngineType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class CmvsSaveImportTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder(File(System.getProperty("java.io.tmpdir")).canonicalFile)

    private fun File.write(relative: String, content: String = relative): File =
        resolve(relative).apply {
            parentFile?.mkdirs()
            writeText(content)
        }

    private fun cmvsZip(name: String, entries: Map<String, String>): File {
        val archive = File(temporaryFolder.root, name)
        ZipOutputStream(archive.outputStream()).use { zip ->
            for ((path, content) in entries) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
        }
        return archive
    }

    private fun importCmvsZip(archive: File, destination: File): Int {
        val staging = temporaryFolder.newFolder().canonicalFile
        val extracted = archive.inputStream().use { GameSaveManager.extractZipWithMetadata(it, staging) }
        val source = GameSaveManager.unwrapOuterDirs(
            staging, EngineType.CMVS, preserveRoot = extracted.preserveRoot,
        )
        return GameSaveManager.importSaveDirectory(destination, { false }) { source }
    }

    @Test
    fun unwrapsSoleSaveWrapperCaseInsensitively() {
        for (wrapper in listOf("save", "SAVE", "Save")) {
            val extracted = temporaryFolder.newFolder()
            extracted.write("$wrapper/save000.dat", "slot")
            extracted.write("$wrapper/system.dat", "system")

            val root = GameSaveManager.unwrapOuterDirs(extracted, EngineType.CMVS)
            assertEquals(extracted.resolve(wrapper).absolutePath, root.absolutePath)
            assertTrue(File(root, "save000.dat").isFile)
            assertTrue(File(root, "system.dat").isFile)
        }
    }

    @Test
    fun acceptsRecognizedCmvsFilesInsideSaveWrapper() {
        val names = listOf(
            "save000.dat", "save999.dat", "system.dat", "system.bak", "save000.bak",
            "cmvs.cfg", "cmvs.cfg.bak", "cvns.cfg", "cvns.cfg.bak",
        )
        val extracted = temporaryFolder.newFolder()
        names.forEach { extracted.write("save/$it", it) }

        val root = GameSaveManager.unwrapOuterDirs(extracted, EngineType.CMVS)
        assertEquals(extracted.resolve("save").absolutePath, root.absolutePath)
        assertEquals(names.toSet(), root.list()!!.toSet())
    }

    @Test
    fun preservesFlatUnmarkedAndMarkedCmvsExports() {
        for (preserveRoot in listOf(false, true)) {
            val extracted = temporaryFolder.newFolder()
            extracted.write("save000.dat", "slot")
            extracted.write("system.dat", "system")

            val root = GameSaveManager.unwrapOuterDirs(
                extracted, EngineType.CMVS, preserveRoot = preserveRoot,
            )
            assertEquals(extracted.absolutePath, root.absolutePath)
            assertTrue(root.resolve("save000.dat").isFile)
        }
    }

    @Test
    fun preservesRootMarkedTyranorExportWithSoleSaveDirectory() {
        val extracted = temporaryFolder.newFolder()
        extracted.write("save/save000.dat", "slot")
        extracted.write("save/system.dat", "system")

        val root = GameSaveManager.unwrapOuterDirs(
            extracted, EngineType.CMVS, preserveRoot = true,
        )
        assertEquals(extracted.absolutePath, root.absolutePath)
        assertTrue(root.resolve("save/save000.dat").isFile)
    }

    @Test
    fun preservesUnrelatedAndMixedTrees() {
        val cases = listOf(
            listOf("save/save000.dat", "save/readme.txt"),
            listOf("save/save000.dat", "save/extra/slot.dat"),
            listOf("save/readme.txt"),
            listOf("save/Save000.DAT", "save/System.Dat"),
            listOf("save/cmvs.cfg"),
            listOf("save/system.bak"),
            listOf("save/save000.dat", "readme.txt"),
            listOf("backup/save000.dat", "backup/system.dat"),
            listOf("outer/save/save000.dat", "outer/save/system.dat"),
            emptyList(),
        ) + listOf("system.bak", "save000.bak", "cmvs.cfg.bak", "cvns.cfg.bak").map {
            listOf("save/save001.dat", "save/$it")
        }
        for (paths in cases) {
            val extracted = temporaryFolder.newFolder()
            if (paths.isEmpty()) extracted.resolve("save").mkdirs()
            paths.forEach { extracted.write(it) }

            val root = GameSaveManager.unwrapOuterDirs(extracted, EngineType.CMVS)
            assertEquals(paths.toString(), extracted.absolutePath, root.absolutePath)
        }
    }

    @Test
    fun preservesSymlinkedWrapperAndEntries() {
        val outside = temporaryFolder.newFolder()
        outside.write("save000.dat", "outside")

        val linkedWrapper = temporaryFolder.newFolder()
        Files.createSymbolicLink(linkedWrapper.resolve("save").toPath(), outside.toPath())
        assertEquals(
            linkedWrapper.absolutePath,
            GameSaveManager.unwrapOuterDirs(linkedWrapper, EngineType.CMVS).absolutePath,
        )

        val linkedEntry = temporaryFolder.newFolder()
        val saveDir = linkedEntry.resolve("save").apply { mkdirs() }
        Files.createSymbolicLink(saveDir.resolve("save000.dat").toPath(), outside.resolve("save000.dat").toPath())
        assertEquals(
            linkedEntry.absolutePath,
            GameSaveManager.unwrapOuterDirs(linkedEntry, EngineType.CMVS).absolutePath,
        )
    }

    @Test
    fun leavesOtherEnginesSaveWrapperUnchanged() {
        for (engine in listOf(EngineType.SOFTPAL, EngineType.FVP, EngineType.KIRIKIRI)) {
            val extracted = temporaryFolder.newFolder()
            extracted.write("save/save000.dat", "slot")
            extracted.write("save/system.dat", "system")

            val root = GameSaveManager.unwrapOuterDirs(extracted, engine)
            assertEquals(engine.name, extracted.absolutePath, root.absolutePath)
        }
    }

    @Test
    fun writerMarksCmvsAndQlieRootsOnly() {
        assertTrue(GameSaveManager.marksTyranorSaveRoot(EngineType.CMVS))
        assertTrue(GameSaveManager.marksTyranorSaveRoot(EngineType.QLIE))
        assertFalse(GameSaveManager.marksTyranorSaveRoot(EngineType.SOFTPAL))
        assertFalse(GameSaveManager.marksTyranorSaveRoot(EngineType.KIRIKIRI))
    }

    @Test
    fun cmvsExportRoundTripKeepsRootMarkedSaveDirectory() {
        val saveRoot = temporaryFolder.newFolder().canonicalFile
        saveRoot.write("save/save000.dat", "slot")
        saveRoot.write("save/system.dat", "system")
        val archive = File(temporaryFolder.root, "cmvs_export.zip")
        ZipOutputStream(archive.outputStream()).use { zip ->
            assertEquals(
                2,
                GameSaveManager.writeZipContents(
                    root = saveRoot,
                    directory = saveRoot,
                    zip = zip,
                    entries = mutableSetOf(),
                    exclude = { false },
                    markTyranorSaveRoot = GameSaveManager.marksTyranorSaveRoot(EngineType.CMVS),
                ),
            )
        }
        val staging = temporaryFolder.newFolder().canonicalFile
        val extracted = archive.inputStream().use { GameSaveManager.extractZipWithMetadata(it, staging) }
        assertTrue(extracted.preserveRoot)
        val source = GameSaveManager.unwrapOuterDirs(
            staging, EngineType.CMVS, preserveRoot = extracted.preserveRoot,
        )
        assertEquals(staging.absolutePath, source.absolutePath)
        val destination = temporaryFolder.newFolder().canonicalFile
        assertEquals(2, GameSaveManager.importSaveDirectory(destination, { false }) { source })
        assertEquals("slot", destination.resolve("save/save000.dat").readText())
        assertEquals("system", destination.resolve("save/system.dat").readText())
        assertFalse(destination.resolve("save000.dat").exists())
    }

    @Test
    fun pcArchiveImportUnwrapsSaveWrapperThroughImportTransaction() {
        val archive = cmvsZip(
            "pc_cmvs.zip",
            mapOf("save/save000.dat" to "slot", "save/system.dat" to "system"),
        )
        val staging = temporaryFolder.newFolder().canonicalFile
        val extracted = archive.inputStream().use { GameSaveManager.extractZipWithMetadata(it, staging) }
        assertFalse(extracted.preserveRoot)
        val source = GameSaveManager.unwrapOuterDirs(
            staging, EngineType.CMVS, preserveRoot = extracted.preserveRoot,
        )
        val destination = temporaryFolder.newFolder().canonicalFile
        destination.resolve("save").apply { mkdirs() }.resolve("old.dat").writeText("old")
        val transaction = SaveImportTransaction(destination, "content://games/cmvs")

        val copied = GameSaveManager.importSaveDirectory(
            destination, { false }, transaction = transaction,
        ) { source }

        assertEquals(2, copied)
        assertEquals("slot", destination.resolve("save000.dat").readText())
        assertEquals("system", destination.resolve("system.dat").readText())
        assertFalse(destination.resolve("save").exists())
        assertFalse(transaction.committed())
        assertFalse(File(destination.parentFile, "${destination.name}.import_backup").exists())
    }

    @Test
    fun legacyFlatCmvsArchiveImportsAtUserRoot() {
        val archive = cmvsZip(
            "flat_cmvs.zip",
            mapOf("save000.dat" to "slot", "system.dat" to "system"),
        )
        val destination = temporaryFolder.newFolder().canonicalFile

        assertEquals(2, importCmvsZip(archive, destination))

        assertEquals("slot", destination.resolve("save000.dat").readText())
        assertEquals("system", destination.resolve("system.dat").readText())
        assertFalse(destination.resolve("save").exists())
    }

    @Test
    fun mixedArchiveIsPreservedThroughImport() {
        val archive = cmvsZip(
            "mixed_cmvs.zip",
            mapOf("save/save000.dat" to "slot", "save/readme.txt" to "keep"),
        )
        val destination = temporaryFolder.newFolder().canonicalFile

        assertEquals(2, importCmvsZip(archive, destination))

        assertEquals("slot", destination.resolve("save/save000.dat").readText())
        assertEquals("keep", destination.resolve("save/readme.txt").readText())
        assertFalse(destination.resolve("save000.dat").exists())
    }
}
