package com.tyranor.next.core.engine.external

import com.tyranor.next.core.settings.EngineSettingsStore
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

class RenPyRuntimeEnvironmentTest {

    private val migrationReadme = "localized migration notice\n"

    @Test
    fun applyManagedKeysWritesAllFlatKeys() {
        val json = JSONObject()
        val settings = EngineSettingsStore.RenPy(
            cheats = false,
            hwVideo = false,
            autosave = true,
            phoneSmallVariant = true,
            vsync = true,
            lessMemory = true,
            lessUpdates = true,
            dontUseGl2 = true,
            recompile = true,
        )

        RenPyRuntimeEnvironment.applyManagedKeys(json, settings)

        assertEquals(false, json.getBoolean("cheats"))
        assertEquals(false, json.getBoolean("renpy_hw_video"))
        assertTrue(json.getBoolean("renpy_autosave"))
        assertTrue(json.getBoolean("renpy_phonesmallvariant"))
        assertTrue(json.getBoolean("renpy_vsync"))
        assertTrue(json.getBoolean("renpy_less_memory"))
        assertTrue(json.getBoolean("renpy_less_updates"))
        assertTrue(json.getBoolean("renpy_dont_use_gl2"))
        assertTrue(json.getBoolean("renpy_recompile"))
    }

    @Test
    fun applyManagedKeysOverwritesConflictsAndPreservesUnknownKeys() {
        val json = JSONObject()
            .put("renpy_autosave", false)
            .put("customUnmanagedKey", "keep-me")

        RenPyRuntimeEnvironment.applyManagedKeys(
            json,
            EngineSettingsStore.RenPy(autosave = true),
        )

        assertTrue(json.getBoolean("renpy_autosave"))
        assertEquals("keep-me", json.getString("customUnmanagedKey"))
    }

    @Test
    fun syncConfigurationFileSkipsMissingOrInvalidFile() {
        val missing = java.io.File("/definitely/not/here/configuration.json")
        assertFalse(RenPyRuntimeEnvironment.syncConfigurationFile(missing, EngineSettingsStore.RenPy()))
    }

    @Test
    fun migrateGameSavesToRootSavesCopiesSavesAndBacksUpSource() {
        val root = java.nio.file.Files.createTempDirectory("renpy-save-migrate").toFile()
        try {
            val gameDir = java.io.File(root, "game").apply { mkdirs() }
            val gameSaves = java.io.File(gameDir, "saves").apply { mkdirs() }
            val rootSaves = java.io.File(root, "saves")
            val backupDir = java.io.File(gameDir, RenPyRuntimeEnvironment.MIGRATION_BACKUP_NAME)
            val earlyScript = java.io.File(gameDir, RenPyRuntimeEnvironment.EARLY_SAVE_DIR_FIX_SCRIPT_NAME)
            val script = java.io.File(gameDir, RenPyRuntimeEnvironment.SAVE_DIR_FIX_SCRIPT_NAME)

            val saveFile = java.io.File(gameSaves, "custom-slot.save").apply {
                writeText("desktop-save")
                setLastModified(2_000L)
            }
            val sourceMtime = saveFile.lastModified()
            val copied = RenPyRuntimeEnvironment.migrateGameSavesToRootSaves(root, migrationReadme)

            assertEquals(1, copied)
            assertEquals("desktop-save", java.io.File(rootSaves, "custom-slot.save").readText())
            assertEquals(sourceMtime, java.io.File(rootSaves, "custom-slot.save").lastModified())
            assertFalse(java.io.File(rootSaves, RenPyRuntimeEnvironment.MIGRATION_README_NAME).exists())
            assertTrue(backupDir.isDirectory)
            assertEquals("desktop-save", java.io.File(backupDir, "custom-slot.save").readText())
            assertTrue(gameSaves.isFile)
            assertEquals(0L, gameSaves.length())
            assertTrue(earlyScript.isFile)
            assertEquals(RenPyRuntimeEnvironment.SAVE_DIR_FIX_SCRIPT_CONTENT, earlyScript.readText())
            assertTrue(script.isFile)
            assertEquals(RenPyRuntimeEnvironment.SAVE_DIR_FIX_SCRIPT_CONTENT, script.readText())
            val readme = java.io.File(backupDir, RenPyRuntimeEnvironment.MIGRATION_README_NAME)
            assertTrue(readme.isFile)
            val readmeText = readme.readText()
            assertEquals(migrationReadme, readmeText)
            assertTrue(RenPyRuntimeEnvironment.SAVE_DIR_FIX_SCRIPT_CONTENT.startsWith("python early:"))
            assertTrue(RenPyRuntimeEnvironment.SAVE_DIR_FIX_SCRIPT_CONTENT.contains("config.savedir = _tyranor_savedir"))

            val stateFile = java.io.File(gameDir, RenPyRuntimeEnvironment.MIGRATION_STATE_FILE_NAME)
            assertTrue(stateFile.isFile)
            assertTrue(JSONObject(stateFile.readText()).getBoolean("migrated"))
            assertTrue(JSONObject(stateFile.readText()).getString("sourceManifest").isNotBlank())

            // 原目录已是占位文件时，重复运行不会从备份中复活已删除的活动存档。
            assertEquals(0, RenPyRuntimeEnvironment.migrateGameSavesToRootSaves(root, migrationReadme))
            assertTrue(java.io.File(rootSaves, "custom-slot.save").delete())
            assertEquals(0, RenPyRuntimeEnvironment.migrateGameSavesToRootSaves(root, migrationReadme))
            assertFalse(java.io.File(rootSaves, "custom-slot.save").exists())
            assertTrue(gameSaves.isFile)

            // 备份中的原始存档保留，即使活动存档之后被删除也不复活。
            assertEquals("desktop-save", java.io.File(backupDir, "custom-slot.save").readText())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun migrateGameSavesToRootSavesSkipsDirectoryWithoutSaveSlots() {
        val root = java.nio.file.Files.createTempDirectory("renpy-empty-save-migrate").toFile()
        try {
            val gameDir = java.io.File(root, "game").apply { mkdirs() }
            val gameSaves = java.io.File(gameDir, "saves").apply { mkdirs() }

            java.io.File(gameSaves, "persistent").writeText("preferences")

            assertEquals(0, RenPyRuntimeEnvironment.migrateGameSavesToRootSaves(root, migrationReadme))

            assertTrue(gameSaves.isDirectory)
            assertFalse(java.io.File(root, "saves").exists())
            assertFalse(java.io.File(gameDir, RenPyRuntimeEnvironment.MIGRATION_BACKUP_NAME).exists())
            assertFalse(java.io.File(gameDir, RenPyRuntimeEnvironment.EARLY_SAVE_DIR_FIX_SCRIPT_NAME).exists())
            assertFalse(java.io.File(gameDir, RenPyRuntimeEnvironment.SAVE_DIR_FIX_SCRIPT_NAME).exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun migrateGameSavesToRootSavesCopiesSubdirectoriesAndSkipsReadmeOnCopyFailure() {
        val root = java.nio.file.Files.createTempDirectory("renpy-save-migrate-sym").toFile()
        val outside = java.nio.file.Files.createTempDirectory("renpy-save-migrate-out").toFile()
        try {
            val gameDir = java.io.File(root, "game").apply { mkdirs() }
            val gameSaves = java.io.File(gameDir, "saves").apply { mkdirs() }
            val rootSaves = java.io.File(root, "saves").apply { mkdirs() }
            val script = java.io.File(gameDir, RenPyRuntimeEnvironment.SAVE_DIR_FIX_SCRIPT_NAME)

            val subDir = java.io.File(gameSaves, "slot1").apply { mkdirs() }
            java.io.File(subDir, "custom-slot.save").writeText("slot-info")

            val outsideFile = java.io.File(outside, "escape.save")
            java.nio.file.Files.createSymbolicLink(
                java.io.File(rootSaves, "dangling.save").toPath(),
                outsideFile.toPath(),
            )
            java.io.File(gameSaves, "dangling.save").writeText("should-not-escape")

            // 遇到冲突失败时回滚本轮已复制的文件，不写迁移标记或诱导删除的 README.txt。
            assertThrows(IOException::class.java) {
                RenPyRuntimeEnvironment.migrateGameSavesToRootSaves(root, migrationReadme)
            }
            assertFalse(java.io.File(rootSaves, "slot1/custom-slot.save").exists())
            assertFalse(outsideFile.exists())
            assertTrue(gameSaves.isDirectory)
            assertFalse(java.io.File(gameDir, RenPyRuntimeEnvironment.MIGRATION_BACKUP_NAME).exists())
            assertFalse(script.exists())
        } finally {
            root.deleteRecursively()
            outside.deleteRecursively()
        }
    }

    @Test
    fun migrateGameSavesToRootSavesRefreshesOldScriptAfterSourceDirectoryWasRemoved() {
        val root = java.nio.file.Files.createTempDirectory("renpy-save-script-refresh").toFile()
        try {
            val gameDir = java.io.File(root, "game").apply { mkdirs() }
            java.io.File(root, "saves").mkdirs()
            val script = java.io.File(gameDir, RenPyRuntimeEnvironment.SAVE_DIR_FIX_SCRIPT_NAME)
            script.writeText("init 999 python:\n    config.savedir = 'old'\n")

            assertEquals(0, RenPyRuntimeEnvironment.migrateGameSavesToRootSaves(root, migrationReadme))

            assertEquals(RenPyRuntimeEnvironment.SAVE_DIR_FIX_SCRIPT_CONTENT, script.readText())
            assertTrue(script.readText().startsWith("python early:"))
            assertEquals(
                RenPyRuntimeEnvironment.SAVE_DIR_FIX_SCRIPT_CONTENT,
                java.io.File(gameDir, RenPyRuntimeEnvironment.EARLY_SAVE_DIR_FIX_SCRIPT_NAME).readText(),
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun migrateGameSavesToRootSavesPreservesExistingBackupAndUsesNextName() {
        val root = java.nio.file.Files.createTempDirectory("renpy-save-backup-collision").toFile()
        try {
            val gameDir = java.io.File(root, "game").apply { mkdirs() }
            val gameSaves = java.io.File(gameDir, "saves").apply { mkdirs() }
            val rootSaves = java.io.File(root, "saves").apply { mkdirs() }
            val existingBackup = java.io.File(gameDir, RenPyRuntimeEnvironment.MIGRATION_BACKUP_NAME)
                .apply { mkdirs() }
            java.io.File(existingBackup, "keep.txt").writeText("preserve")
            java.io.File(gameSaves, "1.save").writeText("new backup")

            assertEquals(1, RenPyRuntimeEnvironment.migrateGameSavesToRootSaves(root, migrationReadme))

            assertEquals("preserve", java.io.File(existingBackup, "keep.txt").readText())
            assertEquals(
                "new backup",
                java.io.File(gameDir, "${RenPyRuntimeEnvironment.MIGRATION_BACKUP_NAME}.1/1.save").readText(),
            )
            assertTrue(gameSaves.isFile)
            assertEquals("new backup", java.io.File(rootSaves, "1.save").readText())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun migrateGameSavesToRootSavesDoesNotCreateScriptWhenEveryCopyFails() {
        val root = java.nio.file.Files.createTempDirectory("renpy-save-copy-failure").toFile()
        try {
            val gameDir = java.io.File(root, "game").apply { mkdirs() }
            val gameSaves = java.io.File(gameDir, "saves").apply { mkdirs() }
            val rootSaves = java.io.File(root, "saves").apply { mkdirs() }
            java.io.File(gameSaves, "blocked.save").writeText("source")
            java.io.File(rootSaves, "blocked.save").mkdirs()
            val script = java.io.File(gameDir, RenPyRuntimeEnvironment.SAVE_DIR_FIX_SCRIPT_NAME)

            assertThrows(IOException::class.java) {
                RenPyRuntimeEnvironment.migrateGameSavesToRootSaves(root, migrationReadme)
            }

            assertFalse(script.exists())
            assertFalse(java.io.File(gameDir, RenPyRuntimeEnvironment.MIGRATION_STATE_FILE_NAME).exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun migrationRollsBackScriptsAndRootSavesWhenStateWriteFails() {
        val root = kotlin.io.path.createTempDirectory("renpy-save-state-failure").toFile()
        try {
            val game = File(root, "game").apply { mkdir() }
            val source = File(game, "saves").apply { mkdir() }
            File(source, "slot.save").writeText("source slot")
            // 状态文件路径被目录占用，写完脚本后状态写入必定失败。
            File(game, RenPyRuntimeEnvironment.MIGRATION_STATE_FILE_NAME).mkdir()

            repeat(2) {
                assertThrows(IOException::class.java) {
                    RenPyRuntimeEnvironment.migrateGameSavesToRootSaves(root, migrationReadme)
                }
                assertFalse(File(game, RenPyRuntimeEnvironment.EARLY_SAVE_DIR_FIX_SCRIPT_NAME).exists())
                assertFalse(File(game, RenPyRuntimeEnvironment.SAVE_DIR_FIX_SCRIPT_NAME).exists())
                assertFalse(File(root, "saves").exists())
                assertTrue(File(source, "slot.save").isFile)
                assertFalse(File(game, RenPyRuntimeEnvironment.MIGRATION_BACKUP_NAME).exists())
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun migrationDoesNotCommitMarkerOrKeepNewCopiesWhenScriptWriteFails() {
        val root = kotlin.io.path.createTempDirectory("renpy-save-script-failure").toFile()
        try {
            val game = File(root, "game").apply { mkdir() }
            val source = File(game, "saves").apply { mkdir() }
            val target = File(root, "saves").apply { mkdir() }
            File(source, "slot.save").writeText("source slot")
            File(game, RenPyRuntimeEnvironment.EARLY_SAVE_DIR_FIX_SCRIPT_NAME).mkdir()

            assertThrows(IOException::class.java) {
                RenPyRuntimeEnvironment.migrateGameSavesToRootSaves(root, migrationReadme)
            }

            assertFalse(File(target, "slot.save").exists())
            assertFalse(File(game, RenPyRuntimeEnvironment.MIGRATION_STATE_FILE_NAME).exists())
            assertTrue(File(source, "slot.save").isFile)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun migrationKeepsBothConflictingVersionsAndUnrelatedTemporaryFiles() {
        val root = kotlin.io.path.createTempDirectory("renpy-save-conflicts").toFile()
        try {
            val game = File(root, "game").apply { mkdir() }
            val source = File(game, "saves").apply { mkdir() }
            val target = File(root, "saves").apply { mkdir() }
            File(source, "slot.save").apply {
                writeText("source")
                setLastModified(10_000L)
            }
            val active = File(target, "slot.save").apply {
                writeText("active")
                setLastModified(2_000L)
            }
            File(source, "extra.save").writeText("extra")
            val copyTemp = File(target, ".extra.save.tmp").apply { writeText("keep copy temp") }
            val scriptTemp = File(game, ".${RenPyRuntimeEnvironment.SAVE_DIR_FIX_SCRIPT_NAME}.tmp")
                .apply { writeText("keep script temp") }

            assertEquals(1, RenPyRuntimeEnvironment.migrateGameSavesToRootSaves(root, migrationReadme))

            assertEquals("active", active.readText())
            assertEquals("source", File(game, "saves.bak/slot.save").readText())
            assertEquals("extra", File(target, "extra.save").readText())
            assertEquals("keep copy temp", copyTemp.readText())
            assertEquals("keep script temp", scriptTemp.readText())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun migrationResumesBackupWithoutRestoringDeletedSlots() {
        val root = kotlin.io.path.createTempDirectory("renpy-save-resume").toFile()
        try {
            val game = File(root, "game").apply { mkdir() }
            val source = File(game, "saves").apply { mkdir() }
            val target = File(root, "saves").apply { mkdir() }
            File(source, "deleted.save").writeText("old slot")

            RenPyRuntimeEnvironment.migrateGameSavesToRootSaves(root, migrationReadme)
            assertTrue(File(target, "deleted.save").delete())
            assertTrue(source.delete())
            assertTrue(File(game, "saves.bak").renameTo(source))

            assertEquals(0, RenPyRuntimeEnvironment.migrateGameSavesToRootSaves(root, migrationReadme))

            assertFalse(File(target, "deleted.save").exists())
            assertEquals("old slot", File(game, "saves.bak/deleted.save").readText())
            assertTrue(source.isFile)
            assertEquals(0L, source.length())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun staleMigrationMarkerDoesNotArchiveUnmergedSaves() {
        val root = kotlin.io.path.createTempDirectory("renpy-save-stale-marker").toFile()
        try {
            val game = File(root, "game").apply { mkdir() }
            val source = File(game, "saves").apply { mkdir() }
            val target = File(root, "saves").apply { mkdir() }
            File(source, "new-slot.save").writeText("new slot")
            File(game, RenPyRuntimeEnvironment.MIGRATION_STATE_FILE_NAME)
                .writeText("""{"version":1,"migrated":true,"sourceManifest":"old-source"}""")

            assertEquals(1, RenPyRuntimeEnvironment.migrateGameSavesToRootSaves(root, migrationReadme))

            assertEquals("new slot", File(target, "new-slot.save").readText())
            assertEquals("new slot", File(game, "saves.bak/new-slot.save").readText())
            val updatedManifest = JSONObject(File(game, RenPyRuntimeEnvironment.MIGRATION_STATE_FILE_NAME).readText())
                .getString("sourceManifest")
            assertTrue(updatedManifest.isNotBlank())
            assertFalse(updatedManifest == "old-source")
        } finally {
            root.deleteRecursively()
        }
    }
}
