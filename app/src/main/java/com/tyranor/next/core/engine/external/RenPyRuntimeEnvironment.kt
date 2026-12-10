package com.tyranor.next.core.engine.external

import android.os.Environment
import com.tyranor.next.core.settings.EngineSettingsStore
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * Ren'Py 外置模块的运行时环境管理：
 * 1. `configuration.json` 管理（策略 A）；
 * 2. 迁移 Ren'Py 存档、注入存档路径脚本并保留原目录备份。
 *
 * 插件读取路径（`PythonSDLActivity.loadConfig`）：
 * - 游戏目录在外部存储根下 → `<gameFolder>/configuration.json`
 * - 否则 → `/sdcard/JoiPlay/games/<gameId>/configuration.json`
 *
 * 插件加载顺序为 intent `settings` 之后且同键优先，因此文件存在时必须以 App 生效值同步，
 * 否则旧值会静默覆盖用户在设置页的选择。策略 A 不创建新文件，保持与 JoiPlay 行为一致。
 */
object RenPyRuntimeEnvironment {

    /** 受管键：与插件 `RenPyConfigurationParser.loadFromFile` 的扁平格式一致。 */
    fun applyManagedKeys(json: JSONObject, settings: EngineSettingsStore.RenPy) {
        json.put("cheats", settings.cheats)
        json.put("renpy_hw_video", settings.hwVideo)
        json.put("renpy_autosave", settings.autosave)
        json.put("renpy_phonesmallvariant", settings.phoneSmallVariant)
        json.put("renpy_vsync", settings.vsync)
        json.put("renpy_less_memory", settings.lessMemory)
        json.put("renpy_less_updates", settings.lessUpdates)
        json.put("renpy_dont_use_gl2", settings.dontUseGl2)
        json.put("renpy_recompile", settings.recompile)
    }

    /** 插件实际会读取的配置文件路径（与插件二选一逻辑一致）。 */
    fun configFileFor(gameFolder: String, gameId: String): File {
        val externalRoot = Environment.getExternalStorageDirectory()
        val folder = gameFolder.trimEnd('/')
        return if (folder.startsWith(externalRoot.absolutePath)) {
            File(folder, "configuration.json")
        } else {
            File(externalRoot, "JoiPlay/games/$gameId/configuration.json")
        }
    }

    /**
     * 文件存在且为 JSON 对象时同步受管键并写回，返回是否发生写入；
     * 文件不存在或非 JSON 时不动（非致命，交由插件按默认值处理）。
     */
    fun syncConfigurationFile(file: File, settings: EngineSettingsStore.RenPy): Boolean {
        if (!file.isFile) return false
        val json = runCatching { JSONObject(file.readText()) }.getOrNull() ?: return false
        applyManagedKeys(json, settings)
        return runCatching { file.writeText(json.toString()) }.isSuccess
    }

    const val SAVE_DIR_FIX_SCRIPT_NAME = "99-tyranor-next-renpy-saves-fix.rpy"
    internal const val EARLY_SAVE_DIR_FIX_SCRIPT_NAME = "00-tyranor-next-renpy-saves-fix.rpy"
    internal const val MIGRATION_BACKUP_NAME = "saves.bak"
    const val MIGRATION_README_NAME = "README.txt"
    const val MIGRATION_STATE_FILE_NAME = ".tyranor-renpy-saves.json"

    internal val SAVE_DIR_FIX_SCRIPT_CONTENT =
        """
        python early:
            import os
            _tyranor_basedir = getattr(config, "basedir", None)
            if _tyranor_basedir:
                _tyranor_savedir = os.path.join(_tyranor_basedir, "saves")
                if os.path.isdir(_tyranor_savedir):
                    config.savedir = _tyranor_savedir
        """.trimIndent() + "\n"

    /**
     * 兼容将存档写入 `<游戏目录>/game/saves` 的 Ren'Py 游戏：
     * 1. 若 `game/saves` 下至少有一个普通的 `.save` 文件，则准备根目录的 `saves` 并复制已有存档；
     * 2. 写入 00 和 99 两份 `python early` 脚本，将 `config.savedir` 指向根目录的 `saves`；
     * 3. 将原目录移动到 `game/saves.bak`，写入迁移说明，并在原路径创建空文件。
     */
    @Synchronized
    fun migrateGameSavesToRootSaves(gameRoot: File, readmeContent: String): Int {
        if (!gameRoot.isDirectory) return 0
        val rootCanonical = runCatching { gameRoot.canonicalFile.toPath() }.getOrNull() ?: return 0
        val gameDir = File(gameRoot, "game")
        if (!gameDir.isDirectory || isSymbolicLinkSafely(gameDir)) return 0
        val gameCanonical = runCatching { gameDir.canonicalFile.toPath() }.getOrNull() ?: return 0
        if (!gameCanonical.startsWith(rootCanonical)) return 0

        val rootSavesDir = File(gameRoot, "saves")
        if (isSymbolicLinkSafely(rootSavesDir)) return 0
        if (rootSavesDir.exists() && !rootSavesDir.isDirectory) return 0
        val targetPath = runCatching { rootSavesDir.canonicalFile.toPath() }.getOrNull() ?: return 0
        if (!targetPath.startsWith(rootCanonical)) return 0

        val gameSavesDir = File(gameDir, "saves")
        if (isSymbolicLinkSafely(gameSavesDir)) return 0
        val stateFile = File(gameDir, MIGRATION_STATE_FILE_NAME)
        val migrated = isMigrationCompleted(stateFile)
        val scriptFile = File(gameDir, SAVE_DIR_FIX_SCRIPT_NAME)
        if (!gameSavesDir.isDirectory) {
            if (rootSavesDir.isDirectory &&
                (migrated ||
                    File(gameDir, EARLY_SAVE_DIR_FIX_SCRIPT_NAME).isFile ||
                    (scriptFile.isFile && !isSymbolicLinkSafely(scriptFile))) &&
                writeSaveDirFixScripts(gameDir, gameCanonical)
            ) {
                if (!gameSavesDir.exists()) {
                    runCatching { gameSavesDir.createNewFile() }
                }
            }
            return 0
        }

        val sourcePath = runCatching { gameSavesDir.canonicalFile.toPath() }.getOrNull() ?: return 0
        if (!sourcePath.startsWith(gameCanonical)) return 0

        if (sourcePath == targetPath) return 0

        val hasSaveSlot = gameSavesDir.walkTopDown()
            .onEnter { !isSymbolicLinkSafely(it) }
            .any { it.name.endsWith(".save") && !isSymbolicLinkSafely(it) && it.isFile }
        if (!hasSaveSlot) return 0

        if (!rootSavesDir.isDirectory && !rootSavesDir.mkdir()) return 0

        var copied = 0
        var anyCopyFailed = false
        gameSavesDir.walkTopDown()
            .onEnter { dir ->
                val safe = !isSymbolicLinkSafely(dir)
                if (!safe) anyCopyFailed = true
                safe
            }
            .onFail { _, _ -> anyCopyFailed = true }
            .forEach { file ->
                if (isSymbolicLinkSafely(file)) {
                    if (file != gameSavesDir) anyCopyFailed = true
                    return@forEach
                }
                if (!file.isFile) return@forEach
                val fileCanonical = runCatching { file.canonicalFile.toPath() }.getOrNull() ?: run {
                    anyCopyFailed = true
                    return@forEach
                }
                if (!fileCanonical.startsWith(sourcePath)) {
                    anyCopyFailed = true
                    return@forEach
                }
                val relative = sourcePath.relativize(fileCanonical)
                if (relative.nameCount == 1 && relative.toString() == MIGRATION_README_NAME) return@forEach
                val destPath = targetPath.resolve(relative).normalize()
                if (!destPath.startsWith(targetPath) || !hasNoSymlinkSegments(targetPath, relative)) {
                    anyCopyFailed = true
                    return@forEach
                }
                val destFile = destPath.toFile()
                if (isSymbolicLinkSafely(destFile) || destFile.isDirectory) {
                    anyCopyFailed = true
                    return@forEach
                }
                val shouldCopy = !destFile.exists() || file.lastModified() > destFile.lastModified()
                if (shouldCopy) {
                    if (copyAtomically(file, destFile, targetPath)) {
                        copied++
                    } else {
                        anyCopyFailed = true
                    }
                }
            }

        if (!anyCopyFailed && rootSavesDir.isDirectory) {
            completeMigration(
                gameDir,
                gameCanonical,
                stateFile,
                gameSavesDir,
                readmeContent,
                copied,
            )
        }
        return copied
    }

    private fun writeSaveDirFixScripts(gameDir: File, gameCanonical: Path): Boolean =
        writeTextIdempotently(File(gameDir, EARLY_SAVE_DIR_FIX_SCRIPT_NAME), SAVE_DIR_FIX_SCRIPT_CONTENT, gameCanonical) &&
            writeTextIdempotently(File(gameDir, SAVE_DIR_FIX_SCRIPT_NAME), SAVE_DIR_FIX_SCRIPT_CONTENT, gameCanonical)

    private fun completeMigration(
        gameDir: File,
        gameCanonical: Path,
        stateFile: File,
        gameSavesDir: File,
        readmeContent: String,
        copied: Int,
    ) {
        if (!writeSaveDirFixScripts(gameDir, gameCanonical)) return
        val stateJson = JSONObject()
            .put("version", 1)
            .put("migrated", true)
            .put("copied", copied)
            .put("migratedAt", System.currentTimeMillis())
            .toString()
        if (!writeTextIdempotently(stateFile, stateJson, gameCanonical)) return
        backupGameSaves(gameSavesDir, gameDir, readmeContent, gameCanonical)
    }

    private fun backupGameSaves(
        source: File,
        gameDir: File,
        readmeContent: String,
        gameCanonical: Path,
    ) {
        val backup = nextBackupDirectory(gameDir) ?: return
        if (runCatching { Files.move(source.toPath(), backup.toPath()) }.isFailure) return
        runCatching { source.createNewFile() }
        writeTextIdempotently(File(backup, MIGRATION_README_NAME), readmeContent, gameCanonical)
    }

    private fun nextBackupDirectory(gameDir: File): File? {
        val primary = File(gameDir, MIGRATION_BACKUP_NAME)
        if (!primary.exists() && !isSymbolicLinkSafely(primary)) return primary

        var index = 1
        while (index < Int.MAX_VALUE) {
            val candidate = File(gameDir, "$MIGRATION_BACKUP_NAME.$index")
            if (!candidate.exists() && !isSymbolicLinkSafely(candidate)) return candidate
            index++
        }
        return null
    }

    private fun isMigrationCompleted(stateFile: File): Boolean {
        if (!stateFile.isFile || isSymbolicLinkSafely(stateFile)) return false
        if (stateFile.length() > 8192L) return false
        return runCatching { JSONObject(stateFile.readText()).optBoolean("migrated", false) }
            .getOrDefault(false)
    }

    private fun writeTextIdempotently(targetFile: File, content: String, allowedRoot: Path): Boolean {
        if (isSymbolicLinkSafely(targetFile) || targetFile.isDirectory) return false
        val parent = targetFile.parentFile ?: return false
        val parentCanonical = runCatching { parent.canonicalFile.toPath() }.getOrNull() ?: return false
        if (!parentCanonical.startsWith(allowedRoot)) return false
        val expectedBytes = content.toByteArray(Charsets.UTF_8).size.toLong()
        if (targetFile.isFile &&
            targetFile.length() == expectedBytes &&
            runCatching { targetFile.readText() == content }.getOrDefault(false)
        ) {
            return true
        }
        val tempFile = File(parent, ".${targetFile.name}.tmp")
        if (isSymbolicLinkSafely(tempFile)) return false
        return runCatching {
            tempFile.writeText(content)
            if (tempFile.renameTo(targetFile)) return@runCatching true
            if (targetFile.exists() && !isSymbolicLinkSafely(targetFile) && !targetFile.isDirectory) {
                targetFile.delete()
                if (tempFile.renameTo(targetFile)) return@runCatching true
            }
            false
        }.getOrDefault(false).also {
            if (tempFile.exists()) runCatching { tempFile.delete() }
        }
    }

    private fun hasNoSymlinkSegments(base: Path, relative: Path): Boolean {
        var current = base
        for (segment in relative) {
            current = current.resolve(segment)
            if (runCatching { Files.isSymbolicLink(current) }.getOrDefault(true)) {
                return false
            }
        }
        return true
    }

    private fun copyAtomically(source: File, destFile: File, targetRoot: Path): Boolean = runCatching {
        val parent = destFile.parentFile ?: return@runCatching false
        if (!parent.exists() && !parent.mkdirs()) return@runCatching false
        val parentCanonical = parent.canonicalFile.toPath()
        if (!parentCanonical.startsWith(targetRoot)) return@runCatching false
        val tempFile = File(parent, ".${destFile.name}.tmp")
        if (isSymbolicLinkSafely(tempFile)) return@runCatching false
        try {
            source.copyTo(tempFile, overwrite = true)
            tempFile.setLastModified(source.lastModified())
            if (tempFile.renameTo(destFile)) return@runCatching true
            if (destFile.exists() && !isSymbolicLinkSafely(destFile) && !destFile.isDirectory) {
                destFile.delete()
                if (tempFile.renameTo(destFile)) return@runCatching true
            }
            false
        } finally {
            if (tempFile.exists()) runCatching { tempFile.delete() }
        }
    }.getOrDefault(false)

    private fun isSymbolicLinkSafely(file: File): Boolean =
        runCatching { Files.isSymbolicLink(file.toPath()) }.getOrDefault(true)
}
