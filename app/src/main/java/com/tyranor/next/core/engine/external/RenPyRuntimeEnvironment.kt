package com.tyranor.next.core.engine.external

import android.os.Environment
import com.tyranor.next.core.settings.EngineSettingsStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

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
        val completedSourceManifest = completedSourceManifest(stateFile)
        val scriptFile = File(gameDir, SAVE_DIR_FIX_SCRIPT_NAME)
        if (!gameSavesDir.isDirectory) {
            if (rootSavesDir.isDirectory &&
                (completedSourceManifest != null ||
                    File(gameDir, EARLY_SAVE_DIR_FIX_SCRIPT_NAME).isFile ||
                    (scriptFile.isFile && !isSymbolicLinkSafely(scriptFile)))
            ) {
                writeSaveDirFixScripts(gameDir, gameCanonical)
                if (!gameSavesDir.exists()) {
                    createSavePlaceholder(gameSavesDir)
                }
            }
            return 0
        }

        val sourcePath = runCatching { gameSavesDir.canonicalFile.toPath() }.getOrNull() ?: return 0
        if (!sourcePath.startsWith(gameCanonical)) return 0

        if (sourcePath == targetPath) return 0

        val sourceManifest = saveManifest(gameSavesDir, sourcePath)
        if (completedSourceManifest != null &&
            completedSourceManifest == sourceManifest &&
            rootSavesDir.isDirectory
        ) {
            writeSaveDirFixScripts(gameDir, gameCanonical)
            backupGameSaves(gameSavesDir, gameDir, readmeContent, gameCanonical)
            return 0
        }

        val hasSaveSlot = gameSavesDir.walkTopDown()
            .onEnter { !isSymbolicLinkSafely(it) }
            .any { it.name.endsWith(".save") && !isSymbolicLinkSafely(it) && it.isFile }
        if (!hasSaveSlot) return 0

        val createdRootSaves = !rootSavesDir.isDirectory
        if (createdRootSaves && !rootSavesDir.mkdir()) {
            throw IOException("RENPY_SAVE_DIRECTORY_CREATE_FAILED")
        }

        var copied = 0
        var anyCopyFailed = false
        val createdCopies = mutableListOf<Pair<File, String>>()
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
                // 同名源版本随整个源目录留在备份中。
                if (!destFile.exists()) {
                    val fileDigest = fileDigest(file)
                    if (fileDigest == null) {
                        anyCopyFailed = true
                    } else if (copyAtomically(file, destFile, targetPath)) {
                        createdCopies += destFile to fileDigest
                        copied++
                    } else {
                        anyCopyFailed = true
                    }
                }
            }

        // 迁移提交前任一步失败：撤销本次复制，并移除本次新建且已空的根 saves/。
        fun rollbackCopies() {
            rollbackCreatedCopies(createdCopies)
            if (createdRootSaves && rootSavesDir.isDirectory && !isSymbolicLinkSafely(rootSavesDir)) {
                runCatching { rootSavesDir.delete() }
            }
        }
        if (anyCopyFailed) {
            rollbackCopies()
            throw IOException("RENPY_SAVE_COPY_FAILED")
        }
        // 修复脚本必须都已提交后，才能将迁移记为完成。
        val rollbackScripts = try {
            writeSaveDirFixScripts(gameDir, gameCanonical)
        } catch (failure: Exception) {
            rollbackCopies()
            throw failure
        }
        val committedSourceManifest = saveManifest(gameSavesDir, sourcePath)
        if (committedSourceManifest == null || committedSourceManifest != sourceManifest) {
            // 先撤销脚本，避免游戏被重定向到已清理的根 saves/。
            rollbackScripts()
            rollbackCopies()
            throw IOException("RENPY_SAVE_SOURCE_CHANGED")
        }
        val stateJson = JSONObject()
            .put("version", 1)
            .put("migrated", true)
            .put("copied", copied)
            .put("sourceManifest", committedSourceManifest)
            .put("migratedAt", System.currentTimeMillis())
            .toString()
        try {
            writeTextIdempotently(stateFile, stateJson, gameCanonical)
        } catch (failure: Exception) {
            rollbackScripts()
            rollbackCopies()
            throw failure
        }
        backupGameSaves(gameSavesDir, gameDir, readmeContent, gameCanonical)
        return copied
    }

    /** 写入两份脚本并返回回滚动作：恢复写入前的内容，原先不存在的脚本则删除。 */
    private fun writeSaveDirFixScripts(gameDir: File, gameCanonical: Path): () -> Unit {
        val targets = listOf(
            File(gameDir, EARLY_SAVE_DIR_FIX_SCRIPT_NAME),
            File(gameDir, SAVE_DIR_FIX_SCRIPT_NAME),
        )
        val previousContents = targets.associateWith { target ->
            if (target.isFile && !isSymbolicLinkSafely(target)) target.readBytes() else null
        }
        val rollback = {
            targets.asReversed().forEach { target ->
                val previous = previousContents[target]
                if (previous != null) {
                    runCatching {
                        writeTextIdempotently(target, String(previous, Charsets.UTF_8), gameCanonical)
                    }
                } else if (target.isFile && !isSymbolicLinkSafely(target)) {
                    runCatching { target.delete() }
                }
            }
        }
        try {
            targets.forEach { target ->
                writeTextIdempotently(target, SAVE_DIR_FIX_SCRIPT_CONTENT, gameCanonical)
            }
        } catch (failure: Exception) {
            rollback()
            throw failure
        }
        return rollback
    }

    private fun backupGameSaves(
        source: File,
        gameDir: File,
        readmeContent: String,
        gameCanonical: Path,
    ) {
        val backup = nextBackupDirectory(gameDir) ?: throw IOException("RENPY_SAVE_BACKUP_NAME_UNAVAILABLE")
        Files.move(source.toPath(), backup.toPath())
        writeTextIdempotently(File(backup, MIGRATION_README_NAME), readmeContent, gameCanonical)
        createSavePlaceholder(source)
    }

    private fun createSavePlaceholder(file: File) {
        if (!file.createNewFile()) throw IOException("RENPY_SAVE_PLACEHOLDER_CREATE_FAILED")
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

    private fun completedSourceManifest(stateFile: File): String? {
        if (!stateFile.isFile || isSymbolicLinkSafely(stateFile) || stateFile.length() > 8192L) return null
        return runCatching {
            JSONObject(stateFile.readText())
                .takeIf { it.optBoolean("migrated", false) }
                ?.optString("sourceManifest")
                ?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    /** 将迁移标记绑定到当时的源目录内容，避免旧标记把后来恢复/拼合的目录直接归档。 */
    private fun saveManifest(source: File, sourcePath: Path): String? = runCatching {
        val entries = source.walkTopDown()
            .onEnter { !isSymbolicLinkSafely(it) }
            .filter { it.isFile && !isSymbolicLinkSafely(it) }
            .mapNotNull { file ->
                val canonical = file.canonicalFile.toPath()
                require(canonical.startsWith(sourcePath))
                val relative = sourcePath.relativize(canonical).toString().replace(File.separatorChar, '/')
                if (relative == MIGRATION_README_NAME) {
                    null
                } else {
                    relative to (fileDigest(file) ?: throw IOException("RENPY_SAVE_SOURCE_READ_FAILED"))
                }
            }
            .sortedBy { it.first }
            .toList()
        if (entries.isEmpty()) return@runCatching null
        val manifest = JSONArray()
        entries.forEach { (path, digest) ->
            manifest.put(JSONObject().put("path", path).put("sha256", digest))
        }
        sha256(manifest.toString().toByteArray(Charsets.UTF_8))
    }.getOrNull()

    private fun fileDigest(file: File): String? = runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        digest.digest().toHex()
    }.getOrNull()

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).toHex()

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private fun rollbackCreatedCopies(createdCopies: List<Pair<File, String>>) {
        createdCopies.asReversed().forEach { (file, digest) ->
            if (file.isFile && !isSymbolicLinkSafely(file) && fileDigest(file) == digest) {
                runCatching { file.delete() }
            }
        }
    }

    private fun writeTextIdempotently(targetFile: File, content: String, allowedRoot: Path) {
        val parent = targetFile.parentFile ?: throw IOException("RENPY_SAVE_METADATA_INVALID_PATH")
        if (isSymbolicLinkSafely(targetFile) || targetFile.isDirectory ||
            !parent.canonicalFile.toPath().startsWith(allowedRoot)
        ) {
            throw IOException("RENPY_SAVE_METADATA_INVALID_PATH")
        }
        val expectedBytes = content.toByteArray(Charsets.UTF_8).size.toLong()
        if (targetFile.isFile &&
            targetFile.length() == expectedBytes &&
            runCatching { targetFile.readText() == content }.getOrDefault(false)
        ) {
            return
        }
        val tempFile = File.createTempFile(".renpy-", ".tmp", parent)
        try {
            tempFile.writeText(content)
            Files.move(tempFile.toPath(), targetFile.toPath(), REPLACE_EXISTING)
        } finally {
            tempFile.delete()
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
        val tempFile = File.createTempFile(".renpy-", ".tmp", parent)
        try {
            source.copyTo(tempFile, overwrite = true)
            tempFile.setLastModified(source.lastModified())
            Files.move(tempFile.toPath(), destFile.toPath())
            true
        } finally {
            if (tempFile.exists()) runCatching { tempFile.delete() }
        }
    }.getOrDefault(false)

    private fun isSymbolicLinkSafely(file: File): Boolean =
        runCatching { Files.isSymbolicLink(file.toPath()) }.getOrDefault(true)
}
