package com.tyranor.next.core.game.dossier

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DossierSaveVaultTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var files: File
    private lateinit var external: File
    private lateinit var vault: DossierSaveVault

    @Before
    fun setUp() {
        files = temp.newFolder("files")
        external = temp.newFolder("external")
        vault = DossierSaveVault(listOf(files, external))
    }

    private fun save(directory: File, name: String = "a.sav", text: String = "one") =
        File(directory, name).apply { parentFile!!.mkdirs(); writeText(text) }

    @Test
    fun savesTravelFromTheOldPathToTheNewOne() {
        val old = File(external, "save/old").also { save(it, "sub/a.sav") }
        assertTrue(vault.park("id", "ONS", old))
        assertFalse(old.exists())
        // 留在同一个存储根内，移动是改名而不是跨卷复制。
        assertTrue(vault.saves("id").single().slot.toPath().startsWith(external.toPath()))

        val moved = File(external, "save/new")
        assertTrue(vault.restore("id", "ONS", moved))
        assertEquals("one", File(moved, "sub/a.sav").readText())
        assertTrue(vault.saves("id").isEmpty())
    }

    @Test
    fun existingSavesAreNeverOverwritten() {
        val old = File(files, "krkr/old").also { save(it) }
        vault.park("id", "KIRIKIRI", old)
        val occupied = File(files, "krkr/new").also { save(it, text = "current") }
        assertFalse(vault.restore("id", "KIRIKIRI", occupied))
        assertEquals("current", File(occupied, "a.sav").readText())
        assertEquals("one", File(vault.saves("id").single().data, "a.sav").readText())
    }

    @Test
    fun anotherEnginesSavesAreNotApplied() {
        vault.park("id", "ONS", File(files, "save").also { save(it) })
        assertFalse(vault.restore("id", "XSYS4", File(files, "target")))
        assertEquals("ONS", vault.saves("id").single().engine)
    }

    @Test
    fun repeatedParkingKeepsEverySaveAndRestoresTheLatest() {
        val directory = File(files, "save")
        save(directory, text = "first")
        vault.park("id", "ONS", directory)
        save(directory, text = "second")
        vault.park("id", "ONS", directory)
        assertEquals(2, vault.saves("id").size)
        vault.restore("id", "ONS", directory)
        assertEquals("second", File(directory, "a.sav").readText())
        assertEquals("first", File(vault.saves("id").single().data, "a.sav").readText())
    }

    @Test
    fun interruptedImportBackupMovesWithTheSave() {
        val directory = File(files, "save")
        val backup = File(files, "save.import_backup").also { save(it, text = "backup") }
        assertTrue(vault.park("id", "ONS", directory, listOf(backup)))
        assertFalse(backup.exists())
        assertTrue(vault.restore("id", "ONS", File(files, "next")))
        assertEquals("backup", File(files, "next.import_backup/a.sav").readText())
    }

    @Test
    fun sharedDirectoryIsCopiedAndLeftInPlace() {
        val shared = File(files, "save").also { save(it) }
        assertTrue(vault.copyIn("id", "ONS", shared))
        assertEquals("one", File(shared, "a.sav").readText())
        assertEquals("one", File(vault.saves("id").single().data, "a.sav").readText())
    }

    @Test
    fun replayedCopyDoesNotKeepADuplicate() {
        val directory = File(external, "save/shared").also { save(it) }
        assertTrue(vault.copyIn("id", "ONS", directory))
        assertTrue(vault.copyIn("id", "ONS", directory))
        assertEquals(1, vault.saves("id").size)
        // 内容变过就另存一份。
        save(directory, text = "two")
        assertTrue(vault.copyIn("id", "ONS", directory))
        assertEquals(2, vault.saves("id").size)
    }

    @Test
    fun emptyDirectoriesDoNotCreateSaves() {
        assertFalse(vault.park("id", "ONS", File(files, "missing")))
        assertFalse(vault.park("id", "ONS", File(files, "empty").apply { mkdirs() }))
        assertTrue(vault.saves("id").isEmpty())
    }

    @Test
    fun versionsAreCollectedOnceAndDeletedOnlyWithTheDossier() {
        val versions = File(files, "versions").also { save(it, "v1.zip"); save(it, "v2.zip") }
        vault.parkVersions("id", versions)
        assertFalse(versions.exists())
        save(versions, "v2.zip")
        vault.parkVersions("id", versions)
        assertEquals(listOf("v1.zip", "v2.zip"), vault.versions("id").map(File::getName))
        vault.park("other", "ONS", File(files, "save").also { save(it) })
        vault.delete("id")
        assertTrue(vault.versions("id").isEmpty())
        assertEquals(1, vault.saves("other").size)
    }

    @Test
    fun damagedIdsCannotEscapeTheVault() {
        assertThrows(IllegalArgumentException::class.java) { vault.delete("../krkr_saves") }
    }

    @Test
    fun interruptedParkingStillRestoresTheMainSave() {
        // 第一次只移走了同级备份就中断：备份在 1 号槽位，本体仍在原处。
        val directory = File(files, "save/a").also { save(it, text = "main") }
        val backup = File(files, "save/a.import_backup").also { save(it, text = "backup") }
        File(files, "game_dossiers/id/saves/ONS-1").mkdirs()
        assertTrue(backup.renameTo(File(files, "game_dossiers/id/saves/ONS-1/data.import_backup")))

        assertTrue(vault.park("id", "ONS", directory))
        val target = File(files, "save/b")
        assertTrue(vault.restore("id", "ONS", target))
        assertEquals("main", File(target, "a.sav").readText())
        // 备份没有丢，仍可随档案导出。
        assertEquals("backup", DossierSaveVault.files(vault.saves("id").single().slot).single().readText())
    }

    @Test
    fun slotWithOnlyABackupNeverHidesTheMainSave() {
        vault.park("id", "ONS", File(files, "save/a").also { save(it, text = "main") })
        save(File(files, "game_dossiers/id/saves/ONS-2/data.import_backup"), text = "backup")
        val target = File(files, "save/b")
        assertTrue(vault.restore("id", "ONS", target))
        assertEquals("main", File(target, "a.sav").readText())
    }
}
