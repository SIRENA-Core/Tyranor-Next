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
 * 2. `<游戏目录>/game/saves` 存档迁移至 `<游戏目录>/saves`、注入 `99-tyranor-next-renpy-saves-fix.rpy` 与 `README.txt` 提示。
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
    const val MIGRATION_README_NAME = "README.txt"
    const val MIGRATION_STATE_FILE_NAME = ".tyranor-renpy-saves.json"

    internal val SAVE_DIR_FIX_SCRIPT_CONTENT =
        """
        init 999 python:
            import os
            _tyranor_basedir = getattr(config, "basedir", None)
            if _tyranor_basedir:
                _tyranor_savedir = os.path.join(_tyranor_basedir, "saves")
                if os.path.isdir(_tyranor_savedir):
                    config.savedir = _tyranor_savedir
        """.trimIndent() + "\n"

    internal val MIGRATION_README_CONTENT =
        """
        [中文]
        存档位置已经从当前目录（game/saves/）移动到游戏根目录下的 saves/ 文件夹。
        Tyranor-Next 已自动将此处的存档复制到 ../saves/，并在 game/ 下生成了 99-tyranor-next-renpy-saves-fix.rpy，使移动端与桌面端统一读取 saves/。
        请在进入游戏并确认存档加载成功后，安全删除本文件夹（game/saves/）。

        [English]
        Your save location has been moved from this folder (game/saves/) to the saves/ folder in the game root directory.
        Tyranor-Next has automatically copied your saves to ../saves/ and created game/99-tyranor-next-renpy-saves-fix.rpy so both mobile and desktop versions read from saves/.
        Once you launch the game and confirm your saves load properly, you may safely delete this folder (game/saves/).

        [日本語]
        セーブデータの保存先は現在のフォルダ（game/saves/）からゲームルート直下の saves/ フォルダへ移動しました。
        Tyranor-Next はこのフォルダ内のセーブデータを ../saves/ に自動コピーし、モバイル版とPC版が共通して saves/ を参照するよう game/99-tyranor-next-renpy-saves-fix.rpy を作成しました。
        ゲームを起動してセーブデータが正常に読み込めることを確認した後、このフォルダ（game/saves/）を削除して構いません。
        """.trimIndent() + "\n"

    /**
     * 兼容将存档写入 `<游戏目录>/game/saves` 的 Ren'Py 游戏：
     * 1. 若 `<游戏目录>/game/saves` 存在实际存档文件（排除仅 README.txt），则非破坏性复制到 `<游戏目录>/saves`；
     * 2. 在 `<游戏目录>/game/` 下写入 `99-tyranor-next-renpy-saves-fix.rpy`，将游戏 `config.savedir` 覆写为 `<游戏目录>/saves`；
     * 3. 在 `<游戏目录>/game/saves/README.txt` 写入多语言提示，告知用户确认加载成功后可删除该文件夹。
     */
    fun migrateGameSavesToRootSaves(gameRoot: File): Int {
        if (!gameRoot.isDirectory) return 0
        val rootCanonical = runCatching { gameRoot.canonicalFile.toPath() }.getOrNull() ?: return 0
        val gameDir = File(gameRoot, "game")
        val gameSavesDir = File(gameDir, "saves")
        if (!gameDir.isDirectory || !gameSavesDir.isDirectory) return 0
        if (isSymbolicLinkSafely(gameDir) || isSymbolicLinkSafely(gameSavesDir)) return 0

        val gameCanonical = runCatching { gameDir.canonicalFile.toPath() }.getOrNull() ?: return 0
        val sourcePath = runCatching { gameSavesDir.canonicalFile.toPath() }.getOrNull() ?: return 0
        if (!gameCanonical.startsWith(rootCanonical) || !sourcePath.startsWith(gameCanonical)) return 0

        val rootSavesDir = File(gameRoot, "saves")
        if (isSymbolicLinkSafely(rootSavesDir)) return 0
        if (rootSavesDir.exists() && !rootSavesDir.isDirectory) return 0
        val targetPath = runCatching { rootSavesDir.canonicalFile.toPath() }.getOrNull() ?: return 0
        if (!targetPath.startsWith(rootCanonical) || sourcePath == targetPath) return 0

        val scriptFile = File(gameDir, SAVE_DIR_FIX_SCRIPT_NAME)
        val readmeFile = File(gameSavesDir, MIGRATION_README_NAME)
        val stateFile = File(gameDir, MIGRATION_STATE_FILE_NAME)
        if (isMigrationCompleted(stateFile)) {
            if (rootSavesDir.isDirectory) {
                writeTextIdempotently(scriptFile, SAVE_DIR_FIX_SCRIPT_CONTENT, gameCanonical)
            }
            return 0
        }

        val hasMigratableSaves = hasMigratableSaveFiles(
            gameSavesDir = gameSavesDir,
            sourcePath = sourcePath,
        )
        if (!hasMigratableSaves) return 0

        var copied = 0
        var anyCopyFailed = false
        gameSavesDir.walkTopDown()
            .onEnter { dir -> !isSymbolicLinkSafely(dir) }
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

        if (rootSavesDir.isDirectory && (copied > 0 || !anyCopyFailed)) {
            writeTextIdempotently(scriptFile, SAVE_DIR_FIX_SCRIPT_CONTENT, gameCanonical)
        }
        if (rootSavesDir.isDirectory && !anyCopyFailed) {
            writeTextIdempotently(readmeFile, MIGRATION_README_CONTENT, sourcePath)
            val stateJson = JSONObject()
                .put("version", 1)
                .put("migrated", true)
                .put("copied", copied)
                .put("migratedAt", System.currentTimeMillis())
                .toString()
            writeTextIdempotently(stateFile, stateJson, gameCanonical)
        }
        return copied
    }

    private fun isMigrationCompleted(stateFile: File): Boolean {
        if (!stateFile.isFile || isSymbolicLinkSafely(stateFile)) return false
        if (stateFile.length() > 8192L) return false
        return runCatching { JSONObject(stateFile.readText()).optBoolean("migrated", false) }
            .getOrDefault(false)
    }

    private fun hasMigratableSaveFiles(
        gameSavesDir: File,
        sourcePath: Path,
    ): Boolean {
        var found = false
        gameSavesDir.walkTopDown()
            .onEnter { dir -> !isSymbolicLinkSafely(dir) }
            .forEach { file ->
                if (found || isSymbolicLinkSafely(file) || !file.isFile) return@forEach
                val fileCanonical = runCatching { file.canonicalFile.toPath() }.getOrNull() ?: return@forEach
                if (!fileCanonical.startsWith(sourcePath)) return@forEach
                val relative = sourcePath.relativize(fileCanonical)
                if (relative.nameCount == 1 && relative.toString() == MIGRATION_README_NAME) return@forEach
                found = true
            }
        return found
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
