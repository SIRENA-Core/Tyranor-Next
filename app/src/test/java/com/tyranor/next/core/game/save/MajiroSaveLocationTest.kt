package com.tyranor.next.core.game.save

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.save.sync.migratesSavesOnExternalLaunch
import com.tyranor.next.core.game.save.sync.requiresExternalSaveExitConfirmation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MajiroSaveLocationTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun resolvesOnlyTheHostSaveFolderWithoutCreatingIt() {
        val root = temporaryFolder.newFolder("game").canonicalFile
        fun location() = GameSaveManager.majiroSaveLocation(root, "game") { it.canonicalFile }
        val expected = root.resolve("savedata")
        assertEquals(expected, location().directory)
        assertFalse(expected.exists())
        val existing = root.resolve("SaveData").apply { mkdir() }
        assertEquals(existing, location().directory)
        assertTrue(location().available)
        assertTrue(requiresExternalSaveExitConfirmation(EngineType.MAJIRO, 30))
        assertTrue(migratesSavesOnExternalLaunch(EngineType.MAJIRO))
    }

    @Test
    fun recoversOriginalCaseThroughAnotherUri() {
        val root = temporaryFolder.newFolder("restore").canonicalFile
        val original = root.resolve("SaveData").apply { mkdir() }
        val backup = root.resolve("SaveData.import_backup")
        val staging = root.resolve("SaveData.import_staging").apply { mkdir() }
        original.resolve("majiro_last.sav").writeText("previous")
        val tx = SaveImportTransaction(original, "game")
        tx.prepare(staging)
        assertTrue(original.renameTo(backup))
        fun resolve(uri: String) = GameSaveManager.majiroSaveLocation(root, uri) { it }.directory
        assertEquals(original, resolve("different"))
        assertTrue(backup.isDirectory)
        assertEquals(original, resolve("game"))
        assertFalse(original.exists())
        SaveImportTransaction(original, "different", physicalIdentity = true).restoreMissingForLaunch()
        assertEquals("previous", original.resolve("majiro_last.sav").readText())
    }

    @Test
    fun rejectsAmbiguousOwnershipOnlyWhileRecordAndBackupCoexist() {
        val root = temporaryFolder.newFolder("pending").canonicalFile
        val backup = root.resolve("SaveData.import_backup").apply { mkdir() }
        val record = root.resolve("SaveData.import_transaction")
        fun resolve() = GameSaveManager.majiroSaveLocation(root, "game") { it }.directory
        val default = root.resolve("savedata")
        assertEquals(default, resolve())
        record.writeText("{")
        assertEquals(null, resolve())
        record.writeText("""{"uri":"game","token":""}""")
        assertEquals(null, resolve())
        record.writeText("""{"uri":"game","token":"pending"}""")
        val live = root.resolve("SAVEDATA").apply { mkdir() }
        assertEquals(null, resolve())
        assertTrue(live.delete())
        assertTrue(backup.delete())
        assertEquals(default, resolve())
    }

    @Test
    fun pendingExactNameOutranksOtherSpellingsAndRestoresOverEmptyReplacement() {
        val root = temporaryFolder.newFolder("priority").canonicalFile
        val original = root.resolve("savedata")
        val backup = root.resolve("savedata.import_backup").apply { mkdir() }
        backup.resolve("slot.sav").writeText("old")
        val tx = SaveImportTransaction(original, "game")
        tx.prepare(root.resolve("staging").apply { mkdir() })
        val other = root.resolve("SaveData").apply { mkdir() }
        if (original.exists()) assertTrue(other.delete()) // Case-insensitive filesystem.
        val selected = GameSaveManager.majiroSaveLocation(root, "game") { it }.directory
        assertEquals(original, selected)
        assertTrue(original.mkdir())
        tx.restoreMissingForLaunch()
        assertEquals("old", original.resolve("slot.sav").readText())
        assertFalse(backup.exists())
    }

    @Test
    fun protectsNonEmptyReplacementAndCommittedImport() {
        val root = temporaryFolder.newFolder("replacement").canonicalFile
        val original = root.resolve("savedata").apply { mkdir() }
        val backup = root.resolve("savedata.import_backup").apply { mkdir() }
        val staging = root.resolve("staging").apply { mkdir() }
        val tx = SaveImportTransaction(original, "game")
        tx.prepare(staging)
        val slot = original.resolve("slot.sav").apply { writeText("new") }
        backup.resolve("slot.sav").writeText("old")
        tx.restoreMissingForLaunch()
        assertEquals("new", slot.readText())
        val orphan = root.listFiles()!!.single { it.name.startsWith("savedata.import_orphan_") }
        assertEquals("old", orphan.resolve("slot.sav").readText())
        assertTrue(backup.mkdir())
        tx.prepare(staging)
        assertTrue(slot.delete())
        assertTrue(original.delete())
        assertTrue(staging.renameTo(original))
        tx.restoreMissingForLaunch()
        assertTrue(tx.committed())
        assertTrue(backup.exists())
    }

    @Test
    fun failedRecordCleanupRetainsProofAndALoneMarkerDoesNotBlockLaunch() {
        val root = temporaryFolder.newFolder("cleanup").canonicalFile
        val destination = root.resolve("SaveData")
        val backup = root.resolve("SaveData.import_backup").apply { mkdir() }
        val staging = root.resolve("staging").apply { mkdir() }
        val tx = SaveImportTransaction(destination, "game", physicalIdentity = true)
        tx.prepare(staging)
        staging.resolve("slot.sav").writeText("new")
        assertTrue(staging.renameTo(destination))
        val record = root.resolve("SaveData.import_transaction")
        val held = root.resolve("held")
        assertTrue(record.renameTo(held))
        assertTrue(record.mkdir())
        val blocker = record.resolve("block").apply { createNewFile() }
        assertTrue(runCatching { tx.clear() }.exceptionOrNull() is GameSaveException)
        assertTrue(blocker.delete())
        assertTrue(record.delete())
        assertTrue(held.renameTo(record))
        assertTrue(tx.committed())
        assertTrue(record.delete())
        tx.restoreMissingForLaunch()
        assertEquals("new", destination.resolve("slot.sav").readText())
        assertTrue(backup.isDirectory)
    }

    @Test
    fun rejectsAFileInPlaceOfSaveDirectory() {
        val root = temporaryFolder.newFolder("game")
        root.resolve("savedata").createNewFile()
        assertFalse(GameSaveManager.majiroSaveLocation(root, "game") { it.canonicalFile }.available)
    }

    @Test
    fun excludesOnlyHiddenTemporaryFilesForMajiro() {
        for (name in listOf(".slot.123.2.tmp", ".tyn-probe-uuid.tmp", ".slot.migrate.uuid.tmp")) {
            for (engine in EngineType.entries) {
                assertEquals(engine == EngineType.MAJIRO, GameSaveManager.isMajiroTemporary(engine, name))
            }
        }
        for (name in listOf("slot.tmp", ".slot.sav", ".game.tmp.dat")) {
            assertFalse(GameSaveManager.isMajiroTemporary(EngineType.MAJIRO, name))
        }
    }

    @Test
    fun acceptsOnlyAnUnambiguousExtraPcDirectory() {
        val zip = temporaryFolder.newFolder("wrapped")
        val game = zip.resolve("GameName").apply { mkdir() }
        val saves = game.resolve("SaveData").apply { mkdir() }
        saves.resolve("slot.sav").writeText("slot")
        assertEquals(saves, GameSaveManager.unwrapOuterDirs(zip, EngineType.MAJIRO))
        assertEquals(zip, GameSaveManager.unwrapOuterDirs(zip, EngineType.AGE))
        game.resolve("readme.txt").writeText("manual")
        assertEquals(zip, GameSaveManager.unwrapOuterDirs(zip, EngineType.MAJIRO))
    }

    @Test
    fun acceptsOnePcWrapperAndKeepsFlatExports() {
        val root = temporaryFolder.newFolder("zip")
        val saves = root.resolve("SaveData").apply { mkdir() }
        saves.resolve("majiro_last.sav").writeBytes(byteArrayOf(1, 2, 3))
        assertEquals(saves, GameSaveManager.unwrapOuterDirs(root, EngineType.MAJIRO))
        assertEquals(saves, GameSaveManager.unwrapOuterDirs(saves, EngineType.MAJIRO))
    }
}
