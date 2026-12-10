package com.tyranor.next.core.engine.external

import com.tyranor.next.core.settings.EngineSettingsStore
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RenPyRuntimeEnvironmentTest {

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
    fun migrateGameSavesToRootSavesCopiesSavesWritesFixScriptAndMultilingualReadme() {
        val root = java.nio.file.Files.createTempDirectory("renpy-save-migrate").toFile()
        try {
            val gameDir = java.io.File(root, "game").apply { mkdirs() }
            val gameSaves = java.io.File(gameDir, "saves").apply { mkdirs() }
            val rootSaves = java.io.File(root, "saves")
            val script = java.io.File(gameDir, RenPyRuntimeEnvironment.SAVE_DIR_FIX_SCRIPT_NAME)
            val readme = java.io.File(gameSaves, RenPyRuntimeEnvironment.MIGRATION_README_NAME)

            // 空 game/saves 不迁移也不生成脚本/README
            assertEquals(0, RenPyRuntimeEnvironment.migrateGameSavesToRootSaves(root))
            assertFalse(script.exists())
            assertFalse(readme.exists())

            val saveFile = java.io.File(gameSaves, "1-1-LT1.save").apply {
                writeText("desktop-save")
                setLastModified(2_000L)
            }
            val copied = RenPyRuntimeEnvironment.migrateGameSavesToRootSaves(root)

            assertEquals(1, copied)
            assertEquals("desktop-save", java.io.File(rootSaves, "1-1-LT1.save").readText())
            assertEquals(saveFile.lastModified(), java.io.File(rootSaves, "1-1-LT1.save").lastModified())
            assertFalse(java.io.File(rootSaves, RenPyRuntimeEnvironment.MIGRATION_README_NAME).exists())
            assertTrue(script.isFile)
            assertEquals(RenPyRuntimeEnvironment.SAVE_DIR_FIX_SCRIPT_CONTENT, script.readText())
            assertTrue(readme.isFile)
            val readmeText = readme.readText()
            assertTrue(readmeText.contains("[中文]"))
            assertTrue(readmeText.contains("[English]"))
            assertTrue(readmeText.contains("[日本語]"))

            val stateFile = java.io.File(gameDir, RenPyRuntimeEnvironment.MIGRATION_STATE_FILE_NAME)
            assertTrue(stateFile.isFile)
            assertTrue(JSONObject(stateFile.readText()).getBoolean("migrated"))

            // 再次运行不重复拷贝；即使删除 saves/ 中的存档或新增更新的源文件，持久化配置已标记迁移完成则不会复活
            assertEquals(0, RenPyRuntimeEnvironment.migrateGameSavesToRootSaves(root))
            assertTrue(java.io.File(rootSaves, "1-1-LT1.save").delete())
            assertEquals(0, RenPyRuntimeEnvironment.migrateGameSavesToRootSaves(root))
            assertFalse(java.io.File(rootSaves, "1-1-LT1.save").exists())

            // 若仅剩 README.txt 也跳过迁移
            saveFile.delete()
            assertEquals(0, RenPyRuntimeEnvironment.migrateGameSavesToRootSaves(root))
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

            val subDir = java.io.File(gameSaves, "slot1").apply { mkdirs() }
            java.io.File(subDir, "info.txt").writeText("slot-info")

            val outsideFile = java.io.File(outside, "escape.save")
            java.nio.file.Files.createSymbolicLink(
                java.io.File(rootSaves, "dangling.save").toPath(),
                outsideFile.toPath(),
            )
            java.io.File(gameSaves, "dangling.save").writeText("should-not-escape")

            // 合法子目录文件正常拷贝，但因存在冲突失败的文件，不写诱导删除的 README.txt
            assertEquals(1, RenPyRuntimeEnvironment.migrateGameSavesToRootSaves(root))
            assertEquals("slot-info", java.io.File(rootSaves, "slot1/info.txt").readText())
            assertFalse(outsideFile.exists())
            assertFalse(java.io.File(gameSaves, RenPyRuntimeEnvironment.MIGRATION_README_NAME).exists())
        } finally {
            root.deleteRecursively()
            outside.deleteRecursively()
        }
    }
}
