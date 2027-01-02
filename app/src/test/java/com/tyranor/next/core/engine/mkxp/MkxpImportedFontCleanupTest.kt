package com.tyranor.next.core.engine.mkxp

import com.core.engine.EnginePrefs
import com.tyranor.next.core.settings.EngineSettingsStore
import com.tyranor.next.core.settings.PerGameSettingsStore
import com.tyranor.next.testing.InMemoryPreferencesContext
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 私有导入字体（`files/mkxp_fonts/imported`）孤儿清理回归：
 * - 未被引用的文件被删除；全局/单游戏/旧 rpg 覆盖仍引用的文件保留；
 * - 目录不存在或为空不报错；子目录与导入目录外的路径不被触碰；
 * - 引用读取失败（镜像 JSON 损坏）时保守跳过，绝不误删。
 */
class MkxpImportedFontCleanupTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private fun newContext(): Pair<InMemoryPreferencesContext, File> {
        val filesDir = temporaryFolder.newFolder("files")
        val ctx = InMemoryPreferencesContext(filesDirProvider = { filesDir })
        return ctx to filesDir
    }

    private fun importedFont(filesDir: File, name: String, ageMs: Long = 0L): File {
        val dir = MkxpRuntimeEnvironment.importedFontDirAt(filesDir).apply { mkdirs() }
        return File(dir, name).apply {
            writeBytes(byteArrayOf(0, 1, 0, 0))
            if (ageMs > 0L) setLastModified(System.currentTimeMillis() - ageMs)
        }
    }

    @Test
    fun pruneImportedFontsDeletesUnreferencedAndKeepsReferenced() {
        val dir = temporaryFolder.newFolder("imported")
        val kept = File(dir, "font-keep.ttf").apply { writeBytes(byteArrayOf(1)) }
        val orphan = File(dir, "font-orphan.ttf").apply { writeBytes(byteArrayOf(2)) }
        val nested = File(dir, "nested").apply { mkdirs() }
        File(nested, "inner.ttf").writeBytes(byteArrayOf(3))

        val deleted = MkxpRuntimeEnvironment.pruneImportedFonts(dir, listOf(kept.absolutePath))

        assertEquals(1, deleted)
        assertTrue("referenced font must be kept", kept.isFile)
        assertFalse("unreferenced font must be removed", orphan.exists())
        assertTrue("subdirectories must not be touched", nested.isDirectory)
        assertTrue(File(nested, "inner.ttf").isFile)
    }

    @Test
    fun pruneImportedFontsMissingOrEmptyDirectoryDoesNotThrow() {
        val missing = File(temporaryFolder.root, "does-not-exist")
        assertEquals(0, MkxpRuntimeEnvironment.pruneImportedFonts(missing, emptyList()))

        val empty = temporaryFolder.newFolder("empty-imported")
        assertEquals(0, MkxpRuntimeEnvironment.pruneImportedFonts(empty, listOf("/any/path.ttf")))
    }

    @Test
    fun pruneImportedFontsRespectsStaleThreshold() {
        val dir = temporaryFolder.newFolder("imported-stale")
        val stale = File(dir, "font-stale.ttf").apply {
            writeBytes(byteArrayOf(1))
            setLastModified(System.currentTimeMillis() - 2L * 60L * 60L * 1000L)
        }
        val fresh = File(dir, "font-fresh.ttf").apply { writeBytes(byteArrayOf(2)) }
        val now = System.currentTimeMillis()

        val deleted = MkxpRuntimeEnvironment.pruneImportedFonts(
            dir,
            keepPaths = emptyList(),
            staleBefore = now - 60L * 60L * 1000L,
        )

        assertEquals(1, deleted)
        assertFalse(stale.exists())
        assertTrue("fresh unreferenced files stay within the grace window", fresh.isFile)
    }

    @Test
    fun deleteUnreferencedImportedFontOnlyTouchesImportedDirectory() {
        val filesDir = temporaryFolder.newFolder("files-delete")
        val dir = MkxpRuntimeEnvironment.importedFontDirAt(filesDir).apply { mkdirs() }
        val inside = File(dir, "font-inside.ttf").apply { writeBytes(byteArrayOf(1)) }
        val referenced = File(dir, "font-ref.ttf").apply { writeBytes(byteArrayOf(2)) }
        val outside = File(filesDir, "outside.ttf").apply { writeBytes(byteArrayOf(3)) }

        assertTrue(MkxpRuntimeEnvironment.deleteUnreferencedImportedFont(dir, inside.absolutePath, emptySet()))
        assertFalse(inside.exists())
        assertFalse(
            MkxpRuntimeEnvironment.deleteUnreferencedImportedFont(
                dir, referenced.absolutePath, setOf(referenced.absolutePath),
            ),
        )
        assertTrue(referenced.isFile)
        assertFalse(
            "paths outside the imported directory must never be deleted",
            MkxpRuntimeEnvironment.deleteUnreferencedImportedFont(dir, outside.absolutePath, emptySet()),
        )
        assertTrue(outside.isFile)
    }

    @Test
    fun referencedImportedFontPathsCollectsGlobalLegacyAndPerGameOverrides() {
        val (ctx, filesDir) = newContext()
        val global = importedFont(filesDir, "font-global.ttf")
        val perGameMkxp = importedFont(filesDir, "font-game-mkxp.ttf")
        val perGameLegacy = importedFont(filesDir, "font-game-rpg.ttf")

        ctx.getSharedPreferences(EnginePrefs.APP_PREFS, 0).edit()
            .putString(EngineSettingsStore.KEY_MKXP_CUSTOM_FONT, global.absolutePath)
            .apply()
        ctx.getSharedPreferences(EnginePrefs.GAME_OVERRIDES_PREFS, 0).edit()
            .putString(
                "content://game/1",
                JSONObject()
                    .put(PerGameSettingsStore.F_MKXP_CUSTOM_FONT, perGameMkxp.absolutePath)
                    .toString(),
            )
            .putString(
                "content://game/2",
                JSONObject()
                    .put(PerGameSettingsStore.F_RPG_CUSTOM_FONT, perGameLegacy.absolutePath)
                    .toString(),
            )
            .apply()

        val references = MkxpRuntimeEnvironment.referencedImportedFontPaths(ctx)

        assertNotNull(references)
        assertTrue(global.canonicalPath in references!!)
        assertTrue(perGameMkxp.canonicalPath in references)
        assertTrue(perGameLegacy.canonicalPath in references)
    }

    @Test
    fun referencedImportedFontPathsFallsBackToLegacyGlobalKeyOnlyWhenNewKeyAbsent() {
        val (ctx, filesDir) = newContext()
        val legacy = importedFont(filesDir, "font-legacy-global.ttf")
        ctx.getSharedPreferences(EnginePrefs.APP_PREFS, 0).edit()
            .putString(EngineSettingsStore.KEY_RPG_CUSTOM_FONT, legacy.absolutePath)
            .apply()

        val fallback = MkxpRuntimeEnvironment.referencedImportedFontPaths(ctx)
        assertNotNull(fallback)
        assertTrue(legacy.canonicalPath in fallback!!)

        // Once the new key exists (even as empty default font), the legacy key is ignored.
        ctx.getSharedPreferences(EnginePrefs.APP_PREFS, 0).edit()
            .putString(EngineSettingsStore.KEY_MKXP_CUSTOM_FONT, "")
            .apply()
        val authoritative = MkxpRuntimeEnvironment.referencedImportedFontPaths(ctx)
        assertNotNull(authoritative)
        assertFalse(legacy.canonicalPath in authoritative!!)
    }

    @Test
    fun corruptOverrideMirrorSkipsCleanupInsteadOfDeletingFonts() {
        val (ctx, filesDir) = newContext()
        val orphan = importedFont(filesDir, "font-orphan.ttf", ageMs = 48L * 60L * 60L * 1000L)
        ctx.getSharedPreferences(EnginePrefs.GAME_OVERRIDES_PREFS, 0).edit()
            .putString("content://broken", "{not-json")
            .apply()

        assertNull(MkxpRuntimeEnvironment.referencedImportedFontPaths(ctx))
        assertEquals(0, MkxpRuntimeEnvironment.cleanupImportedFonts(ctx))
        assertTrue("unreadable references must never trigger deletion", orphan.isFile)
    }

    @Test
    fun cleanupImportedFontsDeletesUnreferencedCandidatesAndStaleOrphans() {
        val (ctx, filesDir) = newContext()
        val global = importedFont(filesDir, "font-global.ttf")
        val perGame = importedFont(filesDir, "font-game.ttf")
        val abandoned = importedFont(filesDir, "font-abandoned.ttf")
        val staleOrphan = importedFont(filesDir, "font-stale.ttf", ageMs = 48L * 60L * 60L * 1000L)
        val freshOrphan = importedFont(filesDir, "font-fresh.ttf")

        ctx.getSharedPreferences(EnginePrefs.APP_PREFS, 0).edit()
            .putString(EngineSettingsStore.KEY_MKXP_CUSTOM_FONT, global.absolutePath)
            .apply()
        ctx.getSharedPreferences(EnginePrefs.GAME_OVERRIDES_PREFS, 0).edit()
            .putString(
                "content://game/1",
                JSONObject().put(PerGameSettingsStore.F_MKXP_CUSTOM_FONT, perGame.absolutePath).toString(),
            )
            .apply()

        val deleted = MkxpRuntimeEnvironment.cleanupImportedFonts(
            context = ctx,
            candidatePaths = listOf(
                abandoned.absolutePath,
                global.absolutePath,
                perGame.absolutePath,
                "content://not-a-file",
            ),
        )

        assertEquals(2, deleted)
        assertFalse("abandoned candidate must be deleted", abandoned.exists())
        assertFalse("stale orphan must be deleted", staleOrphan.exists())
        assertTrue("global font must be kept", global.isFile)
        assertTrue("per-game override font must be kept", perGame.isFile)
        assertTrue("fresh orphan stays within the grace window", freshOrphan.isFile)
    }
}
